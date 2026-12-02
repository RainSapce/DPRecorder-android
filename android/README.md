# DPRecorder —— Android 移植说明

## 1. 架构：引擎归引擎，界面归界面

桌面版 DPRecorder 分两半，其中只有引擎那一半能上安卓：

| 部分 | 内容 | 处理方式 |
| --- | --- | --- |
| `DPS/`（引擎） | Rust + macroquad：谱面解析、判定、GL 渲染 | **移植**。裁到只剩引擎内核，编成 `libdps_engine.so` |
| `DPS/dps-ui`（引擎自带 UI） | macroquad 画的页面：主页 / 谱面库 / 设置 / 结算 | **丢弃**。界面改由 Kotlin + Compose 重写 |
| `DPR/`（桌面壳） | Tauri 2 + Vue 3，`winapi` / 托盘 / 注册表 / 外部 `ffmpeg.exe` | **不移植**，架构在安卓上不成立 |

于是 Android 版是一个「两段式」应用：

```
┌─────────────────────────────────────────────┐
│  Kotlin + Compose                           │
│  首页 / 选歌 / 设置 / 游玩 HUD / 结算        │
│         ↑ EngineEvents（JSON）               │
│         ↓ NativeEngine（指令队列）            │
├─────────────────────────────────────────────┤
│  Rust：libdps_engine.so                     │
│  dps 内核（解析 + 判定 + GL）                 │
│  dps-android（宿主主循环 + JNI 桥）           │
├─────────────────────────────────────────────┤
│  QuadSurface (SurfaceView) ← GL 画面         │
└─────────────────────────────────────────────┘
```

关键约束：miniquad 的 Android 后端是「普通 Activity + SurfaceView + 独立渲染线程」，
通过 `ANativeWindow_fromSurface` 取窗口（见 `prpr-miniquad/src/native/android.rs`）。
所以 Compose 和引擎画面可以共存 —— `QuadSurface` 常驻最底层，Compose 界面盖在上面。
**不要**把 `QuadSurface` 放进条件渲染里：View 一旦被移除就会收到 `surfaceDestroyed`，渲染线程跟着停。

## 2. 代码位置

```
DPS/dps-android/          新增 crate，编出 libdps_engine.so
  src/lib.rs              JNI：miniquad 那套回调 + 引擎控制面
  src/engine.rs           宿主主循环（照着 dps/src/bin/wasm_player.rs 的路子）
DPS/dps/src/core/audio.rs         新增：symphonia 解音频（替代 libavformat）
DPS/dps/src/core/video.rs         改造：抽出 VideoSource trait
DPS/dps/src/core/video_android.rs 新增：MediaCodec 后端
DPS/dps/src/core.rs               demux_audio / VideoSource 的导出调整
DPS/dps/Cargo.toml                prpr-avc 限定到非 Android
android/app/src/main/java/com/daogemm/dpr/
  MainActivity.kt        Compose 宿主 + 引擎回调
  engine/NativeEngine.kt JNI 声明
  engine/EngineEvents.kt 事件总线（JSON → 数据类）
  engine/VideoDecoder.kt MediaCodec 解码器
  chart/ChartRepository.kt 谱面扫描 / 导入
  settings/GameSettings.kt 设置（转 Config JSON）
  ui/*.kt                Compose 页面
```

## 3. 逐项移植清单

### 3.1 资源路径

这一条最容易踩，之前写错过一次，表现是**点开闪一下就退回桌面**。

`prpr-miniquad` 的 `fs::load_file` 在 Android 上走 `load_file_android`，**原样**把路径交给
`AAssetManager_open`，不做任何前缀拼接 —— `assets_folder`（`set_pc_assets_folder`）只在桌面端
生效。引擎里写的是 `load_file("font.ttf")`，所以 APK 里必须正好是 `assets/font.ttf`：

