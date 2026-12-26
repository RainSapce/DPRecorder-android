#!/usr/bin/env bash
# 把 magisk/dpr-cli 打包成可在 Magisk / KernelSU / APatch 里刷入的模块 zip。
# 用 python3 写 zip 以保留 Unix 可执行位（system/bin/dpr 必须是 0755）。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/magisk/dpr-cli"
OUT="$ROOT/magisk/dist"
ZIP="$OUT/DPRecorder-cli-magisk.zip"

mkdir -p "$OUT"
chmod 0755 "$SRC/system/bin/dpr" "$SRC/post-fs-data.sh" "$SRC/uninstall.sh"
rm -f "$ZIP"

python3 - "$SRC" "$ZIP" <<'PY'
import os, stat, sys, time, zipfile

src, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for dirpath, dirnames, filenames in os.walk(src):
        dirnames.sort()
        for name in sorted(filenames):
            path = os.path.join(dirpath, name)
            rel = os.path.relpath(path, src).replace(os.sep, "/")
            st = os.stat(path)
            info = zipfile.ZipInfo(rel, date_time=time.localtime(st.st_mtime)[:6])
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3  # Unix
            mode = st.st_mode & 0xFFFF
            # Windows 上 chmod 不落盘，这里显式给脚本加可执行位，Magisk 挂载后必须是 0755。
            if rel in ("system/bin/dpr", "post-fs-data.sh", "uninstall.sh"):
                mode = (mode | 0o111) & ~0o022
            info.external_attr = mode << 16
            with open(path, "rb") as f:
                data = f.read()
            # Windows 检出可能带 CRLF，刷进 Magisk 的 shell 脚本必须是 LF。
            if rel.endswith(".sh") or rel == "system/bin/dpr":
                data = data.replace(b"\r\n", b"\n")
            z.writestr(info, data)
PY

echo "built: $ZIP"
