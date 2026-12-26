#!/usr/bin/env python3
"""以保留 Unix 可执行位、LF 行尾的方式打包 Android shell 脚本 zip。

用法: python3 cli/zip.py <输出 zip> <源路径=zip内路径> ...
"""
import os
import sys
import time
import zipfile

SCRIPT_NAMES = {"dpr", "install.sh", "uninstall.sh", "post-fs-data.sh", "service.sh"}


def main() -> None:
    out = sys.argv[1]
    entries = sys.argv[2:]
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for entry in entries:
            src, rel = entry.rsplit("=", 1)
            st = os.stat(src)
            info = zipfile.ZipInfo(rel, date_time=time.localtime(st.st_mtime)[:6])
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3  # Unix
            mode = st.st_mode & 0xFFFF
            base = os.path.basename(rel)
            if base in SCRIPT_NAMES:
                # Windows 上 chmod 不落盘，显式给脚本加可执行位。
                mode = (mode | 0o111) & ~0o022
            info.external_attr = mode << 16
            with open(src, "rb") as f:
                data = f.read()
            # Windows 检出可能带 CRLF，刷进 Android / Magisk 的 shell 脚本必须是 LF。
            if base in SCRIPT_NAMES or rel.endswith(".sh") or base == "module.prop":
                data = data.replace(b"\r\n", b"\n")
            z.writestr(info, data)


if __name__ == "__main__":
    main()
