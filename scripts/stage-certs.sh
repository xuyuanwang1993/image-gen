#!/usr/bin/env bash
# 把 frp 证书打进 APK 资源（构建时），但不提交进 git。
#
#   ./scripts/stage-certs.sh
#   FRP_CERT_DIR=/path/to/certs ./scripts/stage-certs.sh
#
# 默认从 ~/frp-deploy/tmp 取 local.crt / local.key / ca_root.crt。
# 目标目录 android/app/src/main/assets/ssl/ 已 gitignore —— 私钥不进仓库。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="${FRP_CERT_DIR:-$HOME/frp-deploy/tmp}"
DST="$ROOT/android/app/src/main/assets/ssl"

if [[ ! -d "$SRC" ]]; then
  echo "证书目录不存在：$SRC" >&2
  echo "用 FRP_CERT_DIR 指定包含 local.crt / local.key / ca_root.crt 的目录" >&2
  exit 1
fi

mkdir -p "$DST"
missing=0
for f in local.crt local.key ca_root.crt; do
  if [[ -f "$SRC/$f" ]]; then
    cp -f "$SRC/$f" "$DST/$f"
    chmod 644 "$DST/$f"
  else
    echo "缺少：$SRC/$f" >&2
    missing=1
  fi
done

[[ "$missing" == "0" ]] || exit 1
ls -l "$DST"
echo "证书已放入 APK 资源：$DST（不会提交进 git）"