```
src/main/assets/font.ttf        →  APK: assets/font.ttf        ✅ 对
src/main/assets/assets/font.ttf →  APK: assets/assets/font.ttf ❌ 多套一层，加载失败
```

`syncEngineAssets` 用 `Sync` 把仓库根的 `assets/` **平铺**到 `src/main/assets/`。

还有第二个必要条件：`AAssetManager_open` 用的是 `AASSET_MODE_BUFFER`，**打不开被 deflate
压缩的资源**（直接返回 null）。aapt2 默认只对 png / ogg 不压缩，ttf / toml / frag / yml 全会
被压掉，所以 `app/build.gradle.kts` 里要显式列一条 `noCompress`（见 §4.4）。

`dps/src/core.rs::init_assets` 在 Android 上跳过 `current_exe()` 与 `set_current_dir` ——
安卓的「程序目录」是 `/system/bin`，只读，改工作目录还会把后续相对路径全带歪。

### 3.2 数据目录

安卓没有可写的程序目录。`MainActivity` 在 `activityOnCreate` **之前**调
`setDataPath / setTempDir / setDpi`，Rust 侧把它们记进 `dps::core::appendant::DATA_ROOT`，
`appendant/`、`data/`、`respack/` 全部挂到 `getExternalFilesDir()` 下。

### 3.3 音频：libav* → symphonia

原实现 `prpr_avc::demux_audio` 走 libavformat + libswresample，把任意容器解成 48kHz 立体声。
现在换成 `sasa::AudioClip::decode`（内部就是 symphonia 的 probe + decode）：

- 输出 `Frame(f32, f32)`，正是播放层要的结构；
- codec 覆盖由 feature 并集决定：`dps` 开了 flac/mp3/ogg/vorbis/wav/pcm，`sasa` 开了 mp3/aac；
- **不再统一重采样到 48k**，原采样率交给 sasa，播放时按设备采样率重采样，长曲目能省几百毫秒加载。

### 3.4 视频：libav* → MediaCodec

`core/video.rs` 抽出 `VideoSource` trait，两个实现：

| 平台 | 实现 | 解码器 |
| --- | --- | --- |
| 桌面 | `impl VideoSource for prpr_avc::Video` | libavcodec |
| Android | `core/video_android.rs::AndroidVideo` | `MediaCodec` + `MediaExtractor` |

Kotlin 侧 `VideoDecoder` 用 `codec.getOutputImage()` 读三个平面（不同厂商给的是 planar /
semi-planar / tiled，`Image` 会把 rowStride / pixelStride 规整好），按行拷成紧凑 **I420**，
正好对上引擎原有的 Y/U/V 三纹理与它的 YUV→RGB shader —— **渲染侧一行没改**。

原生线程上 `FindClass` 用的是 bootstrap classloader，找不到应用自己的类，所以
`MainActivity` 启动时调 `NativeEngine.warmUp()` 把 `VideoDecoder::class.java` 交给 native，
存成全局引用。

### 3.5 界面：外围用 Compose，谱面内交给引擎

`dps-ui` 的 13k 行界面代码不再参与构建，换成 Compose 的首页 / 选歌 / 设置 / 结算 / 加载遮罩。
但**谱面里那一套 HUD 不重写**：分数、连击、曲名、难度、进度条、暂停小按钮全部打开
`render_ui_*`，还是引擎自己画 —— 那是原版界面，位置和字号都与判定动画绑在一起，
在 Compose 里复刻只会「差一点」。

`EngineScene` 只做两件事：

- 把引擎自弹的结算页（`NextScene::Overlay`）吞掉，改推 `{"type":"finished",...}` 让 Compose 画结算；
- 把暂停界面里「返回」产生的 `NextScene::Pop` 拦下来改推 `{"type":"exited"}`。
  我们的场景栈只有一层，`Main` 会把 Pop 解释成「弹不出去 → 重新 enter」，
  也就是**悄悄重开一局** —— 不拦就会变成"点了返回却在重打"。

