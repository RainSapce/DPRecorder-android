# 编译 Rust 侧（libdps_engine.so）并塞进 jniLibs。
#
# 用法（在仓库根或 android/ 下都行）：
#   powershell -ExecutionPolicy Bypass -File android\build-native.ps1
#   powershell -ExecutionPolicy Bypass -File android\build-native.ps1 -Profile dev
#
# 前置：
#   rustup target add aarch64-linux-android
#   cargo install cargo-ndk
#   Android SDK + NDK（ANDROID_NDK_HOME 或 ANDROID_HOME/ndk/<ver>）

param(
    [ValidateSet("release", "dev")] [string]$Profile = "release"
)

$ErrorActionPreference = "Stop"

# android/ 的上一级是仓库根
$Root = Split-Path -Parent $PSScriptRoot
$Target = "aarch64-linux-android"
$Abi = "arm64-v8a"

function Require-Command($Name, $Hint) {
    if (-not (Get-Command $Name -ErrorAction SilentlyContinue)) {
        throw "找不到 $Name。$Hint"
    }
}

Require-Command cargo "先装 Rust：https://rustup.rs"
Require-Command cargo-ndk "先执行 cargo install cargo-ndk"

# ---- NDK ----
if (-not $env:ANDROID_NDK_HOME) {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    $ndkRoot = Join-Path $sdk "ndk"
    if (Test-Path $ndkRoot) {
        $latest = Get-ChildItem $ndkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($latest) { $env:ANDROID_NDK_HOME = $latest.FullName }
    }
    if (-not $env:ANDROID_NDK_HOME) {
        throw "找不到 NDK。设置 ANDROID_NDK_HOME，或用 sdkmanager 装一个 (ndk;27.x)。"
    }
}
Write-Host "NDK: $env:ANDROID_NDK_HOME" -ForegroundColor DarkGray

# ---- 编 dps-android ----
# 编新宿主 crate（`DPS/dps-android`），不是原来的 `dps-ui`：界面已搬到 Kotlin/Compose，
# 这里只要引擎 + JNI 控制面。Android 构建不需要 FFmpeg 静态库
# （视频走 MediaCodec，音频走 symphonia）。
$outDir = Join-Path $Root "android\app\src\main\jniLibs"
$cargoArgs = @("ndk", "-t", $Abi, "-o", $outDir, "build", "-p", "dps-android")
if ($Profile -eq "release") { $cargoArgs += "--release" }

Write-Host "cargo $($cargoArgs -join ' ')" -ForegroundColor Cyan
Push-Location $Root
try {
    & cargo @cargoArgs
    if ($LASTEXITCODE -ne 0) { throw "cargo ndk 失败（exit $LASTEXITCODE）" }
} finally {
    Pop-Location
}

$so = Join-Path $outDir "$Abi\libdps_engine.so"
if (-not (Test-Path $so)) { throw "没生成 $so" }

# cargo ndk 输出的是未剥离的产物（debug 下 275MB），先 strip。
$strip = Get-ChildItem (Join-Path $env:ANDROID_NDK_HOME "toolchains\llvm\prebuilt") -Directory |
    ForEach-Object { Join-Path $_.FullName "bin\llvm-strip.exe" } |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if ($strip) { & $strip --strip-unneeded $so }

# C++ 运行时：libdps_engine.so 的 DT_NEEDED 里有 libc++_shared.so（oboe 等 C++ 依赖），
# 不一起打包，System.loadLibrary 会抛 UnsatisfiedLinkError —— 表现为“一打开就闪退”。
$libcxx = Get-ChildItem (Join-Path $env:ANDROID_NDK_HOME "toolchains\llvm\prebuilt") -Directory |
    ForEach-Object { Join-Path $_.FullName "sysroot\usr\lib\aarch64-linux-android\libc++_shared.so" } |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if ($libcxx) {
    $dest = Join-Path $outDir "$Abi\libc++_shared.so"
    Copy-Item $libcxx $dest -Force
    if ($strip) { & $strip --strip-unneeded $dest }
    Write-Host "C++ runtime -> $dest" -ForegroundColor Green
} else {
    Write-Warning "没找到 libc++_shared.so，装到设备上会一闪退"
}

$size = [math]::Round((Get-Item $so).Length / 1MB, 2)
Write-Host "OK -> $so ($size MB)" -ForegroundColor Green
Write-Host "接着跑：cd android; gradlew assembleDebug" -ForegroundColor Green
