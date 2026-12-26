#!/system/bin/sh
# 安装 DPRecorder CLI。无需 root，也无需 Magisk。
#
#   sh install.sh                 # 自动选目录：Termux -> $PREFIX/bin，其余 -> /data/local/bin
#   sh install.sh --termux        # 装到 Termux $PREFIX/bin
#   sh install.sh --local         # 装到 /data/local/bin（adb shell / root shell 通用）
#   sh install.sh --system        # 仅已 root 且系统分区可写时装到 /system/bin（不推荐）
#   sh install.sh <目标目录>      # 装到指定目录
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
SRC="$HERE/dpr"
[ -f "$SRC" ] || { echo "找不到 $SRC" >&2; exit 1; }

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
  *) echo "用法: sh install.sh [--termux|--local|--system|<目录>]" >&2; exit 2 ;;
esac

[ -n "$TARGET" ] || { echo "无法确定安装目录（Termux 下请检查 \$PREFIX）" >&2; exit 1; }
mkdir -p "$TARGET" 2>/dev/null || { echo "无法创建目录：$TARGET" >&2; exit 1; }
install -m 0755 "$SRC" "$TARGET/dpr" 2>/dev/null || {
  cp "$SRC" "$TARGET/dpr" && chmod 0755 "$TARGET/dpr"
}

echo "已安装：$TARGET/dpr"
case "$TARGET" in
  /data/local/bin)
    echo "若 shell 提示找不到 dpr，先执行：export PATH=/data/local/bin:\$PATH"
    ;;
  /system/bin) ;;
  *) echo "请确认 $TARGET 已在 PATH 中" ;;
esac
