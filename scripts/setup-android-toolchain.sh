#!/usr/bin/env bash
# 一键准备 Android 工具链（JDK17 / SDK / NDK / Gradle / Android-OpenSSL）。
#
#   ./scripts/setup-android-toolchain.sh
#   JOBS=2 ./scripts/setup-android-toolchain.sh     # 限制编译并发（默认 4）
#
# 全部装到 .android-toolchain/（已在 .gitignore），不污染系统。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TC="$ROOT/.android-toolchain"
JOBS="${JOBS:-4}"
NDK_VER="${NDK_VER:-26.1.10909125}"
OPENSSL_VER="${OPENSSL_VER:-3.0.15}"

mkdir -p "$TC"
cd "$TC"

say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }

# ---------------------------------------------------------------- JDK 17
say "JDK 17"
if [[ ! -x jdk17/bin/java ]]; then
  curl -fL --retry 3 -o jdk17.tar.gz \
    "https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/x64/linux/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz"
  mkdir -p jdk17
  tar xzf jdk17.tar.gz -C jdk17 --strip-components=1
  rm -f jdk17.tar.gz
fi
export JAVA_HOME="$TC/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
java -version 2>&1 | head -1

# ------------------------------------------------------- Android SDK / NDK
say "Android cmdline-tools + SDK + NDK"
if [[ ! -x sdk/cmdline-tools/latest/bin/sdkmanager ]]; then
  curl -fL --retry 3 -o cmdline-tools.zip \
    https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  mkdir -p sdk/cmdline-tools
  unzip -q -o cmdline-tools.zip -d sdk/cmdline-tools
  mv sdk/cmdline-tools/cmdline-tools sdk/cmdline-tools/latest
  rm -f cmdline-tools.zip
fi

# sdkmanager 默认把缓存写到 ~/.android；沙箱里那里只读，指到仓库内
export ANDROID_USER_HOME="$TC/user-home"
export ANDROID_PREFS_ROOT="$TC/user-home"
mkdir -p "$ANDROID_USER_HOME"

yes 2>/dev/null | sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root="$TC/sdk" --licenses >/dev/null 2>&1 || true
yes 2>/dev/null | sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root="$TC/sdk" \
  "platform-tools" "platforms;android-34" "build-tools;34.0.0" "ndk;$NDK_VER" 2>&1 | tail -3

# ---------------------------------------------------------------- Gradle
say "Gradle 8.9"
if [[ ! -x gradle-8.9/bin/gradle ]]; then
  curl -fL --retry 3 -o gradle.zip https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip
  unzip -q -o gradle.zip
  rm -f gradle.zip
fi
export GRADLE_USER_HOME="$TC/gradle-home"
mkdir -p "$GRADLE_USER_HOME"
gradle-8.9/bin/gradle -v 2>&1 | grep -E "^Gradle|JVM" | head -2

# ------------------------------------------------- Android 版 OpenSSL
say "OpenSSL for Android arm64"
if [[ ! -f openssl-android-arm64/lib/libssl.a ]]; then
  [[ -d "openssl-$OPENSSL_VER" ]] || {
    curl -fL --retry 3 -o openssl.tar.gz \
      "https://github.com/openssl/openssl/releases/download/openssl-$OPENSSL_VER/openssl-$OPENSSL_VER.tar.gz"
    tar xzf openssl.tar.gz
    rm -f openssl.tar.gz
  }
  NDK="$TC/sdk/ndk/$NDK_VER"
  export ANDROID_NDK_ROOT="$NDK"
  export PATH="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
  (
    cd "openssl-$OPENSSL_VER"
    perl ./Configure android-arm64 -D__ANDROID_API__=26 \
      --prefix="$TC/openssl-android-arm64" no-shared no-tests no-legacy
    make -j"$JOBS"
    make install_sw
  )
fi
ls -1 openssl-android-arm64/lib

say "完成。下一步：./scripts/build-native-android.sh && ./scripts/build-apk.sh"
