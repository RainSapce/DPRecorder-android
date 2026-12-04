#!/usr/bin/env bash
# 编译 Rust 侧（libdps_ui.so）并塞进 jniLibs —— Linux / WSL 版。
#
# 用法（仓库根或 android/ 下都行）：
#   bash android/build-native.sh            # release
#   bash android/build-native.sh dev        # 调试版，体积大、跑得慢，仅排错用
#
# 前置：
#   rustup target add aarch64-linux-android
#   cargo install cargo-ndk
#   Android SDK（platforms;android-36 / build-tools）+ NDK
#
# 环境变量（都没设时按常见路径猜）：
#   ANDROID_HOME       SDK 根目录
#   ANDROID_NDK_HOME   NDK 根目录（没设则找 $ANDROID_HOME/ndk/*）
#   GH_PROXY           可选，GitHub 反代前缀，如 https://gh-proxy.com
set -euo pipefail

PROFILE="${1:-release}"
case "$PROFILE" in
    release) CARGO_PROFILE_FLAG="--release" ;;
    dev)     CARGO_PROFILE_FLAG="" ;;
    *) echo "用法: $0 [release|dev]" >&2; exit 2 ;;
esac

# android/ 的上一级是仓库根
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# 两个 ABI 都出：引擎现在是纯 Rust，没有预编译第三方 .a 需要对齐，32 位也能编。
# 手上那台测试机只报了 armeabi-v7a，只打 arm64 会 INSTALL_FAILED_NO_MATCHING_ABIS。
# 只想编一个时可以 `ABIS="arm64-v8a" bash android/build-native.sh` 覆盖。
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
OUT_DIR="$ROOT/android/app/src/main/jniLibs"

# ABI -> rust target triple（cargo ndk 自己认 ABI 名，这里只是给 cargo fetch 用）
triple_of() {
    case "$1" in
        arm64-v8a)   echo aarch64-linux-android ;;
        armeabi-v7a) echo armv7-linux-androideabi ;;
        x86_64)      echo x86_64-linux-android ;;
        x86)         echo i686-linux-android ;;
        *)           echo "" ;;
    esac
}
# ABI -> NDK sysroot 里的目录名（和 rust target 不完全一致：armv7 是 arm-linux-androideabi）
sysroot_of() {
    case "$1" in
        arm64-v8a)   echo aarch64-linux-android ;;
        armeabi-v7a) echo arm-linux-androideabi ;;
        x86_64)      echo x86_64-linux-android ;;
        x86)         echo i686-linux-android ;;
        *)           echo "" ;;
    esac
}

command -v cargo    >/dev/null || { echo "先装 Rust：https://rustup.rs" >&2; exit 1; }
command -v cargo-ndk >/dev/null || { echo "先执行 cargo install cargo-ndk" >&2; exit 1; }

# ---- SDK / NDK ----
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-}}"
if [ -z "$ANDROID_HOME" ]; then
    for d in "$HOME/Android/Sdk" "$HOME/android-sdk" /opt/android-sdk /usr/lib/android-sdk; do
        [ -d "$d" ] && ANDROID_HOME="$d" && break
    done
fi
[ -n "$ANDROID_HOME" ] || { echo "找不到 Android SDK：请设 ANDROID_HOME" >&2; exit 1; }
export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"

