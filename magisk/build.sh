#!/usr/bin/env bash
# 把同一个 cli/dpr 脚本连同 Magisk 模块元数据打包成可在
# Magisk / KernelSU / APatch 里刷入的模块 zip。
# 不装 Magisk 的用户请用 cli/build.sh 产出的通用 CLI zip。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/magisk/dpr-cli"
OUT="$ROOT/magisk/dist"
ZIP="$OUT/DPRecorder-cli-magisk.zip"

mkdir -p "$OUT"
python3 "$ROOT/cli/zip.py" "$ZIP" \
  "$ROOT/cli/dpr=system/bin/dpr" \
  "$SRC/module.prop=module.prop" \
  "$SRC/post-fs-data.sh=post-fs-data.sh" \
  "$SRC/uninstall.sh=uninstall.sh"

echo "built: $ZIP"
