#!/usr/bin/env bash
# 打包通用 CLI zip（无需 root / Magisk：dpr + install.sh + uninstall.sh + README.md）。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/cli"
OUT="$SRC/dist"
ZIP="$OUT/DPRecorder-cli.zip"

mkdir -p "$OUT"
python3 "$SRC/zip.py" "$ZIP" \
  "$SRC/dpr=dpr" \
  "$SRC/install.sh=install.sh" \
  "$SRC/uninstall.sh=uninstall.sh" \
  "$SRC/README.md=README.md"

echo "built: $ZIP"
