#!/usr/bin/env bash
# 打包 CLI 的两种分发形态，共用同一份 cli/dpr 脚本：
#   1) DPRecorder-cli.zip          —— 通用 CLI（无需 root / Magisk，Termux / adb shell / root shell）
#   2) DPRecorder-cli-magisk.zip   —— 可选 Magisk / KernelSU / APatch 模块（挂载到 /system/bin/dpr）
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="$ROOT"
OUT="$SRC/dist"
ZIP="$OUT/DPRecorder-cli.zip"
MAGISK_ZIP="$OUT/DPRecorder-cli-magisk.zip"

mkdir -p "$OUT"
python3 "$SRC/zip.py" "$ZIP" \
  "$SRC/dpr=dpr" \
  "$SRC/install.sh=install.sh" \
  "$SRC/uninstall.sh=uninstall.sh" \
  "$SRC/README.md=README.md"

python3 "$SRC/zip.py" "$MAGISK_ZIP" \
  "$SRC/dpr=system/bin/dpr" \
  "$SRC/magisk/module.prop=module.prop" \
  "$SRC/magisk/post-fs-data.sh=post-fs-data.sh" \
  "$SRC/magisk/uninstall.sh=uninstall.sh"

echo "built: $ZIP"
echo "built: $MAGISK_ZIP"
