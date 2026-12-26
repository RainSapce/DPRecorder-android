//! DPS 引擎的 Android 宿主主循环。
//!
//! 这一层的职责只有四件：
//!   1. 初始化资源根与字体；
//!   2. 按 Kotlin 侧投递的命令装载 / 重载谱面；
//!   3. 每帧 `update` + `render`，并把运行状态回报给 Kotlin；
//!   4. 把引擎的场景栈交给 DPS 自己的 `LoadingScene` / `GameScene` / `EndingScene`。
//!
//! 加载页与结算页**直接用上游 `dps/src/scene/` 里的那几个场景**，一帧都不重画：
//! 栈底放一个空的 `HostRoot`（对应桌面端的选歌页），上面依次压
//! `LoadingScene` →（`Replace`）`GameScene` →（`Overlay`）`EndingScene`，
//! 所以「加载页出场 / 甩出」「结算页的分段入场」「重试弹回谱面」「继续回到栈底」
//! 全是引擎自己的节奏。
//!
//! 只有**离线导出**走另一条路（`Cmd::Load { native_ui: false }`）：那时不需要任何界面，
//! 直接把 `GameScene` 包进 `EngineScene` 单层栈，逐帧渲进离屏 FBO。
//!
//! 结构上照着 `dps/src/bin/wasm_player.rs` 来：不经过 `dps-ui` 的场景栈，
//! 区别在于输入来自 JNI 命令队列而不是浏览器 JS，时间源用真实时钟而不是页面虚拟时钟。

use anyhow::{Context, Result};
use dps::{
    config::Config,
    ext::BLACK_TEXTURE,
    fs::{fs_from_file, load_info},
    scene::{BasicPlayer, GameMode, GameScene, LoadingScene, Main, NextScene, Scene},
    time::TimeManager,
    ui::{FontArc, TextPainter, Ui},
};
use macroquad::prelude::*;
use std::{
    any::Any,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Mutex, OnceLock,
    },
};

// ─────────────────────────── 与 Kotlin 的契约 ───────────────────────────

/// 引擎回报给宿主的回调。`lib.rs` 在启动时把它接到 JNI 上。
pub type Reporter = fn(&str);

static REPORTER: Mutex<Option<Reporter>> = Mutex::new(None);

pub fn set_reporter(f: Reporter) {
    *REPORTER.lock().unwrap() = Some(f);
}

fn report(json: String) {
    if let Some(f) = *REPORTER.lock().unwrap() {
        f(&json);
    }
}

/// Kotlin 侧投递的指令。
pub enum Cmd {
    /// 装载一份谱面。`path` 是谱面目录或 zip 的绝对路径。
    Load {
        path: String,
        mode: i32,
        config: Option<Config>,
        /// 练习区间（秒），`None` 表示按谱面自带的试听区间。
        range: Option<(f64, Option<f64>)>,
        /// `true` = 交互游玩：走原版 `LoadingScene` → `GameScene` → `EndingScene`；
        /// `false` = 离线导出：只要 `GameScene`，由宿主逐帧渲。
        native_ui: bool,
    },
    /// 卸载当前谱面，回到「空场景」。
    Unload,
    Seek(f64),
    Pause,
    Resume,
    /// 宿主的静默冻结（加载页退场期间）：不弹暂停界面，只停时间轴与音乐。
    Hold(bool),
    /// 从头再来（不清分数以外的引擎状态，等价于 `enter`）。
    Restart,
    SetVolume(f32, f32),
    /// 开始离线视频导出。需要已加载谱面；`audio_path` 为 null 表示不混音。
    Export {
        width: u32,
        height: u32,
        fps: f64,
        /// 谱面总时长（秒），用来算 `total_frames`。
        duration: f64,
        /// 打击音轨的落地路径（wav）。`None` = 只出画面，不做按键音。
        sfx_wav: Option<String>,
    },
    /// 中止正在进行的导出。
    CancelExport,
    Exit,
}

static QUEUE: Mutex<Vec<Cmd>> = Mutex::new(Vec::new());

/// 从任意线程投递指令（JNI 线程 → 渲染线程）。
pub fn post(cmd: Cmd) {
    QUEUE.lock().unwrap().push(cmd);
}

fn take_commands() -> Vec<Cmd> {
    std::mem::take(&mut *QUEUE.lock().unwrap())
}

/// 上一帧的谱面时间，供 `Cmd::Seek` 之类的相对操作参考。
static LAST_TIME: OnceLock<AtomicU64> = OnceLock::new();
/// 引擎是否正在跑一份谱面。
static RUNNING: AtomicBool = AtomicBool::new(false);

pub fn current_time() -> f64 {
    f64::from_bits(LAST_TIME.get_or_init(|| AtomicU64::new(0f64.to_bits())).load(Ordering::Relaxed))
}