**触摸穿透**：Compose 根 View 只在命中带指针输入的组件时才消费事件。所以游玩页除了
装载遮罩之外**一个组件都不放**，中间与四角全部留给底下的 `QuadSurface` —— 判定、
左上角的暂停按钮都在引擎里命中。给整屏套一个 `clickable` 会让游戏按键全部失效
（暂停按钮用的是"点两下"判定，见 `config.double_click_to_pause`）。

### 3.6 依赖地址

`Cargo.toml` / `Cargo.lock` 里 4 个 git 依赖指向 `github.com/2278535805/*`，该账号已改名
（原地址 404），fork 现在在 `Mivik` 名下且 commit 一致。**不能直接改 URL**：同一个 crate
会同时以两个 git 源存在，编译期报一堆 `expected miniquad::UniformType, found miniquad::UniformType`。
只在 git 传输层做 `url.<新>.insteadOf` 重写（见 §4）。

## 4. 构建

### 4.1 依赖

| 项 | 要求 |
| --- | --- |
| Rust | stable + `rustup target add aarch64-linux-android` |
| cargo-ndk | `cargo install cargo-ndk` |
| JDK | **21**。JDK 27 上 Gradle 8.13 会报一句 `27.0.1.1` 就退出 |
| Android SDK | `platforms;android-36`、`build-tools;36.x` |
| NDK | r29（`ANDROID_NDK_HOME`） |
| Gradle | 8.13（wrapper 已配腾讯云镜像） |

### 4.2 两条命令

```bash
# 1) Rust -> libdps_engine.so（输出到 app/src/main/jniLibs/arm64-v8a/）
cargo ndk -t arm64-v8a -o android/app/src/main/jniLibs build --release -p dps-android

# 2) APK
cd android && ./gradlew assembleRelease
# 产物: android/app/build/outputs/apk/release/app-release.apk
```

平时就用 `--release` / `assembleRelease`。debug 版（`build` / `assembleDebug`）只用来排错：
判定层在 dev profile 下虽然也开到了 `opt-level = 2`（见根 `Cargo.toml`），但整条链路的
边界检查、日志、未内联的迭代都会让噪域那类全屏特效明显掉帧。

`build-native.sh [release|dev]` 把这两步的前半段都包好了（含 `libc++_shared.so` 拷贝与 strip），
Windows 上是 `build-native.ps1`。

首次构建前要给 git 依赖做地址重写（否则 404）：

```bash
git config --global url."https://github.com/Mivik/prpr-macroquad".insteadOf "https://github.com/2278535805/prpr-macroquad"
git config --global url."https://github.com/Mivik/prpr-miniquad".insteadOf "https://github.com/2278535805/prpr-miniquad"
git config --global url."https://github.com/Mivik/sasa".insteadOf "https://github.com/2278535805/sasa"
export CARGO_NET_GIT_FETCH_WITH_CLI=true
```

> `prpr-macroquad` 锁定的 `60ded482` 不在任何分支 tip 上，`git clone` 不会带下来。
> 首次 `cargo fetch` 失败后需要单独 `git fetch origin 60ded482:refs/commit/60ded482`
> 灌进 `~/.cargo/git/db/prpr-macroquad-*`，再重试 —— 见 `build-native.sh` 的 `prepare_git_cache`。

### 4.3 产物大小

| 阶段 | 大小 |
| --- | --- |
| 旧版（`dps-ui` + FFmpeg） | 28MB |
| `libdps_engine.so`（release，引擎 + MediaCodec） | **10.8MB** |
| `libdps_engine.so`（debug） | 13.4MB |
| `libc++_shared.so`（strip 后） | 1.4MB |
| APK（release） | 53.3MB |
| APK（debug，含 Compose 未压缩） | 60.6MB |

### 4.4 两个必须知道的问题

**① `libc++_shared.so` 必须一起打包，否则一打开就闪退。**

