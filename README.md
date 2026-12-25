# DPRecorder

**Phigros / RPE 谱面渲染器**（桌面端 + Android 移植版）

> **本仓库是 Android 移植分支（DPRecorder-android）**：由 **RainSpace**（[@RainSapce](https://github.com/RainSapce)）维护，fork 自 [DaogeMM/DPRecorder](https://github.com/DaogeMM/DPRecorder)，桌面端代码与上游保持同步，另含 Android 版（`android/` 工程 + `DPS/dps-android/` 宿主 crate）。Android 版说明见 [`android/README.md`](android/README.md)，给 AI 编码代理 / 贡献者的仓库操作指南见 [`docs/AGENT.md`](docs/AGENT.md)。

> [!WARNING]
> **本项目是 vibe coding 的产物。** 代码、文档、重构与整合大量由 AI 生成 —— 用的是 **DeepSeek V4.1 Flash**（DeepSeek 官方 API，模型 id `deepseek-flash`），人类作者负责提需求、做决定与验收。AI 输出**可能包含错误、过时或不安全的内容**，一切以仓库里的代码和你在本机的实测结果为准；构建、提交、再分发之前请自行审查与测试。完整声明见 [`NOTICE`](NOTICE) 第 1 节。

| 路径 | 作用 |
| --- | --- |
| `DPS/` | 引擎与播放器，6 个 crate：`dps`（核心库）、`dps-ui`、`dps-android`（Android 宿主 + JNI 桥，编出 `libdps_engine.so`）、`dps-main`（瘦入口 exe）、`prpr-avc`（音视频编解码）、`prpr-pbc`（谱面转换 CLI） |
| `DPR/` | Tauri 2 桌面端：`DPR/src/` 是 Vue 3 + Vuetify 界面（顶部 `Render` / `Editor` 切换），`DPR/src-tauri/` 是 Rust 后端（crate `dpr`，exe `DPRecorder.exe`；编辑器的预览窗口也由它拉起，代码在 `src/dpe/`） |
| `android/` | Android 版：Gradle 工程 + Kotlin / Jetpack Compose 界面（按桌面端复刻 Render / Editor 两套页面与配置项） |
| `assets/` | 随仓库分发的运行资源（默认皮肤、字体、音效、图标）；Android 构建时由 Gradle 任务 `syncEngineAssets` 平铺到 APK 的 `assets/` |
| `docs/` | 技术说明：`docs/rpen-rendering.md`（RPEN 噪域与渲染改动）、`docs/AGENT.md`（AI 编码代理 / 贡献者指南） |
| `Cargo.toml` | 工作区根，8 个成员：`DPS/` 的 6 个 + `DPR/src-tauri` + `DPR/pez-icon` |

## fork 网络

```text
DaogeMM/DPRecorder（上游，桌面端）
└─ RainSapce/DPRecorder-android（本仓库）—— fork，桌面端同步上游，新增 android/ 与 DPS/dps-android/

Phigros（Pigeon Games，闭源游戏）—— 谱面格式与素材被非官方引用
└─ Phira（TeamFlos，GPL-3.0，prpr 引擎）
   ├─ phira-render（TeamFlos，Apache-2.0，Phira 谱面渲染器）
   │  └─ Phi-Recorder（2278535805，GPL-3.0）
   │     └─ DPR/   ← 本仓库的桌面渲染器，整个目录是它的 fork
   ├─ phire（2278535805，GPL-3.0；crate 原名 phire / phire-ui）
   │  └─ DPS/   ← 本仓库的引擎，整个目录是它的 fork
   └─ Phira-Pro（Phira-Pro，GPL-3.0）
      └─ DPS/dps/src/core/block_area/   ← 噪域（blockArea）实现，逐字移植

RE:CH-RZL-RUST（CHCAT1320，MIT，Rizline 播放器 / 离线渲染器，不在这条谱系上）
└─ DPS/dps/src/rizline/   ← Rizline 谱面的判定线、按键与演出，逐行移植

Mil-Recorder（Maturing-Etern，GPL-3.0，基于 easy-phi 的 Milthm 渲染器，不在上面这条谱系上）
└─ DPS/dps/src/scene/game.rs 的 Milthm UI   ← HUD、判定线、命中特效与背景处理照它改写

PhiZone/player（MPL-2.0，PhiZone 谱面播放器，不在上面这条谱系上）
└─ DPS/dps/src/core/shaders/   ← 10 个基础片段着色器逐字取自 static/game/shaders/
```

| 本仓库 | 直接上游 | 许可证 |
| --- | --- | --- |
| `DPR/`（渲染器，crate `dpr`） | [2278535805/Phi-Recorder](https://github.com/2278535805/Phi-Recorder)（旧名 `phigros-recorder`、`Not-Phira-render`，旧地址会重定向），再往上 [TeamFlos/phira-render](https://github.com/TeamFlos/phira-render) | GPL-3.0（含按 Apache-2.0 提供的上游代码，单向兼容） |
| `DPS/`（引擎，crate `dps` / `dps-ui` / `dps-android` / `dps-main` / `prpr-avc` / `prpr-pbc`） | [2278535805/phire](https://github.com/2278535805/phire)，再往上 [TeamFlos/phira](https://github.com/TeamFlos/phira) 的 `prpr` 引擎；`dps-android` 为本仓库新增（Android 宿主） | GPL-3.0 |
| `android/`、`DPS/dps-android/`（Android 移植） | 本仓库桌面端代码（[DaogeMM/DPRecorder](https://github.com/DaogeMM/DPRecorder) 的 fork） | GPL-3.0 |
| `DPS/dps/src/core/block_area/`（噪域） | [Phira-Pro/Phira-Pro](https://github.com/Phira-Pro/Phira-Pro) | GPL-3.0 |
| `DPS/dps/src/rizline/`（Rizline 谱面渲染） | [CHCAT1320/re-ch-rzl-rust](https://github.com/CHCAT1320/re-ch-rzl-rust)（RE:CH-RZL-RUST，Rizline 播放器与离线渲染器）—— 只去掉音频播放、按本仓库的 macroquad fork 调了文字接口，绘制逻辑原样移植 | MIT（`LICENSES/MIT-ch-rzl-rust.txt`；与 GPL-3.0 兼容，并入后整体按 GPL-3.0 分发） |
| `DPS/dps/src/scene/game.rs` 的 Milthm UI、`appendant.milthm.zip` 的素材整理 | [Maturing-Etern/Mil-Recorder](https://github.com/Maturing-Etern/Mil-Recorder)（基于 easy-phi 的 Milthm 自制谱渲染器）—— HUD 布局、判定线与判定圈、打击特效（命中圈 + 散射粒子）、背景压暗糊化、按键音与长条都照它的实现改写（Rust 重写，非逐行拷贝） | GPL-3.0 |
| `DPS/dps/src/core/shaders/` 的 10 个基础着色器 | [PhiZone/player](https://github.com/PhiZone/player) 的 `static/game/shaders/`（commit `5b19054`），仅调整换行与文件名；谱面自带的 `.glsl` 按它的片段着色器约定加载 | MPL-2.0（`LICENSES/MPL-2.0.txt`；与 GPL-3.0 兼容，并入后整体按 GPL-3.0 分发） |

上游依赖里还有几个自定义 fork，都在 `github.com/2278535805/` 下：[`prpr-macroquad`](https://github.com/2278535805/prpr-macroquad)、[`prpr-miniquad`](https://github.com/2278535805/prpr-miniquad)、[`sasa`](https://github.com/2278535805/sasa)、[`oboe-rs`](https://github.com/2278535805/oboe-rs) —— 它们对应的上游项目（macroquad / miniquad / sasa / oboe-rs）版权归各自作者。逐项出处与致谢见 [`NOTICE`](NOTICE)。

## 构建方式

### Android 版（本仓库主要用途）

**直接安装**：到 [Releases](https://github.com/RainSapce/DPRecorder-android/releases) 下载最新的 `DPRecorder-vX.Y.Z-android-dual-abi.apk`。它是 **arm64-v8a + armeabi-v7a 双 ABI、debug 签名**的侧载包（自用 / 测试用途，不走商店）。

从源码构建需要 JDK 21、Android SDK（`platforms;android-36`、build-tools 36.x）、NDK（r29）、`cargo-ndk`，以及 Rust 目标 `aarch64-linux-android` / `armv7-linux-androideabi`。

**方式一：GitHub Actions（推荐）** —— 推送到 `main` 自动触发 `.github/workflows/android.yml`，编译两个 ABI 的原生库并打包 APK，到 Actions 页面对应 run 的 artifact 下载（`DPRecorder-<run_number>-dual-abi`，内含 `app-debug.apk`）。也可在 Actions 页面手动 `Run workflow`。

**发布 Release** —— 推送 `v*` 标签（如 `git push origin v1.4.0`），或在 Actions 页面手动运行 `release` 工作流并填 tag；`.github/workflows/release.yml` 会按同样的双 ABI 流程编译，创建 GitHub Release 并附上 `DPRecorder-<tag>-android-dual-abi.apk`。发版前先把版本号改成一致：根 `Cargo.toml` 的 `[workspace.package] version` 与 `android/app/build.gradle.kts` 的 `versionName` / `versionCode`。

**方式二：本地构建**

```bash
# 0) 首次构建先给旧 fork 依赖做地址重写（否则 cargo 拉 404），见 android/README.md §4.2

# 1) 两个 ABI 的 libdps_engine.so → android/app/src/main/jniLibs/<abi>/
cargo ndk -t arm64-v8a   -o android/app/src/main/jniLibs build -p dps-android --release
cargo ndk -t armeabi-v7a -o android/app/src/main/jniLibs build -p dps-android --release

# 2) 从 NDK sysroot 拷 libc++_shared.so（两个 ABI 各一份，缺了会一打开就闪退）
NDK=$ANDROID_NDK_HOME
cp "$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" \
   android/app/src/main/jniLibs/arm64-v8a/
cp "$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/arm-linux-androideabi/libc++_shared.so" \
   android/app/src/main/jniLibs/armeabi-v7a/

# 3) 打包 APK
cd android && ./gradlew assembleDebug
# 产物: android/app/build/outputs/apk/debug/app-debug.apk
```

- `local.properties` 里写 `sdk.dir=<Android SDK 路径>`；`.so`、`local.properties`、`build/` 都不进仓库。
- 更详细的移植说明、已知限制与排查见 [`android/README.md`](android/README.md)。

### 桌面端（与上游一致）

需要 Windows 10/11 (x64)、Rust（MSVC target）、Microsoft C++ Build Tools、WebView2 Runtime、Node.js 20.19+ 或 22.12+ + pnpm。**出片**用的 `ffmpeg.exe` 不用预装：程序没检测到时会提示「尝试下载 FFmpeg」，自动放进程序目录的 `ffmpeg\`（也可以自己放到程序目录、`PATH`，或在设置里指定路径）。

初次构建按顺序走：

1. **FFmpeg 静态库**（`prpr-avc` 链接用，仓库不带）：到 [prpr-avc-ffmpeg](https://github.com/TeamFlos/prpr-avc-ffmpeg/releases/latest) 下载 `x86_64-pc-windows-msvc.tar.gz`，把里面的 `libavcodec.a`、`libavformat.a`、`libavutil.a`、`libswresample.a`、`libswscale.a` 解压到 `DPS\prpr-avc\static-lib\x86_64-pc-windows-msvc\`。这个预编译包不用 FFmpeg 源码，直接用即可；它不含 zlib，仓库在该目录放了 `z.lib`（缺了链接器会报 `LNK1181: 无法打开输入文件 z.lib`）。想换自己编的一套就设 `PRPR_AVC_LIBS` 指向那个目录。
2. **前端依赖**：`pnpm --dir DPR install`（只需一次）。
3. **网页版引擎**（编辑器预览用，产物不进仓库）：`powershell -NoProfile -ExecutionPolicy Bypass -File DPR\public\player\build.ps1`。需要 `rustup target add wasm32-unknown-unknown`，以及 `cargo install wasm-bindgen-cli --version 0.2.129`（版本要与 `Cargo.lock` 里的 `wasm-bindgen` 一致，脚本从 `%USERPROFILE%\.cargo\bin` 或 `PATH` 找它）。

```powershell
cd <仓库根>

.\run_recorder.bat              # 开发模式启动记录器（等价于在 DPR\ 里 cargo tauri dev）
.\run_simulator.bat             # 开发模式启动 DPSimulator（cargo run -p dps-main）

cd DPR
cargo tauri build               # 出安装包 → <仓库根>\target\release\bundle\
```

- 只编 Rust 后端：`cargo build -p dpr` → `target\debug\DPRecorder.exe`；无界面渲染：`DPRecorder.exe --render -i <谱面.pez|.json> -o <输出目录>`；批量 / 监视：`--batch <目录>` / `--watch <目录>`（可加 `-o` / `-c` 透传给每张谱面）；另有 `--preview` / `--play` / `--tweakoffset`。
- 预览窗口：`cargo build -p dpr` 之后由界面里的「预览」拉起（入口是 `DPRecorder.exe dpe-preview --input <谱面>`，用法见 `DPRecorder.exe dpe-preview --help`）。
- 只要引擎：`cargo build -p dps-main` → `target\debug\DPSimulator.exe`；谱面格式转换：`cargo run -p prpr-pbc -- <输入> <输出.pbc>`。
- `cargo build -p dpr` 默认是 dev 形态（不把前端打进 exe，加载 `devUrl`，要配合 `pnpm dev`）；正式形态带 `--features custom-protocol`，`cargo tauri build` 就是。改过前端要先 `pnpm build` 才会进 exe。
- `prpr-avc` 需要的 FFmpeg 静态库**不在仓库里**（见上面第 1 步，`DPS/prpr-avc/static-lib/<TARGET>/`，可用 `PRPR_AVC_LIBS` 覆盖），缺了编不过。
- `macroquad`、`miniquad`、`sasa` 三个 fork 的上游仓库已不可访问，源码随仓库放在 `DPS/vendor/`，根 `Cargo.toml` 用 `[patch]` 指过去（来源与 commit 见 `DPS/vendor/README.md`）。各子 crate 不用改依赖写法；升级这几个库时替换 `DPS/vendor/` 内容并更新 `Cargo.lock`。
- `target/` 默认在仓库根、已被 `.gitignore` 排除；用 `CARGO_TARGET_DIR` 或 `.cargo/config.toml` 改到别处也可以，构建脚本会按这两处找产物。DPR 的运行时工作目录跟着 exe 走（`assets/`、`config.toml`、`appendant/`、`output/`、`logs/` 等都在 exe 旁边）。

## 许可与出处

- 整体以 [GNU GPL-3.0](LICENSE) 发布；逐项出处、版权与致谢见 [`NOTICE`](NOTICE)，第三方组件与依赖的许可证见 [`LICENSES/`](LICENSES/)、[`Cargo.lock`](Cargo.lock)、[`DPR/pnpm-lock.yaml`](DPR/pnpm-lock.yaml)。
- **非官方**：与 Pigeon Games（Phigros）、TeamFlos（Phira）均无任何隶属、授权或赞助关系；相关游戏名与商标归各自权利人。请勿用它伪造游玩成绩或官方内容。

界面与配置项仍在变动，细节一律以代码与实测为准。本仓库（Android 移植分支，维护者 **RainSpace** / [@RainSapce](https://github.com/RainSapce)）的问题与建议请在本仓库开 [Issue](https://github.com/RainSapce/DPRecorder-android/issues)；桌面端上游的问题请找 [DaogeMM/DPRecorder](https://github.com/DaogeMM/DPRecorder)。
