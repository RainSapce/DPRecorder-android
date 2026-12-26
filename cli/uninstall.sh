#!/system/bin/sh
# 卸载由 install.sh 安装的 dpr（不删除 DPRecorder 应用、谱面或输出目录）。
# 用法与 install.sh 相同：sh uninstall.sh [--termux|--local|--system|<目录>]
set -eu

case "${1:-}" in
  --termux) TARGET="${PREFIX:-}/bin" ;;
  --local)  TARGET=/data/local/bin ;;
  --system) TARGET=/system/bin ;;
  '')
    if [ -n "${PREFIX:-}" ] && [ -d "$PREFIX/bin" ]; then
      TARGET="$PREFIX/bin"
    else
      TARGET=/data/local/bin
    fi
    ;;
  /*) TARGET=$1 ;;
  *) echo "用法: sh uninstall.sh [--termux|--local|--system|<目录>]" >&2; exit 2 ;;
esac

[ -n "$TARGET" ] || { echo "无法确定目录（Termux 下请检查 \$PREFIX）" >&2; exit 1; }
rm -f "$TARGET/dpr"
rm -f "${TMPDIR:-/data/local/tmp}/dpr-watch-seen" /data/local/tmp/dpr-watch-seen 2>/dev/null || true
echo "已卸载：$TARGET/dpr"
