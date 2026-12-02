#!/usr/bin/env python3
"""把 android/ 工程与补丁打包成**单个** GitHub Actions workflow 文件。

为什么塞进一个文件：推送只能用浏览器网页编辑器，一次粘贴一个文件最稳；
先在本机生成、校验，再整段贴进 github.com 的「Create new file」。

用法：python tools/gen_ci_workflow.py > .github-workflow.yml
"""
from __future__ import annotations

import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
HEREDOC = "DPREOF"

# (仓库内目标路径, 本机来源文件)
FILES = [
    ("android/build-native.sh", "android/build-native.sh"),
    ("android/settings.gradle.kts", "android/settings.gradle.kts"),
    ("android/build.gradle.kts", "android/build.gradle.kts"),
    ("android/gradle.properties", "android/gradle.properties"),
    ("android/app/build.gradle.kts", "android/app/build.gradle.kts"),
    ("android/app/src/main/AndroidManifest.xml", "android/app/src/main/AndroidManifest.xml"),
    ("android/app/src/main/res/values/colors.xml", "android/app/src/main/res/values/colors.xml"),
    ("android/app/src/main/res/values/strings.xml", "android/app/src/main/res/values/strings.xml"),
    ("android/app/src/main/res/values/styles.xml", "android/app/src/main/res/values/styles.xml"),
    ("android/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
     "android/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml"),
    ("android/app/src/main/java/quad_native/QuadNative.java",
     "android/app/src/main/java/quad_native/QuadNative.java"),
    ("android/app/src/main/java/com/daogemm/dpr/MainActivity.java",
     "android/app/src/main/java/com/daogemm/dpr/MainActivity.java"),
    ("android/app/src/main/java/com/daogemm/dpr/QuadSurface.java",
     "android/app/src/main/java/com/daogemm/dpr/QuadSurface.java"),
    ("patches/android-port.patch", "patches/android-port.patch"),
]

INDENT = " " * 10


def emit_writer() -> str:
    out: list[str] = []
    out.append('      - name: 铺开 android 宿主工程与 Rust 补丁')
    out.append('        run: |')
    seen_dirs: set[str] = set()
    for rel, src in FILES:
        # 上游 checkout 落在 step 的工作目录下的 src/，工程要铺进那里。
        dest = f"src/{rel}"
        text = (ROOT / src).read_text(encoding="utf-8")
        if "\r\n" in text:
            text = text.replace("\r\n", "\n")
        if not text.endswith("\n"):
            text += "\n"
        if any(line.strip() == HEREDOC for line in text.splitlines()):
            sys.exit(f"{src} 里出现了 heredoc 结束符 {HEREDOC}，换一个再来")
        parent = str(pathlib.PurePosixPath(dest).parent)
        if parent not in seen_dirs:
            seen_dirs.add(parent)
            out.append(f"{INDENT}mkdir -p {parent}")
        out.append(f"{INDENT}cat > {dest} <<'{HEREDOC}'")
        for line in text.splitlines():
            out.append(f"{INDENT}{line}" if line else "")
        out.append(f"{INDENT}{HEREDOC}")
    out.append(f"{INDENT}chmod +x src/android/build-native.sh")
    return "\n".join(out)


