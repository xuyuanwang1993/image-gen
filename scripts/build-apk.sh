#!/usr/bin/env bash
# 构建 Android APK（debug）。
#
#   ./scripts/build-apk.sh
#
# 前置：
#   * .android-toolchain/{jdk17,sdk,gradle-8.9} 已就绪
#   * android/app/src/main/jniLibs/arm64-v8a/libfrp_proxy_client.so 已生成
#     （先跑 ./scripts/build-native-android.sh）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TC="$ROOT/.android-toolchain"

export JAVA_HOME="$TC/jdk17"
export ANDROID_HOME="$TC/sdk"
export ANDROID_SDK_ROOT="$TC/sdk"
export GRADLE_USER_HOME="$TC/gradle-home"
export PATH="$JAVA_HOME/bin:$PATH"

SO="$ROOT/android/app/src/main/jniLibs/arm64-v8a/libfrp_proxy_client.so"
if [[ ! -f "$SO" ]]; then
  echo "缺少原生客户端：$SO" >&2
  echo "先运行 ./scripts/build-native-android.sh" >&2
  exit 1
fi

# 打包证书：从 ~/frp-deploy/tmp 复制到 assets/ssl（gitignore）。失败不阻塞构建
if ! "$ROOT/scripts/stage-certs.sh"; then
  echo "警告：证书未打包，App 内 TLS 将回退明文" >&2
fi

# 打包前自检布局：控件缺 layout_width/height 会在运行时 InflateException 闪退
python3 "$ROOT/scripts/check-layouts.py" "$ROOT/android/app/src/main/res/layout"

# 沙箱里 ~/.android 只读，AGP 没法自动生成 debug keystore；这里先生成一个
KS="$ROOT/android/debug.keystore"
if [[ ! -f "$KS" ]]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" \
    -storepass android -keypass android -alias androiddebugkey \
    -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
  echo "已生成 debug keystore：$KS"
fi

GRADLE="$TC/gradle-8.9/bin/gradle"
[[ -x "$GRADLE" ]] || { echo "缺少 Gradle：$GRADLE" >&2; exit 1; }

cd "$ROOT/android"
# 限制并发：默认 2 个 worker，避免构建把整机跑满
"$GRADLE" --no-daemon --max-workers="${GRADLE_WORKERS:-2}" assembleDebug "$@"

APK="app/build/outputs/apk/debug/app-debug.apk"
[[ -f "$APK" ]] || { echo "构建结束但没找到 APK" >&2; exit 1; }
echo
echo "APK: $ROOT/android/$APK（$(du -h "$APK" | cut -f1)）"
