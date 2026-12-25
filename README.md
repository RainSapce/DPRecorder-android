# DPRecorder-android

**DPRecorder 的 Android 移植分支** · Phigros / RPE 谱面渲染器（桌面端 + Android）

> **Android 移植分支（DPRecorder-android）**：由 **RainSpace**（[@RainSapce](https://github.com/RainSapce)）维护，fork 自 [DaogeMM/DPRecorder](https://github.com/DaogeMM/DPRecorder)，桌面端与上游同步。Android 移植说明见 [`android/README.md`](android/README.md)，AI 编码代理 / 贡献者指南见 [`docs/AGENT.md`](docs/AGENT.md)，完整出处与致谢见 [`NOTICE`](NOTICE)。

> [!WARNING]
> **本项目是 vibe coding 的产物。** 代码、文档、重构与整合大量由 AI 生成 —— 用的是 **DeepSeek V4.1 Flash**（DeepSeek 官方 API，模型 id `deepseek-flash`），人类作者负责提需求、做决定与验收。AI 输出**可能包含错误、过时或不安全的内容**，一切以仓库里的代码和你在本机的实测结果为准；构建、提交、再分发之前请自行审查与测试。完整声明见 [`NOTICE`](NOTICE) 第 1 节。

## 下载安装

- **Android**：到 [Releases](https://github.com/RainSapce/DPRecorder-android/releases) 下载最新的 `DPRecorder-vX.Y.Z-android-dual-abi.apk`（arm64-v8a + armeabi-v7a 双 ABI，debug 签名，侧载测试用）。
- **桌面端**：见下方「桌面端」或上游 [DaogeMM/DPRecorder](https://github.com/DaogeMM/DPRecorder)。

## 目录

| 路径 | 作用 |
| --- | --- |
| `DPS/` | 引擎（Rust）6 个 crate：`dps` 核心库、`dps-android`（Android 宿主 + JNI，编出 `libdps_engine.so`）、`dps-ui`、`dps-main`、`prpr-avc`、`prpr-pbc` |
| `DPR/` | 桌面端（Tauri 2）：`DPR/src/` 为 Vue 3 + Vuetify 界面（`Render` / `Editor`），`DPR/src-tauri/` 为 Rust 后端 |
| `android/` | Android 工程：Gradle + Kotlin / Jetpack Compose 界面（对应桌面 `Render` / `Editor`） |
| `assets/` | 运行资源真源；Android 构建时由 Gradle 任务 `syncEngineAssets` 平铺进 APK |
| `docs/` | [`docs/rpen-rendering.md`](docs/rpen-rendering.md)（RPEN 噪域与渲染改动）、[`docs/AGENT.md`](docs/AGENT.md)（贡献者指南） |
| `NOTICE`、`LICENSES/` | 代码谱系、第三方出处、许可与致谢 |

## 从源码构建

### Android

需要 JDK 21、Android SDK（`platforms;android-36`、build-tools 36.x）、NDK r29、`cargo-ndk`，以及 Rust 目标 `aarch64-linux-android` / `armv7-linux-androideabi`。

- **CI（推荐）**：推送到 `main` 自动触发 `.github/workflows/android.yml`，产物在 Actions 的 artifact `DPRecorder-<run_number>-dual-abi`（内含 `app-debug.apk`）；也可手动 `Run workflow`。
- **发布**：推送 `v*` 标签（如 `git push origin v1.4.0`），或手动运行 `release` 工作流并填 tag；`.github/workflows/release.yml` 会构建并发布 `DPRecorder-<tag>-android-dual-abi.apk`。发版前同步根 `Cargo.toml` 的 `[workspace.package] version` 与 `android/app/build.gradle.kts` 的 `versionName` / `versionCode`。
- **本地构建**：

```bash
cargo ndk -t arm64-v8a   -o android/app/src/main/jniLibs build -p dps-android --release
cargo ndk -t armeabi-v7a -o android/app/src/main/jniLibs build -p dps-android --release
# 从同一 NDK sysroot 拷 libc++_shared.so 到两个 ABI 目录（缺了会一打开就闪退）
cd android && ./gradlew assembleDebug   # 产物: app/build/outputs/apk/debug/app-debug.apk
```

首次构建的依赖地址重写、已知限制与排查见 [`android/README.md`](android/README.md)。

### 桌面端

仅 Windows 10/11 x64，需要 Rust（MSVC target）、Microsoft C++ Build Tools、WebView2 Runtime、Node.js 20.19+ / 22.12+、pnpm，以及 `prpr-avc` 的 FFmpeg 静态库。完整步骤（FFmpeg 静态库、wasm 引擎、`cargo tauri build`、命令行参数）见 [`docs/AGENT.md`](docs/AGENT.md#桌面端)。

## 许可与反馈

- 以 [GNU GPL-3.0](LICENSE) 发布；逐项出处、版权与致谢见 [`NOTICE`](NOTICE)，第三方许可证见 [`LICENSES/`](LICENSES/)。
- **非官方**：与 Pigeon Games（Phigros）、TeamFlos（Phira）均无任何隶属、授权或赞助关系；相关游戏名与商标归各自权利人。请勿用它伪造游玩成绩或官方内容。
- 本仓库（维护者 **RainSpace** / [@RainSapce](https://github.com/RainSapce)）的问题与建议请在本仓库开 [Issue](https://github.com/RainSapce/DPRecorder-android/issues)；桌面端上游问题请找 [DaogeMM/DPRecorder](https://github.com/DaogeMM/DPRecorder)。

界面与配置项仍在变动，细节一律以代码与实测为准。
