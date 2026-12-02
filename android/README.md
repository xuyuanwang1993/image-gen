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

## 使用

1. 首次打开会填入示例配置（`public_server_host` / `traffic_secret` / `register_key` 都是占位符，**必须改**）；
2. 编辑 JSON → **保存**（会校验必填项）；
3. **启动代理**：前台服务拉起原生客户端，日志实时显示；
4. 「本机监听入口」列出 `listeners`，浏览器访问 `http://127.0.0.1:<port>` 即可。

### 证书（启用 SSL 时）

示例配置里 `ssl.disable_ssl=true`，方便先跑通。如果服务器启用了 SSL，需要把
`local.crt` / `local.key` / `ca_root.crt` 放进 App 私有目录，并把 `disable_ssl` 改成 `false`：

```bash
adb push local.crt local.key ca_root.crt /data/local/tmp/
adb shell run-as com.imagegen.frpclient cp /data/local/tmp/local.crt files/
adb shell run-as com.imagegen.frpclient cp /data/local/tmp/local.key files/
adb shell run-as com.imagegen.frpclient cp /data/local/tmp/ca_root.crt files/
```

（后续版本会加「导入证书」的选择器。）

## 启动失败怎么排查

App 不依赖 AppCompat/Material（纯平台控件），`onCreate` 全程包了 try/catch：

- 如果启动阶段出错，会把**异常堆栈直接显示在屏幕上**（可长按选中复制），截图即可反馈；
- 上次崩溃的堆栈也会写进 `filesDir/crash.log`，下次打开贴在「日志」区顶部；
- 有 adb 的话：

```bash
adb logcat -d -s FrpClient:E AndroidRuntime:E
```

## 已知限制

- 只打包 `arm64-v8a`（需要 32 位机型就补 `armeabi-v7a` 的交叉编译）；
- 前台服务需要通知权限（Android 13+ 会弹窗）；
- 系统可能对后台网络做限制，长时间不用时注意电池优化白名单；
- `client.json` 的完整字段（groups / services / listeners）都支持，但界面上是原始 JSON 编辑，
  没有做可视化表单。
