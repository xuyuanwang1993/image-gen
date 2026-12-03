package com.imagegen.frpclient

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * 前台服务：把打包进 jniLibs 的 frp_proxy_client 以子进程方式拉起。
 *
 * Android 不允许执行写目录里的文件，但 nativeLibraryDir 里的 .so 是可执行的，
 * 所以原生客户端在 APK 里命名为 libfrp_proxy_client.so 并开启 useLegacyPackaging 解压。
 */
class ProxyService : Service() {

    companion object {
        const val ACTION_START = "com.imagegen.frpclient.START"
        const val ACTION_STOP = "com.imagegen.frpclient.STOP"

        private const val CHANNEL_ID = "frp_proxy"
        private const val NOTIFICATION_ID = 1001
        private const val BINARY_NAME = "libfrp_proxy_client.so"
        private const val MAX_LOG_LINES = 500

        val running = MutableStateFlow(false)
        val logLines = MutableStateFlow<List<String>>(emptyList())

        fun start(ctx: Context) {
            val intent = Intent(ctx, ProxyService::class.java).setAction(ACTION_START)
            ctx.startForegroundService(intent)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ProxyService::class.java).setAction(ACTION_STOP))
        }

        fun clearLog() {
            logLines.value = emptyList()
        }

        fun appendLog(line: String) {
            logLines.value = (logLines.value + line).takeLast(MAX_LOG_LINES)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            when (intent?.action) {
                ACTION_STOP -> {
                    stopClient()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    START_NOT_STICKY
                }
                else -> {
                    startForeground(NOTIFICATION_ID, buildNotification())
                    startClient()
                    START_STICKY
                }
            }
        } catch (t: Throwable) {
            appendLog("[app] 服务异常：${t.javaClass.simpleName}: ${t.message}")
            Log.e("FrpClient", "service crash", t)
            START_NOT_STICKY
        }
    }

    private fun binaryFile(): File =
        File(applicationInfo.nativeLibraryDir, BINARY_NAME)

    private fun startClient() {
        if (process != null) {
            appendLog("[app] 客户端已在运行")
            return
        }
        val bin = binaryFile()
        if (!bin.isFile || !bin.canExecute()) {
            appendLog("[app] 原生客户端缺失：${bin.absolutePath}")
            appendLog("[app] 请先执行 native 交叉编译并把 libfrp_proxy_client.so 放进 jniLibs/arm64-v8a")
            running.value = false
            return
        }

        ConfigStore.ensureBundledCerts(this)
        val cfg = ConfigStore.file(this)
        var cfgText = normalizeCertPath(ConfigStore.read(this))
        // 工作目录缺 CA 时从出厂备份恢复
        runCatching {
            val ca = org.json.JSONObject(cfgText).optJSONObject("ssl")
                ?.optString("ca_certificate_path").orEmpty()
            ConfigStore.ensureWorkingCa(this, ca)
        }
        cfgText = normalizeCertPath(cfgText)
        ConfigStore.validate(cfgText).onFailure {
            appendLog("[app] 配置无效：${it.message}")
            running.value = false
            return
        }
        ConfigStore.write(this, cfgText)

        try {
            val pb = ProcessBuilder(bin.absolutePath, "--config", cfg.absolutePath)
                .directory(filesDir)
                .redirectErrorStream(true)
            val p = pb.start()
            process = p
            running.value = true
            appendLog("[app] 已启动")

            scope.launch {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> appendLog("${LocalTime.now().format(timeFormat)} $line") }
                }
                appendLog("[app] 客户端进程退出（code=${runCatching { p.waitFor() }.getOrDefault(-1)}）")
                if (process === p) {
                    process = null
                    running.value = false
                }
            }
        } catch (t: Throwable) {
            appendLog("[app] 启动失败：${t.message}")
            running.value = false
        }
    }

    /**
     * 兼容旧配置：ca 只写了文件名（如 ca_root.crt），但文件在 filesDir/ssl/ 下，
     * 而客户端工作目录是 filesDir —— 不补前缀会导致 TLS 初始化失败、立刻断线。
     */
    private fun normalizeCertPath(text: String): String = runCatching {
        val json = org.json.JSONObject(text)
        val ssl = json.optJSONObject("ssl") ?: return@runCatching text
        val ca = ssl.optString("ca_certificate_path", "")
        if (ca.isBlank() || ca.contains('/')) return@runCatching text
        val inSsl = java.io.File(ConfigStore.sslDir(this), ca)
        if (!inSsl.isFile) return@runCatching text
        ssl.put("ca_certificate_path", "ssl/$ca")
        json.toString(2)
    }.getOrDefault(text)

    private fun stopClient() {
        val p = process ?: return
        process = null
        running.value = false
        appendLog("[app] 正在停止客户端…")
        p.destroy()
        // 等待收尾放到 IO 线程，避免阻塞主线程（阻塞过久会 ANR/被系统杀）
        scope.launch {
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
            appendLog("[app] 客户端已停止")
        }
    }

    private fun buildNotification(): Notification {
        ensureChannel()
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ProxyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(null, "停止", stopIntent).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("内网代理运行中")
            .setContentText("frp_proxy_client 正在后台保持连接")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .addAction(stopAction)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "代理服务", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    override fun onDestroy() {
        stopClient()
        scope.cancel()
        super.onDestroy()
    }
}
