//! DPS 引擎的 Android 宿主主循环。
//!
//! 这一层的职责只有四件：
//!   1. 初始化资源根与字体；
//!   2. 按 Kotlin 侧投递的命令装载 / 重载谱面；
//!   3. 每帧 `update` + `render`，并把运行状态回报给 Kotlin；
//!   4. 把引擎自己那套「结算页 / 重试页」拦下来 —— 结算界面改由 Compose 画。
//!
//! 结构上刻意照着 `dps/src/bin/wasm_player.rs` 来：那是上游自带的极简宿主，
//! 只挂一个 `GameScene`，不经过 `dps-ui` 的场景栈。区别在于输入来自 JNI 命令队列
//! 而不是浏览器 JS，时间源用真实时钟而不是页面虚拟时钟。

use anyhow::{Context, Result};
use dps::{
    config::Config,
    ext::BLACK_TEXTURE,
    fs::{fs_from_file, load_info},
    scene::{GameMode, GameScene, LoadingScene, Main, NextScene, Scene},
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
    },
    /// 卸载当前谱面，回到「空场景」。
    Unload,
    Seek(f64),
    Pause,
    Resume,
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

/// 包在 `GameScene` 外面的一层，只做一件事：把引擎推上来的结算页挡掉。
///
/// 引擎在谱面放完后会 `NextScene::Overlay(EndingScene)`，那张界面是 macroquad 画的、
/// 按钮也是 macroquad 的命中判定。Android 上结算改由 Compose 负责，所以这里把它吞掉，
/// 同时把结算数据主动推给宿主。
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

    fn state_json(&self) -> String {
        let j = &self.inner.judge;
        let counts = j.counts();
        format!(
            r#"{{"combo":{},"score":{},"accuracy":{},"perfect":{},"good":{},"bad":{},"miss":{},"finished":{}}}"#,
            j.combo(),
            j.score() as i64,
            j.accuracy(),
            counts[0],
            counts[1],
            counts[2],
            counts[3],
            self.finished,
        )
    }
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

    fn as_any_mut(&mut self) -> Option<&mut dyn Any> {
        Some(self)
    }

    fn next_scene(&mut self, tm: &mut TimeManager) -> NextScene {
        match self.inner.next_scene(tm) {
            // 结算页由 Compose 画：吞掉 Overlay，顺手把成绩推上去。
            NextScene::Overlay(_) => {
                if !self.finished {
                    self.finished = true;
                    report(format!(r#"{{"type":"finished","result":{}}}"#, self.result_json()));
                }
                NextScene::None
            }
            // 暂停界面里的「返回」会让 `GameScene` 要求弹出自己（`should_exit`）。
            // 我们的场景栈里只有这一层，`Main` 会把这次 Pop 当成「弹不出去 → 重新 enter」，
            // 也就是悄悄重开一局。所以这里拦下来，改成通知宿主回选歌页。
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

/// 装一张谱面：读 info → 取曲绘背景 → 建 GameScene → 装进 Main。
async fn load(main: &mut Option<Main>, path: String, mode: i32, config: Option<Config>, range: Option<(f64, Option<f64>)>) -> Result<()> {
    let t0 = std::time::Instant::now();
    let stage = |what: &str| crate::log_error(&format!("load [{:>6.2}s] {what}", t0.elapsed().as_secs_f64()));
    stage(&format!("start: {path}"));
    report(r#"{"type":"loading"}"#.to_owned());

    let mut fs = fs_from_file(std::path::Path::new(&path)).with_context(|| format!("打开谱面失败: {path}"))?;
    stage("fs opened");
    let info = load_info(fs.as_mut()).await.context("读取谱面信息失败")?;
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
    let boxed: Box<dyn Scene> = Box::new(EngineScene { inner: game, finished: false, exited: false });
    match main {
        Some(m) => {
            // 换谱：把旧场景整个换掉，时间轴归零。
            m.scenes.clear();
            m.scenes.push(boxed);
            m.seek_time(0.);
            boxed_enter(m)?;
        }
        None => {
            *main = Some(Main::new(boxed, TimeManager::default(), None).await.context("创建 Main 失败")?);
        }
    }
    RUNNING.store(true, Ordering::Relaxed);
    report(format!(r#"{{"type":"started","duration":{}}}"#, track_length));
    stage("started");
    Ok(())
}

fn boxed_enter(main: &mut Main) -> Result<()> {
    let (scenes, tm) = main.scenes_and_time();
    if let Some(top) = scenes.last_mut() {
        top.enter(tm, None)?;
    }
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

    loop {
        // 每帧的间隔与最差帧（判定掉帧就看 worst）。
        let now_frame = std::time::Instant::now();
        let frame_dt = now_frame.duration_since(fps_last_frame).as_secs_f32();
        fps_last_frame = now_frame;
        fps_frames += 1;
        fps_worst = fps_worst.max(frame_dt);
        for cmd in take_commands() {
            match cmd {
                Cmd::Load { path, mode, config, range } => {
                    if let Err(err) = load(&mut main, path, mode, config, range).await {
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
                Cmd::Restart => {
                    if let Some(m) = &mut main {
                        m.seek_time(0.);
                        boxed_enter(m)?;
                    }
                }
                Cmd::SetVolume(music, sfx) => {
                    if let Some(m) = &mut main {
                        let (scenes, _) = m.scenes_and_time();
                        if let Some(any) = scenes.last_mut().and_then(|s| s.as_any_mut()) {
                            if let Some(scene) = any.downcast_mut::<EngineScene>() {
                                scene.inner.set_volume(music, sfx);
                            }
                        }
                    }
                }
                Cmd::Export { width, height, fps, duration } => {
                    if let Some(m) = &mut main {
                        // 导出前把配置调好：autoplay、关交互、隐藏暂停（后者由 recording 标记管）。
                        {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(any) = scenes.last_mut().and_then(|s| s.as_any_mut()) {
                                if let Some(scene) = any.downcast_mut::<EngineScene>() {
                                    let cfg = &mut scene.inner.res.config;
                                    cfg.mods.insert(dps::config::Mods::AUTOPLAY);
                                    cfg.interactive = false;
                                    cfg.render_ui_pause = false;
                                }
                            }
                        }
                        dps::ext::set_recording(true);
                        dps::ext::set_audio_silent(true);
                        // 静音标记只是让 `set_volume` 算出 amplifier=0，还得推一次才生效。
                        {
                            let (scenes, _) = m.scenes_and_time();
                            if let Some(any) = scenes.last_mut().and_then(|s| s.as_any_mut()) {
                                if let Some(scene) = any.downcast_mut::<EngineScene>() {
                                    let v = scene.inner.res.config.volume_music;
                                    scene.inner.set_volume(v, scene.inner.res.config.volume_sfx);
                                }
                            }
                        }
                        let total_frames = ((duration.max(0.1)) * fps).ceil() as u32;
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
                const EXPORT_BATCH: u32 = 16;
                let mut export_error: Option<String> = None;
                let mut export_finished = false;
                if let Some(ex) = &mut export {
                    for _ in 0..EXPORT_BATCH {
                        // 取消 / 退出要能在一批之内被看见（不拿走命令，留给下一轮统一处理）。
                        if QUEUE.lock().unwrap().iter().any(|c| matches!(c, Cmd::CancelExport | Cmd::Exit)) {
                            break;
                        }
                        let t = ex.frame_time();
                        m.seek_time(t);
                        let res = (|| -> Result<()> {
                            m.update()?;
                            // 设导出目标：`chart_onto()` 会优先返回它，画面渲到离屏 FBO。
                            {
                                let (scenes, _) = m.scenes_and_time();
                                if let Some(any) = scenes.last_mut().and_then(|s| s.as_any_mut()) {
                                    if let Some(scene) = any.downcast_mut::<EngineScene>() {
                                        scene.inner.res.export_target = Some(ex.target);
                                    }
                                }
                            }
                            m.render(&mut painter)?;
                            // 渲完清掉，避免影响正常播放。
                            {
                                let (scenes, _) = m.scenes_and_time();
                                if let Some(any) = scenes.last_mut().and_then(|s| s.as_any_mut()) {
                                    if let Some(scene) = any.downcast_mut::<EngineScene>() {
                                        scene.inner.res.export_target = None;
                                    }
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
                        // 每 30 帧报一次进度（一批 16 帧，所以有时一批报两次）。
                        if ex.frame % 30 == 0 || ex.frame + 1 == ex.total_frames {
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
                        // 状态每秒回传 10 次就够 Compose 画 HUD 了，太频繁反而抢 JNI。
                        if now - last_report > 0.1 || now < last_report {
                            last_report = now;
                            let (scenes, _) = m.scenes_and_time();
                            let payload = scenes
                                .last_mut()
                                .and_then(|s| s.as_any_mut())
                                .and_then(|any| any.downcast_mut::<EngineScene>())
                                .map(|s| s.state_json());
                            if let Some(payload) = payload {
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