`libdps_engine.so` 的 `DT_NEEDED` 里有 `libc++_shared.so`（oboe 等 C++ 依赖是按
`c++_shared` 编的）。APK 里缺它，`System.loadLibrary("dps_engine")` 直接抛
`UnsatisfiedLinkError: library "libc++_shared.so" not found`，表现就是**点开图标立刻退回桌面**，
logcat 里只有一行 `nativeloader ... ok`，很容易误判成 Rust 代码有问题。

```bash
# 用同一个 NDK 里那一份（版本/ABI 才对得上），未剥离 8.9MB，strip 后 1.4MB
cp "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" \
   android/app/src/main/jniLibs/arm64-v8a/
llvm-strip --strip-unneeded android/app/src/main/jniLibs/arm64-v8a/libc++_shared.so
```

`build-native.sh` 已经把这步自动化了，不用手拷。

**② panic 消息默认看不到。**

安卓进程的 stderr 是 `/dev/null`，而 Rust 的 panic 越过 `extern "C"` 边界会直接
`abort`（`panic_cannot_unwind`），tombstone 里只剩一句 `SIGABRT` + 一堆偏移，
不知道到底是哪 panic 了。`NativeEngine.ensureLoaded()` 会在 `loadLibrary` 之后立刻调
`installPanicHook()`，把 panic 消息和 backtrace 打到 logcat：

```bash
adb logcat -s DPS
```

配合未剥离的 so 定位行号：

```bash
llvm-addr2line -f -C -e <cargo target>/aarch64-linux-android/debug/libdps_engine.so 0x<pc>
```

**③ 引擎退出会把 Activity 一起带走。**

miniquad 的 Android 后端在渲染循环结束时会对 Activity 调 `finish()`（`android.rs` 里那句
`b"finish\0"`）。所以「引擎里任何一个 `?` 提前返回」= 用户看到「闪一下就退出」。
`engine::run()` 的第一行和字体加载之后各有一条 `E/DPS` 日志，排查时先看这两条：

```
E/DPS: engine.run entered: surface ready   ← 渲染线程拿到 Surface、EGL 已建立
E/DPS: engine.run: font loaded             ← 资源读取成功，正式进主循环
E/DPS: engine 退出: 加载 font.ttf 失败      ← 就是它把 Activity 关了
```

`tracing` 在安卓上没有任何输出端，所以 `quad_main` 里的错误必须显式写 logcat，否则全静默。

**④ 平板 + `resizeableActivity="false"` 会陷入 Activity 重建循环。**

在 24018RPACC（HyperOS 3 / API 36，屏幕 3048×2032）上，声明成不可调整大小会让 MIUI 把我们
塞进「兼容窗口 / 小窗」通道，`onCreate` 每秒跑一次、`surfaceCreated` 反复触发。去掉那条属性、
并把 `configChanges` 补齐（`fontScale|locale|layoutDirection`）之后恢复成一次。


### 4.5 引擎必须跑在 Tokio 运行时里，否则「一直转圈」

**症状**：点进谱面后永远停在「正在加载谱面…」，进程还活着、界面不崩、CPU 也不忙。

**根因**：引擎读文件走 `ExternalFileSystem::load_file`，里面是
`tokio::task::spawn_blocking(...).await`。渲染线程是 miniquad 的 executor 驱动的，
**没有 Tokio 运行时上下文**，于是 `spawn_blocking` 直接 panic
（`there is no reactor running, must be called from the context of a Tokio 1.x runtime`）。
这个 panic 顺着协程掀掉整个渲染线程，而进程仍然存活 —— 表现就是转圈不停。

桌面上 `dps-ui` 是靠 `Runtime::enter()` 喂上下文，安卓宿主漏了这一步。

**修法**：`engine.rs::run()` 开头建一个 multi-thread 运行时并 `enter()`：

```rust
let rt = tokio::runtime::Builder::new_multi_thread()
    .worker_threads(2).enable_all().build()?;
let _guard = rt.enter();
```