pub fn is_running() -> bool {
    RUNNING.load(Ordering::Relaxed)
}

fn set_time(t: f64) {
    LAST_TIME.get_or_init(|| AtomicU64::new(0)).store(t.to_bits(), Ordering::Relaxed);
}

// ─────────────────────────── 场景壳 ───────────────────────────

/// 场景栈的栈底，对应桌面端的选歌页。
///
/// 自己什么都不画（纯黑），作用只有一个：当 `GameScene` / `EndingScene` 把自己弹光
/// 之后回落到它，就代表「这一局结束、该回选歌页了」。`enter` 因此会：
///   * 第一次（`Main::new` 初始化）什么都不做；
///   * 之后再被 `enter`（结算页点「继续」的 `PopN(2)`，或暂停界面点「返回」的 `Pop`）
///     报一次 `exited` 给宿主。
struct HostRoot {
    entered: bool,
}

impl Scene for HostRoot {
    fn enter(&mut self, _tm: &mut TimeManager, _target: Option<RenderTarget>) -> Result<()> {
        if self.entered {
            RUNNING.store(false, Ordering::Relaxed);
            set_time(0.);
            report(r#"{"type":"exited"}"#.to_owned());
        }
        self.entered = true;
        Ok(())
    }

    fn update(&mut self, _tm: &mut TimeManager) -> Result<()> {
        Ok(())
    }

    fn render(&mut self, _tm: &mut TimeManager, _ui: &mut Ui) -> Result<()> {
        clear_background(BLACK);
        Ok(())
    }
}

/// 包在 `GameScene` 外面的一层，**只给离线导出用**。
///
/// 导出时不需要任何界面：把 `GameScene` 单独放进栈里，逐帧渲进离屏 FBO。
/// 交互游玩走的是原版场景栈（见 [`load_native`]），不经过这里。
struct EngineScene {
    inner: GameScene,
    /// 已经报过一次结算，避免每帧重复上报。
    finished: bool,
    /// 已经报过「退出」，避免每帧重复上报。
    exited: bool,
}

impl EngineScene {
    /// 结算数据。`judge` 上的 `score` / `combo` / `counts` / `accuracy` 都是公开方法。
    fn result_json(&self) -> String {
        let j = &self.inner.judge;
        let counts = j.counts();
        format!(
            r#"{{"score":{},"combo":{},"maxCombo":{},"perfect":{},"good":{},"bad":{},"miss":{},"accuracy":{},"notes":{}}}"#,
            j.score() as i64,
            j.combo(),
            j.combo(),
            counts[0],
            counts[1],
            counts[2],
            counts[3],
            j.accuracy(),
            j.num_of_notes(),
        )
    }
}

/// 在场景栈里找 `GameScene`（交互游玩时它上面可能还压着结算页）。
fn game_in(scenes: &mut [Box<dyn Scene>]) -> Option<&mut GameScene> {
    scenes.iter_mut().rev().find_map(|s| s.as_any_mut()?.downcast_mut::<GameScene>())
}

fn state_json(game: &GameScene) -> String {
    let j = &game.judge;
    let counts = j.counts();
    format!(
        r#"{{"combo":{},"score":{},"accuracy":{},"perfect":{},"good":{},"bad":{},"miss":{},"finished":false}}"#,
        j.combo(),
        j.score() as i64,
        j.accuracy(),
        counts[0],
        counts[1],
        counts[2],
        counts[3],
    )
}

impl Scene for EngineScene {
    fn enter(&mut self, tm: &mut TimeManager, target: Option<RenderTarget>) -> Result<()> {
        self.finished = false;
        self.exited = false;
        self.inner.enter(tm, target)
    }

    fn pause(&mut self, tm: &mut TimeManager) -> Result<()> {
        self.inner.pause(tm)
    }

    fn resume(&mut self, tm: &mut TimeManager) -> Result<()> {
        self.inner.resume(tm)
    }

    fn foucus_pause(&mut self, tm: &mut TimeManager) -> Result<()> {
        self.inner.foucus_pause(tm)
    }

    fn foucus_resume(&mut self, tm: &mut TimeManager) -> Result<()> {
        self.inner.foucus_resume(tm)
    }

    fn touch(&mut self, tm: &mut TimeManager, touch: &Touch) -> Result<bool> {
        self.inner.touch(tm, touch)
    }

    fn update(&mut self, tm: &mut TimeManager) -> Result<()> {
        self.inner.update(tm)
    }

    fn render(&mut self, tm: &mut TimeManager, ui: &mut Ui) -> Result<()> {
        self.inner.render(tm, ui)
    }

    /// 借出里面的 `GameScene`：宿主的 `Cmd::Export` / `SetVolume` / `Hold` 都是按
    /// `GameScene` 找场景的，导出栈里只有这一层包壳，所以直接透传进去。
    fn as_any_mut(&mut self) -> Option<&mut dyn Any> {
        Some(&mut self.inner)
    }