if [ -z "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1)"
fi
# 不少人（包括 WSL 里的常见装法）是把 NDK 单独解压出来的，不在 SDK 目录下。
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
    for d in "$HOME"/android-ndk* /opt/android-ndk* /usr/local/android-ndk*; do
        [ -d "$d/toolchains" ] && ANDROID_NDK_HOME="$d" && break
    done
fi
[ -n "${ANDROID_NDK_HOME:-}" ] || { echo "找不到 NDK：请设 ANDROID_NDK_HOME" >&2; exit 1; }
export ANDROID_NDK_HOME ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
echo "SDK: $ANDROID_HOME"
echo "NDK: $ANDROID_NDK_HOME"

# ---- 失效的依赖地址 ----
# 上游几个 fork 的账号 `2278535805` 已改名为 `Mivik`，旧地址一律 404。
# 不直接改 Cargo.toml / Cargo.lock：一处 URL 改动会让同一个 miniquad 变成两个 source，
# 编译期报一堆「expected miniquad::UniformType, found miniquad::UniformType」。
# 所以只在 git 传输层做 URL 重写（cargo 的 [patch] 救不了「git 依赖的传递 git 依赖」，
# source 替换也不支持 git 源）。
#
# 可选环境变量 GH_PROXY：GitHub 反代前缀（如 https://gh-proxy.com），国内直连
# github 的 git 通道经常卡到超时。注意 insteadOf 只做一次前缀替换，所以改名规则
# 和反代前缀要拼在一起写。
PREFIX="${GH_PROXY:+${GH_PROXY%/}/}"
# 每项是「新地址|旧地址」：url.<新>.insteadOf = <旧>，即看到旧地址就换成新地址。
_renames=(
    "https://github.com/Mivik/prpr-macroquad|https://github.com/2278535805/prpr-macroquad"
    "https://github.com/Mivik/prpr-miniquad|https://github.com/2278535805/prpr-miniquad"
    "https://github.com/Mivik/sasa|https://github.com/2278535805/sasa"
)
_i=0
for _pair in "${_renames[@]}"; do
    declare -x "GIT_CONFIG_KEY_$_i=url.${PREFIX}${_pair%%|*}.insteadOf"
    declare -x "GIT_CONFIG_VALUE_$_i=${_pair##*|}"
    _i=$((_i + 1))
done
if [ -n "$PREFIX" ]; then
    declare -x "GIT_CONFIG_KEY_$_i=url.${PREFIX}https://github.com/.insteadOf"
    declare -x "GIT_CONFIG_VALUE_$_i=https://github.com/"
    _i=$((_i + 1))
fi
declare -x "GIT_CONFIG_COUNT=$_i"
unset _renames _pair _i PREFIX
# .cargo/config.toml 里开了 git-fetch-with-cli，上面的重写才会生效
export CARGO_NET_GIT_FETCH_WITH_CLI=true
export GIT_TERMINAL_PROMPT=0

# ---- 把「只存在于合并历史里的 commit」灌进 cargo 的 git 缓存 ----
# prpr-macroquad 被锁定的 60ded482 不在任何分支 tip 上（父提交一个是 fork 自己的分支、
# 一个是当时的 upstream master，而 master 后来被重置过）。GitHub 允许按 SHA 取，
# 但 `git clone` 不会带下来，cargo 首次克隆因此报 "revision ... not found"。
# 做法：先让它克隆（失败也会留下缓存目录），再把缺的 commit 单独 fetch 进去，重试几轮。
MQ_REV="60ded48293ae93b7d17b2cf614a9c3f5abc7e61d"
CARGO_GIT_DB="${CARGO_HOME:-$HOME/.cargo}/git/db"

seed_repo() {
    local db="$1" url="$2" rev="$3"
    rm -rf "$db"; mkdir -p "$db"
    git init -q --bare "$db" || return 1
    git -C "$db" remote add origin "$url" 2>/dev/null || true
    git -C "$db" fetch -q --force --update-head-ok origin "+refs/heads/*:refs/remotes/origin/*" 2>/dev/null
    git -C "$db" fetch -q --force --update-head-ok origin "+$rev:refs/commit/$rev" || return 1
    echo "  补进 $(basename "$db") @ ${rev:0:8}"
}

prepare_git_cache() {
    local round db first_triple
    first_triple="$(triple_of "${ABIS%% *}")"
    for round in 1 2 3; do
        cargo fetch --target "$first_triple" >/dev/null 2>&1 && return 0
        # 第一轮失败可能只是 crates.io 索引没拉完，缓存目录还没建出来，所以多跑几轮
        for db in "$CARGO_GIT_DB"/prpr-macroquad-*; do
            [ -d "$db" ] || continue
            git -C "$db" cat-file -e "$MQ_REV" 2>/dev/null && continue
            seed_repo "$db" "https://github.com/2278535805/prpr-macroquad" "$MQ_REV"
        done
    done
    echo "警告：依赖没能全部拉下来，继续编译（可能直接失败）" >&2
    return 0
}

echo "拉取依赖……"
prepare_git_cache

# ---- 编 dps-android ----
# 编的是新宿主 crate（`DPS/dps-android`），不是原来的 `dps-ui`：界面已经搬到
# Kotlin/Compose，这里只要引擎 —— 谱面解析、判定、GL 渲染，外加一层 JNI 控制面。
# 因此 Android 构建**不需要 FFmpeg 静态库**（视频走 MediaCodec，音频走 symphonia）。
STRIP="$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-strip 2>/dev/null | head -1)"
cd "$ROOT"

for ABI in $ABIS; do
    TRIPLE="$(triple_of "$ABI")"
    SYSROOT_ABI="$(sysroot_of "$ABI")"
    [ -n "$TRIPLE" ] || { echo "不认识的 ABI: $ABI" >&2; exit 2; }
    if ! rustup target list --installed 2>/dev/null | grep -qx "$TRIPLE"; then
        echo "缺 rust target，先补：rustup target add $TRIPLE" >&2
        exit 1
    fi

    echo "==== $ABI ($TRIPLE) ===="
    echo "cargo ndk -t $ABI -o $OUT_DIR build -p dps-android $CARGO_PROFILE_FLAG"
    # shellcheck disable=SC2086
    cargo ndk -t "$ABI" -o "$OUT_DIR" build -p dps-android $CARGO_PROFILE_FLAG

    SO="$OUT_DIR/$ABI/libdps_engine.so"
    [ -f "$SO" ] || { echo "没生成 $SO" >&2; exit 1; }

    # 剥符号：不剥 12MB+（AGP 自己那步 strip 需要 ndkVersion，单独装的 NDK 认不出来，
    # 这里直接用 NDK 的 llvm-strip 做掉，省得依赖 Gradle 那边的配置）。
    if [ -n "$STRIP" ]; then
        "$STRIP" --strip-unneeded "$SO" && echo "stripped: $(du -h "$SO" | cut -f1)"
    fi

    # ---- C++ 运行时 ----
    # 引擎 so 的 DT_NEEDED 里有 libc++_shared.so。不把它一起打进 APK，
    # `System.loadLibrary("dps_engine")` 就会抛
    # UnsatisfiedLinkError: library "libc++_shared.so" not found —— 表现为**一打开就闪退**，
    # 且 logcat 里只有一行 nativeloader，容易误判成 Rust 代码有问题。
    # 必须用同一个 NDK 里那一份，ABI/版本才对得上。
    LIBCXX_SRC="$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/sysroot/usr/lib/"$SYSROOT_ABI"/libc++_shared.so 2>/dev/null | head -1)"
    if [ -n "$LIBCXX_SRC" ]; then
        cp -f "$LIBCXX_SRC" "$OUT_DIR/$ABI/"
        # 未剥离 7~9MB，strip 后 0.9~1.4MB
        [ -n "$STRIP" ] && "$STRIP" --strip-unneeded "$OUT_DIR/$ABI/libc++_shared.so"
        echo "C++ runtime: $(du -h "$OUT_DIR/$ABI/libc++_shared.so" | cut -f1)"
    else
        echo "警告：没找到 $ABI 的 libc++_shared.so，APK 装到设备上会一闪退" >&2
    fi

    echo "OK -> $SO ($(du -h "$SO" | cut -f1))"
done

if [ "$PROFILE" = "release" ]; then
    echo "接着跑：cd android && ./gradlew assembleRelease"
else
    echo "接着跑：cd android && ./gradlew assembleDebug（dev 版很慢，只用来排错）"
fi
