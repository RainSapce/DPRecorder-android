#!/usr/bin/env bash
# 在 WSL / Linux 里出 APK。`android/build-native.sh` 之后跑这个。
#
# 用法：
#   bash android/build-apk.sh              # release
#   bash android/build-apk.sh debug        # debug
#
# 为什么需要这个脚本（而不是直接 ./gradlew）：
#   1. local.properties 里 sdk.dir 是 Windows 形态的 `C:/Users/.../Android/Sdk`，
#      WSL 里 `C:/` 不是路径 → "SDK location not found"。这个文件被 .gitignore 掉、
#      属于机器本地配置，所以脚本按当前环境重写它。
#   2. 系统默认 JDK 是 27，AGP 解析 Java 版本时直接炸（报错信息只有一个 "27.0.1.1"）。
#      必须显式指到 21。
set -euo pipefail

VARIANT="${1:-release}"
case "$VARIANT" in
    release) TASK="assembleRelease" ;;
    debug)   TASK="assembleDebug" ;;
    *) echo "用法: $0 [release|debug]" >&2; exit 2 ;;
esac

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# ---- JDK ----
if [ -z "${JAVA_HOME:-}" ] || ! "$JAVA_HOME/bin/java" -version >/dev/null 2>&1; then
    for d in /usr/lib/jvm/java-21-openjdk /usr/lib/jvm/java-17-openjdk \
             /usr/lib/jvm/java-21-openjdk-amd64 /usr/lib/jvm/java-17-openjdk-amd64; do
        [ -x "$d/bin/java" ] && JAVA_HOME="$d" && break
    done
fi
[ -n "${JAVA_HOME:-}" ] || { echo "找不到 JDK 17/21" >&2; exit 1; }
export JAVA_HOME
echo "JAVA_HOME: $JAVA_HOME"

# ---- SDK ----
if [ -z "${ANDROID_HOME:-}" ]; then
    for d in /root/android-sdk /opt/android-sdk "$HOME/Android/Sdk" "$HOME/android-sdk" \
             "/mnt/c/Users/$USER/AppData/Local/Android/Sdk"; do
        [ -d "$d/platforms" ] && ANDROID_HOME="$d" && break
    done
fi
[ -n "${ANDROID_HOME:-}" ] || { echo "找不到 Android SDK：设 ANDROID_HOME" >&2; exit 1; }
export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"
echo "ANDROID_HOME: $ANDROID_HOME"

# 用 ANDROID_HOME 覆盖 local.properties（AGP 里 local.properties 优先级更高）
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > "$HERE/local.properties"

cd "$HERE"
echo "gradlew $TASK"
./gradlew "$TASK" --console=plain

APK="$HERE/app/build/outputs/apk/$VARIANT/app-$VARIANT.apk"
[ -f "$APK" ] && echo "OK -> $APK ($(du -h "$APK" | cut -f1))"
