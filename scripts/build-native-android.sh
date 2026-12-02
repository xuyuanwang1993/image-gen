#!/usr/bin/env bash
# 交叉编译 frp_proxy_client（Android arm64），产物放进 app 的 jniLibs。
#
#   ./scripts/build-native-android.sh
#
# 前置：
#   * .android-toolchain/sdk/ndk/<ver>        （scripts/setup-android-toolchain.sh 会准备）
#   * .android-toolchain/openssl-android-arm64（同上）
#
# 说明：fundamental 是只读子模块，这里复制一份到 .build-android/src 再打两处 Android 适配补丁：
#   1) cmake/config-target.cmake 不认 CMAKE_SYSTEM_NAME=Android → 按 Linux 处理（Android 也是 Linux 内核）
#   2) Release 优化里的 -mcpu=native 在交叉编译下不可用 → 交叉编译时跳过
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TC="$ROOT/.android-toolchain"
NDK="${ANDROID_NDK_ROOT:-$TC/sdk/ndk/26.1.10909125}"
SSL="$TC/openssl-android-arm64"
SRC="$ROOT/.build-android/src"
BUILD="$ROOT/.build-android/build"
OUT_DIR="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
OUT="$OUT_DIR/libfrp_proxy_client.so"

[[ -d "$NDK" ]] || { echo "缺少 NDK：$NDK" >&2; exit 1; }
[[ -f "$SSL/lib/libssl.a" ]] || { echo "缺少 Android OpenSSL：$SSL（先跑 setup-android-toolchain.sh）" >&2; exit 1; }
[[ -d "$ROOT/fundamental" ]] || { echo "缺少子模块 fundamental（git submodule update --init）" >&2; exit 1; }

echo "==> 复制子模块并打 Android 补丁"
rm -rf "$SRC" "$BUILD"
mkdir -p "$SRC"
tar -C "$ROOT/fundamental" --exclude=.git -cf - . | tar -C "$SRC" -xf -

python3 - "$SRC/cmake/config-target.cmake" <<'PY'
import sys
path = sys.argv[1]
text = open(path, encoding="utf-8").read()

# 1) Android 按 Linux 处理
old = '''else()
    message(FATAL_ERROR "Unknown platform.")
endif()'''
new = '''elseif(CMAKE_SYSTEM_NAME STREQUAL "Android")
    message(STATUS "build on android")
    set(TARGET_PLATFORM_LINUX TRUE CACHE BOOL "Flag indicating LINUX platform")
    add_definitions(-DTARGET_PLATFORM_LINUX=1)
else()
    message(FATAL_ERROR "Unknown platform.")
endif()'''
assert old in text, "platform 分支未找到"
text = text.replace(old, new, 1)

# 2) -mcpu=native 在交叉编译下不可用（NDK clang 不支持）
marker = 'elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "arm|aarch64")'
i = text.index(marker)
j = text.index("    endif()\nendif()", i)
block = text[i:j]
block = block.replace(
    "        target_compile_options(BuildSettings INTERFACE",
    "        if(NOT CMAKE_CROSSCOMPILING)\n        target_compile_options(BuildSettings INTERFACE",
    1,
)
block += "        endif()\n"
text = text[:i] + block + text[j:]

open(path, "w", encoding="utf-8").write(text)
print("  patched config-target.cmake")
PY

echo "==> 打源码兼容补丁（std::min 类型不一致）"
python3 - "$SRC/src/rpc/proxy/frp/frp_client.cpp" <<'PY2'
import sys
path = sys.argv[1]
text = open(path, encoding="utf-8").read()
old = """    const auto delay_seconds = std::min(
        static_cast<std::int64_t>(punch_retry_count_) * kPunchRetryStep.count(),
        static_cast<std::int64_t>(kPunchRetryMax.count()));"""
new = """    const auto delay_seconds = std::min<std::chrono::seconds::rep>(
        static_cast<std::chrono::seconds::rep>(punch_retry_count_) * kPunchRetryStep.count(),
        static_cast<std::chrono::seconds::rep>(kPunchRetryMax.count()));"""
