# 内网代理 App（Android）

把 [`fundamental`](../fundamental) 里的 `frp_proxy_client` 交叉编译成 **Android arm64** 原生程序，
包进一个 App：在手机上管理 `client.json`、常驻前台服务跑客户端、展示本机监听入口和日志。

代理起来后，用手机浏览器访问 `http://127.0.0.1:<listen_port>` 就像访问本地服务一样
（App 本身不内置浏览器）。

## 目录

```
android/
├── app/src/main/
│   ├── java/com/imagegen/frpclient/
│   │   ├── MainActivity.kt     # 单页：配置 / 启停 / 监听入口 / 日志
│   │   ├── ProxyService.kt     # 前台服务：拉起原生客户端、收集日志
│   │   └── ConfigStore.kt      # client.json 读写、校验、解析 listeners
│   ├── assets/client.example.json
│   ├── res/…                   # 深色主题 + 布局
│   └── jniLibs/arm64-v8a/libfrp_proxy_client.so   # 构建产物（不入库）
├── build.gradle.kts
├── settings.gradle.kts
└── local.properties            # sdk.dir（本机，不入库）
```

## 构建

```bash
# 1) 工具链（JDK17 / SDK / NDK / Gradle / Android-OpenSSL），约 2.5GB
./scripts/setup-android-toolchain.sh

# 2) 交叉编译原生客户端 -> app/src/main/jniLibs/arm64-v8a/
./scripts/build-native-android.sh

# 3) 打包 APK
./scripts/build-apk.sh
# -> android/app/build/outputs/apk/debug/app-debug.apk
```

安装：

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

构建并发默认被限制（原生 4 路、Gradle 2 个 worker），避免把整机跑满；
需要更快可以 `JOBS=8 ./scripts/build-native-android.sh`。

## 关于 fundamental 子模块

`fundamental/` 是 **只读子模块**，不直接改。`build-native-android.sh` 会把它复制到
`.build-android/src` 再打三处 Android 适配补丁：

| 补丁 | 原因 |
|---|---|
| `cmake/config-target.cmake` 增加 `CMAKE_SYSTEM_NAME=Android` 分支（按 Linux 处理） | 原工程只认 Linux/Windows/Darwin，配置阶段直接 `FATAL_ERROR` |
| Release 优化里的 `-mcpu=native` 在交叉编译时跳过 | NDK clang 交叉编译到 arm64 时不可用 |
| `frp_client.cpp` 的 `std::min(long long, int64_t)` 显式指定类型 | libc++ 下 `duration::rep` 与 `int64_t` 类型不一致，编译失败 |
| Android 没有 `-lpthread`（pthread 在 libc 里），链接项按平台去掉 | 否则链接失败 |
| `frp_accessor.cpp` 的 `maybe_start_p2p()` 增加本端 `enable_p2p` 判断 | 上游只检查全局 UDP 端口，单条规则关掉 P2P 仍会打洞 |

## 使用

App 只做 **accessor**（不提供 provider 服务），界面按 `client.json` 结构组织：

1. **服务器**：地址、TCP 端口（默认 15000）、UDP 端口 + 「启用 P2P」开关（默认开，15000）、流量密钥；
2. **组密钥**：单个 `register_key`，需在服务端 `allowed_register_keys` 里；
3. **访问规则**：每条 = 服务名 + 监听地址（仅本机/局域网/自定义）+ 端口（可点「自动」找空闲端口）+ TCP/UDP + 尝试 P2P；
4. **高级设置**：NAT 类型（默认锥形 2）、`local_ip`（未使用，可留空）、IO 线程数（默认 4）、
   空闲超时（默认 600 秒，0=禁用）、日志级别（默认 info）；
5. **TLS**：默认想启用；三份证书用系统文件选择器导入，**任意一份缺失就自动回退明文**并在状态栏提示；
6. **保存** 会生成 `client.json`（`services` 恒为 `[]`），**预览 JSON** 可先看要写入的内容，
   **导出日志** 会把 `filesDir/logs/` 和界面日志一起导出。

代理启动后，用手机浏览器访问 `http://127.0.0.1:<listen_port>` 即可。

### TLS 证书（只需 CA，已默认打包）

客户端**只校验证书链**，不向服务端出示客户端证书（服务端 `verify_client` 默认 false），
所以只需要 CA 根证书：

- 构建时 `scripts/stage-certs.sh` 把 `~/frp-deploy/tmp/ca_root.crt` 复制到
  `android/app/src/main/assets/ssl/`（`FRP_CERT_DIR` 可改源目录），随 APK 打包；
- 首次启动释放到 `filesDir/ssl/`，不覆盖你后来导入的文件；
- 界面上「TLS 证书」只有一行「CA 根证书」，可以重新导入替换；
- `client.json` 里 `certificate_path` / `private_key_path` 写空字符串，客户端会跳过；
- `ca_certificate_path` 必须带 `ssl/` 前缀（客户端工作目录是 `filesDir`，文件在 `filesDir/ssl/`）——
  旧配置只写文件名时，启动前会自动补全；
- CA 缺失时自动回退 `disable_ssl: true` 并提示。

> 私钥/客户端证书不再需要，也不打进 APK。如果将来服务端打开 `verify_client`，
> 才需要补客户端证书与私钥。

### host 填 IP 能用吗？

能。客户端 TLS 只做 `verify_peer`（校验证书链），**没有做主机名校验**，
所以 host 填 `1.2.3.4`、`fongwell.local` 或任意 IP 都能握手成功，只要服务端证书
由 `ca_root.crt` 签发且未过期（当前证书有效期到 2035-10-22）。
SNI 会带上你填的 host，但服务端不靠它匹配。

## 测试

布局和启动流程用 Robolectric 在 JVM 上验证（不需要真机）：

```bash
cd android
./gradlew testDebugUnitTest          # 或下面带工具链环境的命令
```

本仓库用 `.android-toolchain` 的工具链，等价的完整命令见 `scripts/build-apk.sh` 里的环境变量；
`android-all` jar 走离线模式（`.robolectric-home/deps/`，已 gitignore）。

另外 `scripts/check-layouts.py` 会在打包前检查所有控件是否声明了 `layout_width/layout_height`，
防止运行时 `InflateException`。

## 已知限制

- 只打包 `arm64-v8a`；
- 前台服务需要通知权限（Android 13+ 会弹窗）；
- 系统可能对后台网络做限制，长时间不用时注意电池优化白名单；
- 界面是固定表单，不提供原始 JSON 编辑（但可以「预览 JSON」核对）。
