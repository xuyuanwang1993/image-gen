// WebSocket 网关：浏览器 <-> 本服务（长连接），本服务 <-> sd.cpp（容器内 HTTP）。
//
// 目的：走 FRP 时短连接（每次生成 + 每秒轮询）容易被中断；这里把「发起生成 + 进度 + 结果」
// 都收在一条 WebSocket 上，网关内部再用本机 HTTP 调 sd.cpp，不受隧道影响。
//
// 协议（JSON 文本帧）：
//   客户端 → {type:"generate", id, mode:"txt2img"|"img2img", payload:{...}}
//   客户端 → {type:"interrupt", id}
//   服务端 → {type:"accepted", id}
//   服务端 → {type:"progress", id, progress:0..1, elapsed}
//   服务端 → {type:"result", id, images:[b64...], info:"<json string>", elapsed}
//   服务端 → {type:"error", id, message}
import http from 'node:http';
import { WebSocketServer } from 'ws';

const PORT = Number(process.env.PORT || 8090);
const SD_BASE = process.env.SD_BASE || 'http://sd-server:1234';
// 页面上的 API 调用统一走这里：网关再转发给 nginx（nginx 已经会路由 /api /manager /segment 和静态文件）
const WEB_BASE = process.env.WEB_BASE || 'http://web:80';
const PROGRESS_INTERVAL_MS = Number(process.env.PROGRESS_INTERVAL_MS || 400);

let busy = false; // sd.cpp 一次只能跑一个任务

function send(ws, obj) {
  if (ws.readyState === ws.OPEN) {
    try { ws.send(JSON.stringify(obj)); } catch { /* 连接已断 */ }
  }
}

async function interrupt() {
  try {
    await fetch(`${SD_BASE}/sdapi/v1/interrupt`, { method: 'POST' });
  } catch { /* 忽略 */ }
}

async function runGenerate(ws, msg) {
  const id = msg.id;
  const mode = msg.mode === 'img2img' ? 'img2img' : 'txt2img';
  const payload = msg.payload || {};

  if (busy) {
    send(ws, { type: 'error', id, message: '服务正忙，请稍后重试' });
    return;
  }
  busy = true;
  const t0 = Date.now();
  send(ws, { type: 'accepted', id });

  const timer = setInterval(async () => {
    try {
      const r = await fetch(`${SD_BASE}/sdapi/v1/progress?skip_current_image=true`);
      const p = await r.json();
      send(ws, {
        type: 'progress',
        id,
        progress: Number(p.progress || 0),
        elapsed: (Date.now() - t0) / 1000,
      });
    } catch { /* sd.cpp 忙时可能拒绝，忽略这一拍 */ }
  }, PROGRESS_INTERVAL_MS);

  try {
    const res = await fetch(`${SD_BASE}/sdapi/v1/${mode}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || data.message || `HTTP ${res.status}`);
    if (!Array.isArray(data.images) || data.images.length === 0) throw new Error('服务未返回图片');
    send(ws, {
      type: 'result',
      id,
      images: data.images,
      info: typeof data.info === 'string' ? data.info : JSON.stringify(data.info || {}),
      elapsed: (Date.now() - t0) / 1000,
    });
  } catch (e) {
    send(ws, { type: 'error', id, message: String(e?.message || e) });
  } finally {
    clearInterval(timer);
    busy = false;
  }
}

// 允许通过 WS 访问的路径（静态文件 + 三个后端）
const ALLOW_PATHS = [/^\/(api|manager|segment)\//, /^\/presets\.json$/, /^\/model\.json$/];

async function proxyHttp(ws, msg) {
  const id = msg.id;
  const path = String(msg.path || '');
  const method = String(msg.method || 'GET').toUpperCase();
  if (!ALLOW_PATHS.some((re) => re.test(path))) {
    send(ws, { type: 'http-result', id, status: 403, contentType: 'text/plain', body: 'path not allowed' });
    return;
  }
  try {
    const init = { method, headers: msg.headers || {} };
    if (method !== 'GET' && method !== 'HEAD' && msg.body != null) init.body = msg.body;
    const res = await fetch(WEB_BASE + path, init);
    const contentType = res.headers.get('content-type') || 'text/plain; charset=utf-8';
    const body = await res.text();
    send(ws, { type: 'http-result', id, status: res.status, contentType, body });
  } catch (e) {
    send(ws, { type: 'http-result', id, status: 502, contentType: 'text/plain', body: String(e?.message || e) });
  }
}

const server = http.createServer((req, res) => {
  if (req.url === '/healthz') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, busy }));
    return;
  }
  res.writeHead(404);
  res.end('not found');
});

const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 256 * 1024 * 1024 });

wss.on('connection', (ws, req) => {
  console.log(`[ws] connected ${req.socket.remoteAddress} busy=${busy}`);
  // 心跳：穿过 FRP/代理时防止空闲被回收
  const ping = setInterval(() => {
    if (ws.readyState === ws.OPEN) ws.ping();
  }, 25000);

  ws.on('message', (buf) => {
    let msg;
    try { msg = JSON.parse(buf.toString()); } catch { return; }
    console.log(`[ws] msg type=${msg.type} id=${msg.id || ''} mode=${msg.mode || ''} len=${buf.length}`);
    if (msg.type === 'generate') runGenerate(ws, msg);
    else if (msg.type === 'http') proxyHttp(ws, msg);
    else if (msg.type === 'interrupt') interrupt();
  });

  ws.on('close', () => {
    clearInterval(ping);
    console.log('[ws] closed');
  });
  ws.on('error', () => clearInterval(ping));
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`[ws-gateway] listening :${PORT} -> ${SD_BASE}`);
});