if old in text:
    text = text.replace(old, new, 1)
    open(path, "w", encoding="utf-8").write(text)
    print("  patched frp_client.cpp")
else:
    print("  skip: pattern not found")
PY2

echo "==> 打链接兼容补丁（Android 的 pthread 在 libc 里，没有 -lpthread）"
python3 - "$SRC/cmake/config-target.cmake" <<'PY3'
import re, sys
path = sys.argv[1]
text = open(path, encoding="utf-8").read()
m = re.search(r'target_link_libraries\(BuildSettings INTERFACE\s*\n\s*\$<\$<NOT:\$<CXX_COMPILER_ID:MSVC>>:pthread\s*\n\s*>\s*\n\s*\)', text)
if m and 'Android' not in text[m.start():m.start() + 60]:
    block = m.group(0)
    text = text[:m.start()] + 'if(NOT CMAKE_SYSTEM_NAME STREQUAL "Android")\n' + block + '\nendif()' + text[m.end():]
    open(path, "w", encoding="utf-8").write(text)
    print("  patched pthread link")
else:
    print("  skip: pthread block not found")
PY3

echo "==> 打 P2P 开关补丁（per-listener enable_p2p 未被检查）"
python3 - "$SRC/src/rpc/proxy/frp/frp_accessor.cpp" <<'PY4'
import sys
path = sys.argv[1]
line = "    if (ch->is_closed() || ch->is_p2p_active()) return;\n"
block = """
    {
        bool matched = false, allowed = false;
        for (const auto& kv : listeners_) {
            const auto& lst = kv.second;
            if (!lst || lst->service_name != ch->service_name()) continue;
            matched = true;
            if (lst->enable_p2p) { allowed = true; break; }
        }
        if (matched && !allowed) {
            FINFO("p2p disabled by listener config service={} conn={}",
                  ch->service_name(), ch->connection_uuid());
            return;
        }
    }
"""
text = open(path, encoding="utf-8").read()
if line in text and "p2p disabled by listener config" not in text:
    open(path, "w", encoding="utf-8").write(text.replace(line, line + block, 1))
    print("  patched frp_accessor.cpp (per-listener p2p)")
else:
    print("  skip: already patched or anchor missing")
PY4

echo "==> CMake 配置（arm64-v8a / android-26）"
cmake -S "$SRC" -B "$BUILD" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-26 \
    -DCMAKE_BUILD_TYPE=Release \
    -DOPENSSL_ROOT_DIR="$SSL" \
    -DOPENSSL_USE_STATIC_LIBS=TRUE \
    -DOPENSSL_INCLUDE_DIR="$SSL/include" \
    -DOPENSSL_SSL_LIBRARY="$SSL/lib/libssl.a" \
    -DOPENSSL_CRYPTO_LIBRARY="$SSL/lib/libcrypto.a" \
    -DCLANG_BUILD_WITH_STD_CXX=OFF \
    -DFUNDAMENTAL_BUILD_TESTING=OFF \
    -DFUNDAMENTAL_ENABLE_SCRIPT_SUPPORT=OFF \
    -DFUNDAMENTAL_ENABLE_DATABASE_SUPPORT=OFF \
    -DFUNDAMENTAL_ENABLE_SQLITE3_SUPPORT=OFF \
    -DFUNDAMENTAL_ENABLE_INSTALL=OFF \
    -DENABLE_DEBUG_MEMORY_TRACE=OFF

JOBS="${JOBS:-4}"   # 别用满核：28 线程会把整机跑满，默认 4 路
echo "==> 编译 frp_proxy_client（并行 $JOBS 路）"
cmake --build "$BUILD" --target frp_proxy_client -j"$JOBS"

BIN="$BUILD/applications/frp_proxy_client/frp_proxy_client"
[[ -f "$BIN" ]] || { echo "没找到产物：$BIN" >&2; exit 1; }

mkdir -p "$OUT_DIR"
cp "$BIN" "$OUT"
STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
[[ -x "$STRIP" ]] && "$STRIP" "$OUT" || true
chmod 755 "$OUT"

echo "==> 完成：$OUT（$(du -h "$OUT" | cut -f1)）"
file "$OUT" 2>/dev/null || true