    fn next_scene(&mut self, tm: &mut TimeManager) -> NextScene {
        match self.inner.next_scene(tm) {
            // 离线导出不画结算页：吞掉 Overlay。
            NextScene::Overlay(_) => {
                if !self.finished {
                    self.finished = true;
                    report(format!(r#"{{"type":"finished","result":{}}}"#, self.result_json()));
                }
                NextScene::None
            }
            // 暂停界面里的「返回」会让 `GameScene` 要求弹出自己（`should_exit`）。
            // 导出栈里只有这一层，`Main` 会把这次 Pop 当成「弹不出去 → 重新 enter」，
            // 也就是悄悄重开一局。所以这里拦下来，改成通知宿主。
            NextScene::Pop | NextScene::PopN(_) | NextScene::Exit => {
                if !self.exited {
                    self.exited = true;
                    report(r#"{"type":"exited"}"#.to_owned());
                }
                NextScene::None
            }
            other => other,
        }
    }
}

// ─────────────────────────── 装载 ───────────────────────────

fn mode_of(code: i32) -> GameMode {
    match code {
        1 => GameMode::TweakOffset,
        2 => GameMode::Exercise,
        3 => GameMode::NoRetry,
        4 => GameMode::View,
        _ => GameMode::Normal,
    }
}

/// 装载入口：交互游玩走原版场景栈，离线导出只建 `GameScene`。
async fn load(
    main: &mut Option<Main>,
    path: String,
    mode: i32,
    config: Option<Config>,
    range: Option<(f64, Option<f64>)>,
    native_ui: bool,
) -> Result<()> {
    if native_ui {
        load_native(main, path, mode, config, range).await
    } else {
        load_offline(main, path, mode, config, range).await
    }
}

/// 交互游玩：**完全照搬原版** —— 建一个 `LoadingScene` 压进场景栈，剩下的全交给引擎。
///
/// `LoadingScene` 自己会在 `update` 里把 `GameScene` 建好（曲绘解码、音频准备那些
/// 都发生在加载页显示期间），然后 `NextScene::Replace` 顶掉自己；谱面放完后
/// `GameScene` 再 `Overlay` 出 `EndingScene`。这三张界面都是 `dps` 里的原始代码，
/// 宿主这里一帧都不参与绘制。
async fn load_native(
    main: &mut Option<Main>,
    path: String,
    mode: i32,
    config: Option<Config>,
    range: Option<(f64, Option<f64>)>,
) -> Result<()> {
    let t0 = std::time::Instant::now();
    let stage = |what: &str| crate::log_error(&format!("load [{:>6.2}s] {what}", t0.elapsed().as_secs_f64()));
    stage(&format!("start: {path}"));
    report(r#"{"type":"loading"}"#.to_owned());

    let mut fs = fs_from_file(std::path::Path::new(&path)).with_context(|| format!("打开谱面失败: {path}"))?;
    stage("fs opened");
    let mut info = load_info(fs.as_mut()).await.context("读取谱面信息失败")?;
    stage(&format!("info ok: music={} illustration={}", info.music, info.illustration));
    report(format!(
        r#"{{"type":"loaded","name":{},"charter":{},"difficulty":{},"level":{}}}"#,
        json_str(&info.name),
        json_str(&info.charter),
        json_str(&info.difficulty),
        json_str(&info.level),
    ));

    let mut config = config.unwrap_or_default();
    config.init();
    // 照桌面端 DPR 的 render.rs：背景暗淡是渲染参数里的全局设置，覆盖谱面 info 的同名值。
    info.background_dim = config.background_dim;
    if let Some((start, end)) = range {
        config.play_start_time = start.max(0.0);
        config.play_end_time = end;
    }

    // 安卓端不显示 Tip 与简介：加载页左下角随机 Tip 会盖住画面，info.intro 在移动端也无处安放。
    // 置为 Some("") 可同时阻止 loading.rs 去读 tips.txt，空的文本不会画出来。
    info.tip = Some(String::new());
    info.intro.clear();

    // `BasicPlayer` 会一路传进 `GameScene` → `EndingScene`：结算页名字下面的 RKS
    // 取的是 `BasicPlayer.rks`，不是 `Config.player_rks`。之前这里传 `None`，
    // 结算页就把 RKS 画成空串（玩家名也只来自 config，所以看起来只有 RKS 缺了）。
    let player = BasicPlayer { avatar: None, id: 0, rks: Some(config.player_rks) };

    // 加载页本体：曲绘 / 模糊背景 / 难度卡 / 扫光条全在 `loading.rs` 里。
    let loading = LoadingScene::new(None, mode_of(mode), info, &config, fs, Some(player), None, None)
        .await
        .context("创建加载页失败")?;
    stage("LoadingScene ok");

    match main {
        Some(m) => m.set_scene(Box::new(HostRoot { entered: false }))?,
        None => {
            *main = Some(
                Main::new(Box::new(HostRoot { entered: false }), TimeManager::default(), None)
                    .await
                    .context("创建 Main 失败")?,
            )
        }
    }
    if let Some(m) = main {
        m.push_overlay(Box::new(loading))?;
    }
    RUNNING.store(true, Ordering::Relaxed);
    // 加载页已经就位：宿主这时才把 Compose 那层让开（曲绘解码期间选歌页一直挂着，
    // 和原版「选歌页 → 加载页」的切换点一致）。
    report(r#"{"type":"loading_page"}"#.to_owned());
    stage("loading page pushed");
    Ok(())
}

/// 离线导出：不需要界面，`GameScene` 单独一层，逐帧渲进离屏 FBO。
async fn load_offline(
    main: &mut Option<Main>,
    path: String,
    mode: i32,
    config: Option<Config>,
    range: Option<(f64, Option<f64>)>,
) -> Result<()> {
    let t0 = std::time::Instant::now();
    let stage = |what: &str| crate::log_error(&format!("load [{:>6.2}s] {what}", t0.elapsed().as_secs_f64()));
    stage(&format!("start: {path}"));
    report(r#"{"type":"loading"}"#.to_owned());

    let mut fs = fs_from_file(std::path::Path::new(&path)).with_context(|| format!("打开谱面失败: {path}"))?;
    stage("fs opened");
    let mut info = load_info(fs.as_mut()).await.context("读取谱面信息失败")?;
    stage(&format!("info ok: music={} illustration={}", info.music, info.illustration));
    report(format!(
        r#"{{"type":"loaded","name":{},"charter":{},"difficulty":{},"level":{}}}"#,
        json_str(&info.name),
        json_str(&info.charter),
        json_str(&info.difficulty),
        json_str(&info.level),
    ));

    let mut config = config.unwrap_or_default();
    // `autoplay` 这类兼容字段要在这里折成 `Mods` 位（桌面端是 `dps-ui` 的
    // `GamesData::init` 干的）。少了这一步，`autoplay: true` 只是个没人读的字段。
    config.init();
    // 照桌面端 DPR 的 render.rs：「背景暗淡」是渲染参数里的全局设置，覆盖谱面 info 里的
    // 同名值。之前这里写死 info.background_dim=0 且 render_bg_dim=false，成片背景完全不压暗，
    // 看着比原版亮一大截。现在按用户配置（默认 0.1）走，与原版一致。
    info.background_dim = config.background_dim;
    if let Some((start, end)) = range {
        config.play_start_time = start.max(0.0);
        config.play_end_time = end;
    }

    // 曲绘与模糊背景：和 `LoadingScene` 里那条一样的取法，失败就退回纯黑。
    let mut bg_fs = fs.clone_box();
    stage("loading illustration…");
    let (illustration, background) = match LoadingScene::load_background(&mut bg_fs, &config, &info.illustration).await {
        Ok((illustration, background)) => (illustration.into(), background.into()),
        Err(err) => {
            report(format!(r#"{{"type":"warning","message":{}}}"#, json_str(&format!("曲绘不可用: {err}"))));
            (BLACK_TEXTURE.clone(), BLACK_TEXTURE.clone())
        }
    };

    let game = GameScene::new(None, mode_of(mode), info, config, fs, None, background, illustration, None, None)
        .await
        .context("创建 GameScene 失败")?;
    stage("GameScene ok");

    // 谱面时长（音乐长度，秒）：导出功能靠它算总帧数。
    let track_length = game.res.track_length;
    // 谱面偏移：导出时视频第 0 秒对应音乐文件的第 `offset` 秒，宿主要拿它裁音乐轨。
    let offset = game.export_offset();
    let boxed: Box<dyn Scene> = Box::new(EngineScene { inner: game, finished: false, exited: false });
    match main {
        Some(m) => m.set_scene(boxed)?,
        None => {
            *main = Some(Main::new(boxed, TimeManager::default(), None).await.context("创建 Main 失败")?);
        }
    }
    RUNNING.store(true, Ordering::Relaxed);
    report(format!(r#"{{"type":"started","duration":{track_length},"offset":{offset}}}"#));
    stage("started");
    Ok(())
}

/// 最小 JSON 字符串转义：谱面名里常见引号与反斜杠，直接拼会把 JSON 弄坏。
fn json_str(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

// ─────────────────────────── 主循环 ───────────────────────────

pub async fn run() -> Result<()> {
    // 这一行出现 = 渲染线程已经拿到 Surface（miniquad 会一直等到 SurfaceChanged 才创建
    // EGL 上下文，然后才跑这个协程）。排查「黑屏但进程活着」时先看它有没有打出来。
    crate::log_error("engine.run entered: surface ready");

    // 引擎里所有「读文件」的异步接口（`ExternalFileSystem::load_file`）都走
    // `tokio::task::spawn_blocking`，它要求当前线程处在 tokio 运行时上下文里，
    // 否则直接 panic（`there is no reactor running`）—— 而这个 panic 会顺着
    // miniquad 的协程一路掀掉渲染线程，界面就永远停在「正在加载谱面…」。
    // 桌面宿主 `dps-ui` 是靠 `Runtime::enter()` 满足的，这里照做。
    //
    // 必须是 multi_thread：`current_thread` 的调度器只在 `block_on` 期间才被驱动，
    // 而我们的 future 是 miniquad 的 executor 在轮询。
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .context("创建 tokio 运行时失败")?;
    let _guard = rt.enter();

    dps::core::init_assets();

    // 字体与桌面端同一份（`assets/font.ttf`），走 miniquad 的 AAssetManager 读 APK 内资源。
    let font = FontArc::try_from_vec(load_file("font.ttf").await.context("加载 font.ttf 失败")?)
        .context("解析 font.ttf 失败")?;
    let mut painter = TextPainter::new(font);
    crate::log_error("engine.run: font loaded");

    let mut main: Option<Main> = None;
    let mut last_report = 0f64;

    // 帧率统计：每 2 秒把「实际帧数 / 平均帧时 / 最差帧时」写进 logcat。
    // 噪域那类全屏特效的掉帧只能这样量化 —— Compose 的 gfxinfo 统计的是界面线程，
    // 谱面是引擎在 SurfaceView 上画的，两套完全独立。
    let mut fps_window_start = std::time::Instant::now();
    let mut fps_last_frame = fps_window_start;
    let mut fps_frames = 0u32;
    let mut fps_worst = 0f32;

    // 离线视频导出状态：`Some(...)` 表示正在逐帧渲染。
    let mut export: Option<crate::export::ExportState> = None;
    /// 导出时 `tm.now()` 与 `res.time` 的差（谱面偏移）。导出逐帧拨时钟时加它，
    /// 第 0 帧才正好是谱面第 0 秒。
    let mut export_offset = 0f64;

    loop {
        // 每帧的间隔与最差帧（判定掉帧就看 worst）。
        let now_frame = std::time::Instant::now();
        let frame_dt = now_frame.duration_since(fps_last_frame).as_secs_f32();
        fps_last_frame = now_frame;
        fps_frames += 1;
        fps_worst = fps_worst.max(frame_dt);
        for cmd in take_commands() {
            match cmd {
                Cmd::Load { path, mode, config, range, native_ui } => {
                    // 导出期间拒绝装载交互谱面：导出与游玩共用同一个 Main / GL 上下文，
                    // 此时 load_native 会 `set_scene` 把正在导出的 GameScene 顶掉，
                    // 曲绘解码 + 音频准备又和批量渲染抢 CPU/内存 —— 实测能把 launcher3 卡爆。
                    // 离线导出自己的 load（native_ui=false）也只在 export==None 时发生，
                    // 所以这里统一挡住「导出中再来一份谱面」。
                    if export.is_some() {
                        crate::log_error("load rejected: export in progress");
                        report(r#"{"type":"error","message":"正在渲染，请等渲染完成后再打开谱面"}"#.to_owned());
                        continue;
                    }
                    if let Err(err) = load(&mut main, path, mode, config, range, native_ui).await {
                        crate::log_error(&format!("load FAILED: {err:?}"));
                        report(format!(r#"{{"type":"error","message":{}}}"#, json_str(&format!("{err:?}"))));
                    }
                }
                Cmd::Unload => {
                    main = None;
                    RUNNING.store(false, Ordering::Relaxed);
                    set_time(0.);
                }
                Cmd::Seek(t) => {
                    if let Some(m) = &mut main {
                        m.seek_time(t);
                        set_time(t);
                    }
                }
                Cmd::Pause => {
                    if let Some(m) = &mut main {
                        let (scenes, tm) = m.scenes_and_time();
                        if let Some(top) = scenes.last_mut() {
                            top.pause(tm)?;
                        }
                    }
                }
                Cmd::Resume => {
                    if let Some(m) = &mut main {
                        let (scenes, tm) = m.scenes_and_time();
                        if let Some(top) = scenes.last_mut() {
                            top.resume(tm)?;
                        }
                    }
                }
                Cmd::Hold(hold) => {
                    // 栈里可能压着结算页，从顶往下找 `GameScene`。
                    if let Some(m) = &mut main {
                        let (scenes, tm) = m.scenes_and_time();
                        if let Some(game) = game_in(scenes) {
                            game.set_ui_hold(hold, tm)?;
                        }
                    }
                }
                Cmd::Restart => {
                    // 原版结算页的「重试」走 `NextScene::Pop`（`Main` 负责重新 `enter`），
                    // 这里只保留给宿主显式调用的等价路径。
                    if let Some(m) = &mut main {
                        m.seek_time(0.);
                        let (scenes, tm) = m.scenes_and_time();
                        if let Some(game) = game_in(scenes) {
                            game.enter(tm, None)?;
                        }
                    }
                }
                Cmd::SetVolume(music, sfx) => {
                    if let Some(m) = &mut main {
                        let (scenes, _) = m.scenes_and_time();
                        if let Some(game) = game_in(scenes) {
                            game.set_volume(music, sfx);
                        }
                    }
                }
                Cmd::Export { width, height, fps, duration, sfx_wav } => {
                    if let Some(m) = &mut main {
                        // 导出前把配置调好：autoplay、关交互、隐藏暂停（后者由 recording 标记管）。
                        {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                let cfg = &mut game.res.config;
                                cfg.mods.insert(dps::config::Mods::AUTOPLAY);
                                cfg.interactive = false;
                                cfg.render_ui_pause = false;
                            }
                        }
                        // 把场景拉到「正好在播」并把时钟对齐到谱面 0 秒：不做这一步，成片
                        // 开头会多一段静止的入场画面（1.2s + 谱面 offset），结尾还会撞进收场淡出。
                        // 顺手清掉 `disable_hit_fx`，否则打击特效与按键音在成片里全没有。
                        let offset = {
                            let (scenes, tm) = m.scenes_and_time();
                            match game_in(scenes) {
                                Some(game) => {
                                    let offset = game.export_offset();
                                    game.prepare_export(tm, offset);
                                    export_offset = offset;
                                    offset
                                }
                                None => 0.,
                            }
                        };
                        crate::log_error(&format!("export offset: {offset:.3}s"));
                        // 成片只覆盖谱面自己的播放窗口：`prepare_export` 已把第 0 帧对齐到谱面
                        // 0 秒，这里再把时长顶死在 `track_length` 上。宿主传进来的时长万一比它长
                        // （历史版本的算法 / 桌面端 `chart_length + ending_length` 那套），多出来
                        // 的几秒正好落在 `State::Ending` 的收场淡出与结算页上 —— 也就是用户看到的
                        // 「成片结尾多一段 ending」。
                        let mut duration = duration;
                        {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                let track_length = game.res.track_length;
                                if duration > track_length + 1e-3 {
                                    crate::log_error(&format!(
                                        "export duration clamped: {duration:.3}s -> {track_length:.3}s"
                                    ));
                                    duration = track_length;
                                }
                            }
                        }
                        // 打击音轨：按谱面音头离线合成。导出是静音渲染（`set_audio_silent`），
                        // 引擎自己不会出声，所以这条轨只能事后由 ffmpeg 混进成片。
                        if let Some(path) = &sfx_wav {
                            let t0 = std::time::Instant::now();
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                let samples = game.render_hitsound_track(duration, 48_000);
                                match crate::export::write_pcm16_wav(path, &samples, 48_000) {
                                    Ok(()) => crate::log_error(&format!(
                                        "sfx track: {} frames, {:.2}s to build -> {path}",
                                        samples.len() / 2,
                                        t0.elapsed().as_secs_f64()
                                    )),
                                    Err(err) => crate::log_error(&format!("sfx track write FAILED: {err}")),
                                }
                            }
                        }
                        dps::ext::set_recording(true);
                        dps::ext::set_audio_silent(true);
                        // 静音标记只是让 `set_volume` 算出 amplifier=0，还得推一次才生效。
                        {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                let v = game.res.config.volume_music;
                                game.set_volume(v, game.res.config.volume_sfx);
                            }
                        }
                        let total_frames = ((duration.max(0.1)) * fps).ceil() as u32;
                        // 导出期间粒子的固定帧步长（1/fps）：`GameScene::render` 的打击特效
                        // 按它逐帧老化，保证成片里每一帧的粒子推进量都与视频帧率严格一致
                        // （不依赖 `res.time` 差分，避免个别帧跳变让特效显得掉帧）。
                        {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                game.res.export_frame_dt = 1.0 / fps.max(1.0) as f32;
                            }
                        }
                        m.seek_time(0.);
                        crate::log_error(&format!(
                            "export start: {width}x{height} @{fps:.0}fps, {total_frames} frames"
                        ));
                        export = Some(crate::export::ExportState::new(width, height, fps, total_frames));
                    } else {
                        crate::export::export_done_to_java("no chart loaded");
                    }
                }
                Cmd::CancelExport => {
                    if let Some(mut ex) = export.take() {
                        ex.finish();
                        if let Some(m) = &mut main {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                game.res.export_frame_dt = 0.;
                                game.res.export_target = None;
                            }
                        }
                        dps::ext::set_recording(false);
                        dps::ext::set_audio_silent(false);
                        crate::export::export_done_to_java("cancelled");
                    }
                }
                Cmd::Exit => {
                    return Ok(());
                }
            }
        }

        match &mut main {
            Some(m) => {
                // ── 导出模式：一次主循环批量渲多帧 ──
                //
                // miniquad 的 Android 后端由 Choreographer 驱动，每次 `next_frame().await`
                // 至少等一次 vsync（60Hz）。旧实现一次循环只渲一帧，于是导出永远上不了
                // 60fps，再加上读回/转换/编码的开销就掉到 ~30fps —— 25197 帧要 14 分钟。
                // 这里一次事件循环连续渲 BATCH 帧，中间不等 vsync，让瓶颈落到 GPU
                // 读回与 MediaCodec 本身；JNI 转换线程有界通道会自然形成背压，不会跑飞。
                // 一批渲染的时间预算：每批结束都要 `next_frame().await` 等一个 vsync
                // （60Hz 下 16.6ms），这段时间是完全不出帧的。原来写死 16 帧 —— 一帧
                // 越便宜，vsync 的占比就越高（16 帧只花 100ms 时白等 15%）。
                // 改成「跑满 40ms 或 96 帧就交还一次事件循环」：vsync 占比固定在一成
                // 以内，取消 / 退出也仍然能在 40ms 内被看见。
                const EXPORT_BATCH_MAX: u32 = 96;
                const EXPORT_BATCH_MS: f64 = 40.;
                let mut export_error: Option<String> = None;
                let mut export_finished = false;
                if let Some(ex) = &mut export {
                    let batch_start = std::time::Instant::now();
                    for batch_i in 0..EXPORT_BATCH_MAX {
                        if batch_i > 0
                            && batch_start.elapsed().as_secs_f64() * 1000. >= EXPORT_BATCH_MS
                        {
                            break;
                        }
                        // 取消 / 退出要能在一批之内被看见（不拿走命令，留给下一轮统一处理）。
                        if QUEUE.lock().unwrap().iter().any(|c| matches!(c, Cmd::CancelExport | Cmd::Exit)) {
                            break;
                        }
                        // 切到后台时窗口 surface 会被销毁，miniquad 随即把 EGL 上下文摘掉，
                        // 之后所有 GL 命令都无效。这里补一个 pbuffer 把上下文续上，
                        // 否则用户一按 HOME 导出就停住了（前台服务保得住进程，保不住 surface）。
                        crate::egl_pb::maintain();
                        let t = ex.frame_time();
                        // `res.time = tm.now() - offset`：拨到 `t + offset` 才能让画面正好
                        // 停在第 t 秒的谱面上（不加就是「整条谱面被顶后一个 offset」）。
                        // 照桌面端 DPR 的 `TimeManager::manual`：把帧时间直接注入时钟，
                        // 不用 `seek_to`（那会按墙钟重设 start_time，批量渲染时墙钟几乎不动，
                        // 帧内 now() 漂移 → 判定时刻抖动 → HOLD 长条被判 miss、打击特效消失）。
                        {
                            let (_, tm) = m.scenes_and_time();
                            tm.fixed_time = Some(t + export_offset);
                        }
                        let res = (|| -> Result<()> {
                            m.update()?;
                            // 设导出目标：`chart_onto()` 会优先返回它，画面渲到离屏 FBO。
                            {
                                let (scenes, _) = m.scenes_and_time();
                                if let Some(game) = game_in(scenes) {
                                    game.res.export_target = Some(ex.target);
                                    // 诊断：打击特效异常时先看这行 —— 导出目标 / chart_target 尺寸、
                                    // 特效与采样开关、粒子池上限、粒子固定帧步长。
                                    if ex.frame == 0 {
                                        let ct = game.res.chart_target.as_ref().map(|c| c.dim());
                                        crate::log_error(&format!(
                                            "export diag: frame0 target={}x{} chart_target={:?} no_effect={} sample={} particle={} max_particles={} frame_dt={:.5}",
                                            ex.width,
                                            ex.height,
                                            ct,
                                            game.res.no_effect,
                                            game.res.config.sample_count,
                                            game.res.config.particle,
                                            game.res.config.max_particles,
                                            game.res.export_frame_dt,
                                        ));
                                    }
                                }
                            }
                            m.render(&mut painter)?;
                            // 渲完清掉，避免影响正常播放。
                            {
                                let (scenes, _) = m.scenes_and_time();
                                if let Some(game) = game_in(scenes) {
                                    game.res.export_target = None;
                                }
                            }
                            Ok(())
                        })();
                        if let Err(err) = res {
                            crate::log_error(&format!("export frame FAILED: {err:?}"));
                            export_error = Some(format!("render error: {err:?}"));
                            break;
                        }
                        let more = ex.capture_frame();
                        // 每 60 帧报一次进度（一批最多 96 帧，所以有时一批报两次）。
                        // 这条要走 JNI + JSON 到界面，别太频繁。
                        if ex.frame % 60 == 0 || ex.frame + 1 == ex.total_frames {
                            report(format!(
                                r#"{{"type":"export_progress","frame":{},"total":{}}}"#,
                                ex.frame, ex.total_frames
                            ));
                        }
                        set_time(t);
                        if !more {
                            export_finished = true;
                            break;
                        }
                    }
                }
                if export_error.is_some() || export_finished {
                    if export_finished {
                        crate::log_error("export done");
                        if let Some(ex) = &mut export {
                            ex.finish();
                        }
                    }
                    export = None;
                    export_offset = 0.;
                    // 清掉导出用的固定时钟，恢复墙钟（否则之后游玩时间永远停在导出末帧）。
                    if let Some(m) = &mut main {
                        {
                            let (_, tm) = m.scenes_and_time();
                            tm.fixed_time = None;
                            tm.reset();
                        }
                        // 导出用的帧步长与离屏目标一并清掉，别影响之后的预览 / 游玩。
                        let (scenes, _) = m.scenes_and_time();
                        if let Some(game) = game_in(scenes) {
                            game.res.export_frame_dt = 0.;
                            game.res.export_target = None;
                        }
                    }
                    dps::ext::set_recording(false);
                    dps::ext::set_audio_silent(false);
                    let reason = export_error.unwrap_or_default();
                    crate::export::export_done_to_java(&reason);
                } else {
                    // ── 正常实时播放 ──
                    let res = (|| -> Result<()> {
                        m.update()?;
                        m.render(&mut painter)?;
                        Ok(())
                    })();
                    if let Err(err) = res {
                        // 单帧出错不该把渲染线程带走：报给宿主，然后卸载谱面回到空场景。
                        crate::log_error(&format!("frame FAILED: {err:?}"));
                        report(format!(r#"{{"type":"error","message":{}}}"#, json_str(&format!("{err:?}"))));
                        main = None;
                        RUNNING.store(false, Ordering::Relaxed);
                    } else {
                        let now = m.time();
                        set_time(now);
                        // 状态每秒回传 10 次就够宿主用了，太频繁反而抢 JNI。
                        // 加载页 / 结算页期间栈里可能还没有 `GameScene`（或它被结算页盖住），
                        // 这时不回报 —— 界面本来就不归 Compose 画。
                        if now - last_report > 0.1 || now < last_report {
                            last_report = now;
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(game) = game_in(scenes) {
                                let payload = state_json(game);
                                report(format!(r#"{{"type":"state","time":{now},"data":{payload}}}"#));
                            }
                        }
                        if m.should_exit() {
                            main = None;
                            RUNNING.store(false, Ordering::Relaxed);
                        }
                    }
                }
            }
            None => {
                clear_background(BLACK);
            }
        }

        // 完全空闲（没在游玩、没在导出）时把引擎降到 ~60fps：之前 idle 也跟 vsync 跑满
        // 120fps，清屏 + next_frame 每帧都走，持续吃掉一个 CPU 核和 GPU 带宽，和 Compose
        // 界面线程抢资源 —— 表现为设置/渲染页列表滑动卡顿、MIUI 一直报 critical jank。
        // 30fps 虽然更省，但高刷屏上看静止画面会有明显顿挫；60fps 是流畅度与占用的折中。
        // 游玩 / 导出时保持满速（那两种必须跟 vsync），只限空闲帧。
        if main.is_none() && export.is_none() {
            let elapsed = now_frame.elapsed();
            const IDLE_FRAME: std::time::Duration = std::time::Duration::from_millis(16);
            if elapsed < IDLE_FRAME {
                std::thread::sleep(IDLE_FRAME - elapsed);
            }
        }

        // ── 帧率统计（每 2 秒一行 logcat）──
        let tick = std::time::Instant::now();
        let dt = tick.duration_since(fps_window_start).as_secs_f32();
        if dt >= 2.0 {
            let fps = fps_frames as f32 / dt;
            crate::log_error(&format!(
                "fps {fps:.1} | avg {:.1}ms | worst {:.0}ms | {}",
                1000.0 / fps.max(0.001),
                fps_worst * 1000.0,
                if RUNNING.load(Ordering::Relaxed) { "playing" } else { "idle" },
            ));
            fps_window_start = tick;
            fps_frames = 0;
            fps_worst = 0.;
        }

        next_frame().await;
    }
}