必须是 `multi_thread`：`current_thread` 的调度器只在 `block_on` 期间被驱动，而我们的
future 是 miniquad 在轮询。

**怎么发现的**：给 `dps` 加了一个 `diag` 通道（函数指针，由 `dps-android` 接到 logcat）、
panic 钩子改成打印 payload 里那句人话 + `文件:行:列`，于是 logcat 里直接出现
`RUST PANIC at DPS/dps/src/fs.rs:372: spawn_blocking called from outside of a runtime`。

### 4.6 噪域掉帧：先换 release，再看低分辨率模式

噪域（block area）是**全屏多趟着色器**：半分辨率掩码重算 → 上传两张整屏 RGBA →
`copy_scene` 降采样 → 位移/火花/岩浆几层叠加。2K 以上的平板（本机 3048×2032）在
debug 构建下必然掉帧，这是主要矛盾。

按这个顺序处理：

1. `--release` + `assembleRelease`（体积也小 15%，见 §4.3）；
2. 还掉帧就在设置里打开 **低分辨率模式**（`lowResolutionMode`）—— 渲染视口减半后再放大，
   帧率大约翻倍，代价是画面变软。谱面不卡就别开。

### 4.7 自动演示

设置页的「自动演示」把 `Mods::AUTOPLAY`（=1）写进 `config.mods`（`Mods` 是
`#[serde(transparent)]` 的位掩码，JSON 里就是一个整数）。打开后引擎自己接管全部判定，
用来单独看谱面与特效，尤其是排查噪域/演出类的表现。

## 5. 与上游的差异汇总

| 文件 | 改动 |
| --- | --- |
| `DPS/dps/src/core.rs` | `init_assets` 平台隔离；`demux_audio` 改指向 `audio.rs`；导出 `VideoSource`；新增 `diag` 日志通道 + `diag!` 宏 |
| `DPS/dps/src/core/resource.rs` | 加载链路上打 `diag!` 打点（资源包 / 音频后端 / 音乐解码 / 贴图） |
| `DPS/dps/src/scene/game.rs` | 同上（谱面解析 / 资源 / 音效 / 音乐播放器） |
| `DPS/dps/src/core/audio.rs` | **新增**，symphonia 解音频 |
| `DPS/dps/src/core/video.rs` | 抽出 `VideoSource` trait + 桌面实现 |
| `DPS/dps/src/core/video_android.rs` | **新增**，MediaCodec 后端 |
| `DPS/dps/src/core/appendant.rs` | `DATA_ROOT` + 安卓分支 |
| `DPS/dps/src/log.rs` | 去掉让安卓编不过的 cfg 门控 |
| `DPS/dps/Cargo.toml` | `prpr-avc` 只在非 Android 依赖；补 `ndk-sys` |
| `DPS/dps-android/**` | **新增**，宿主 crate |
| `android/**` | **新增**，Gradle 工程 + Compose 界面 |

## 6. 已知限制

1. **只在 24018RPACC（arm64-v8a / API 36 / HyperOS 3，3048×2032）上验证过**：能启动、
   谱面能装载并进入游玩（`load [1.34s] started`）、Compose 页面正常渲染。
   **音画同步、判定手感、重特效谱面的帧率还没有系统测过**（噪域掉帧按 §4.6 处理）。
2. **只出 arm64-v8a**。x86_64 没有对应的 NDK 目标配置，模拟器跑不了。
3. **视频走 CPU 拷贝**。每帧把 I420 从 Java 堆拷到 native（1080p 约 3MB/帧）。
   背景视频一般 720p 以下够用；要更快得改用 `SurfaceTexture` + `samplerExternalOES`，
   那是另一套渲染管线（引擎现在是三张 Y/U/V 纹理）。
4. **导入只支持 zip**。目录形式的谱面需要 adb 推进
   `Android/data/com.daogemm.dpr/files/charts/`。
5. **没有做谱面成绩持久化**，结算数据只在内存里。