HEAD = """\
# DPRecorder → Android。手工维护：本文件由 tools/gen_ci_workflow.py 生成后贴到仓库，
# 生成器读的是本地 android/ 工程（那里有注释更完整的版本）。
#
# 只做一件事：在干净的 Ubuntu runner 上，从 tag v1.2.8 出发
#   1) 应用 patches/android-port.patch（Rust 侧 5 处安卓适配）
#   2) 铺开 android/ Gradle 宿主工程
#   3) cargo ndk 编出 libdps_ui.so → gradle assembleDebug
#   4) 上传 APK
name: android

on:
  workflow_dispatch:
  push:
    branches: [main]
    paths:
      - .github/workflows/android.yml

permissions:
  contents: read

concurrency:
  group: android-${{ github.ref }}
  cancel-in-progress: true

jobs:
  apk:
    runs-on: ubuntu-latest
    # 冷缓存下单核编 FFmpeg 链接的 dps-ui 大概 30-45 分钟，给足余量。
    timeout-minutes: 120
    steps:
      # 不用 actions/checkout：fork 默认只复制了默认分支，没有 tag，
      # `ref: v1.2.8` 拉不到。直接从上游浅克隆那一个 tag 最省事，
      # 也保证编的就是我们本地验证过的那棵树。
      - name: 取上游 v1.2.8
        run: |
          git clone --depth 1 --branch v1.2.8 https://github.com/DaogeMM/DPRecorder.git src
          git -C src log --oneline -1
"""

BODY = """\
      - name: 应用 Rust 侧补丁
        run: |
          cd src
          git apply --verbose patches/android-port.patch

      - name: JDK 21
        uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: '21'

      # 不用 android-actions/setup-android@v3：它启动时会跑 `sdkmanager tools`，
      # 而 `tools` 这个包已经从 SDK 仓库里下架了，直接 exit 1。
      # runner 镜像里本来就带 SDK 和 cmdline-tools，自己调 sdkmanager 更稳。
      - name: Android SDK
        run: |
          : "${ANDROID_HOME:=/usr/local/lib/android/sdk}"
          export ANDROID_HOME
          echo "ANDROID_HOME=$ANDROID_HOME" >> "$GITHUB_ENV"
          SDKMANAGER="$(ls "$ANDROID_HOME"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | head -1)"
          [ -n "$SDKMANAGER" ] || { echo "找不到 sdkmanager，SDK 布局变了" >&2; exit 1; }
          echo "SDKMANAGER=$SDKMANAGER" >> "$GITHUB_ENV"
          yes 2>/dev/null | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null || true
          echo "sdkmanager: $SDKMANAGER"

      - name: NDK + platform + build-tools
        run: |
          # r29 是最新一版；万一仓库里还没同步，就往下退两级。
          for v in 29.0.14206865 28.2.13676358 27.0.12077973; do
            if "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --install "ndk;$v" >/dev/null 2>&1; then
              echo "NDK: $v"
              break
            fi
          done
          "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --install "platforms;android-36"
          for bt in 36.0.0 35.0.0; do
            "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --install "build-tools;$bt" >/dev/null 2>&1 && break
          done
          ls "$ANDROID_HOME/ndk" "$ANDROID_HOME/platforms"

      - name: Rust + aarch64 target
        uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android

      - name: 缓存 cargo
        uses: Swatinem/rust-cache@v2
        with:
          workspaces: src
          key: android-arm64

      - name: 环境自检
        run: |
          java -version 2>&1 | head -1
          cargo -V
          rustc -V
          ls "$ANDROID_HOME/ndk"

      - name: cargo-ndk
        # taiki-e/install-action 没有 cargo-ndk 这个快捷名，直接编一个（约 1 分钟）。
        run: cargo install cargo-ndk --locked

      - name: 编 libdps_ui.so
        run: |
          cd src
          bash android/build-native.sh

      - name: Gradle 8.13
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.13'

      - name: 打 APK
        run: |
          cd src/android
          gradle --no-daemon --stacktrace assembleDebug

      - name: 汇总产物
        run: |
          ls -la src/android/app/build/outputs/apk/debug/
          unzip -l src/android/app/build/outputs/apk/debug/app-debug.apk | head -20

      - name: 上传 APK
        uses: actions/upload-artifact@v4
        with:
          name: DPRecorder-${{ github.run_number }}-arm64-v8a
          path: src/android/app/build/outputs/apk/debug/app-debug.apk
          if-no-files-found: error
          compression-level: 0
"""


def main() -> None:
    print(HEAD, end="")
    print(emit_writer())
    print(BODY, end="")


if __name__ == "__main__":
    main()
