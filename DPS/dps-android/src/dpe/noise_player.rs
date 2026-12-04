//! 「噪域播放器」：把一段视频逐格取色，写成一张**全程只有噪域**的官方格式谱面。
//!
//! 为什么产出谱面而不是视频：噪域逐像素的样子（底色、噪点、描边、辉光、岩浆）全在引擎的
//! 着色器里，`blockAreaList` 是那套着色器唯一的输入。写一张谱面既不必在这里重做一遍着色器，
//! 产出的谱面也能在渲染页里照常调参、预览、续渲。
//!
//! 时间轴：谱面里的 `0` 就是视频截取段的起点，`song.mp3` 也从这一点截到终点 —— 两边用同一把
//! 尺子，噪域与声音自然对得上（`info.yml` 里 `offset` 固定 0）。
//!
//! 坐标：谱面的百分比坐标原点在**左下角**、`(1, 1)` 在右上角；视频的像素行从上往下，所以
//! 第 `row` 行（0 起）落在 `y ∈ [1 - (row + 1) / rows, 1 - row / rows]`。
//!
//! **解码交给宿主**：桌面端是 ffmpeg 子进程，Android 是系统 `MediaCodec`。两者都通过
//! [`VideoSource`] 接口接进来，这一层只认「一帧 `cols*rows*3` 字节的 rgb24 像素」，
//! 所以取色、行程编码、谱面 JSON、打包这几步在两个平台上跑的是同一份代码。

use std::{
    cmp::Ordering,
    fs::File,
    io::{BufWriter, Write},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, Ordering as AtomicOrdering},
        Mutex,
    },
};

use anyhow::{anyhow, bail, Context, Result};
use dps::core::simple_block_area;
use serde::{Deserialize, Serialize};
use zip::{write::FileOptions, CompressionMethod, ZipWriter};

/// 抽帧时最多保留多少格。再大只是把谱面写成一坨、渲染也跑不动。
const MAX_CELLS: u32 = 65_536;
/// 颜色合并容差的上限（与 0~255 的颜色分量同量纲）。
const MAX_TOLERANCE: u32 = 64;

// ---------------------------------------------------------------------------
// 进度：抽帧在上一秒几十帧地跑，前端按固定间隔轮询这个静态量
// ---------------------------------------------------------------------------

#[derive(Serialize, Clone, Default)]
#[serde(rename_all = "camelCase")]
pub struct ConversionProgress {
    pub running: bool,
    /// `probe` / `audio` / `frames` / `chart` / `done` / `failed`
    pub stage: String,
    pub frame: u64,
    pub frames: u64,
}

static PROGRESS: Mutex<ConversionProgress> = Mutex::new(ConversionProgress {
    running: false,
    stage: String::new(),
    frame: 0,
    frames: 0,
});

/// 同一时间只跑一趟：两趟同时抽帧既抢 CPU，又会往同一个输出目录里写。
static BUSY: AtomicBool = AtomicBool::new(false);

fn report(stage: &str, frame: u64, frames: u64) {
    if let Ok(mut progress) = PROGRESS.lock() {
        progress.running = true;
        progress.stage = stage.to_owned();
        progress.frame = frame;
        progress.frames = frames;
    }
}

fn report_done(stage: &str) {
    if let Ok(mut progress) = PROGRESS.lock() {
        progress.running = false;
        progress.stage = stage.to_owned();
    }
}

/// 前端按固定间隔轮询这个快照显示进度条。
pub fn progress() -> ConversionProgress {
    PROGRESS.lock().map(|it| it.clone()).unwrap_or_default()
}

// ---------------------------------------------------------------------------
// 参数与返回值
// ---------------------------------------------------------------------------

fn default_rate() -> f64 {
    8.0
}

fn default_tolerance() -> u32 {
    6
}

fn default_keep_audio() -> bool {
    true
}

#[derive(Deserialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct VideoNoiseParams {
    /// 视频文件路径。
    pub video: String,
    /// 横向格数（纵向按视频宽高比算，或由 `rows` 指定）。
    pub cols: u32,
    /// 纵向格数，0 = 按宽高比自动算。
    #[serde(default)]
    pub rows: u32,
    /// 每秒取多少次色，也就是谱面里颜色更新的频率。
    #[serde(default = "default_rate")]
    pub rate: f64,
    /// 截取起点（秒）。
    #[serde(default)]
    pub start: f64,
    /// 截取终点（秒），`<= start` 表示到视频结尾。
    #[serde(default)]
    pub end: f64,
    /// 同一格颜色变化不超过它（0~255）就延用上一条噪域 —— 谱面条目数几乎由它决定。
    #[serde(default = "default_tolerance")]
    pub tolerance: u32,
    /// 保留视频原声；没有音轨或被关掉时生成等长静音。
    #[serde(default = "default_keep_audio")]
    pub keep_audio: bool,
    /// 输出画面的宽高比（宽 / 高）；0 = 跟视频自己的比例。
    ///
    /// 写进谱面的 `info.yml` 与自带的 `config.toml`（带 `forceAspectRatio`）：格子仍是
    /// 视频里那一块的颜色，只是整张谱面按选定的比例铺满画面。
    #[serde(default)]
    pub aspect: f64,
    /// 谱面名（同时是输出的 `.pez` 文件名）；空 = 视频文件名。
    #[serde(default)]
    pub name: String,
    /// 输出目录；空 = `<程序目录>/tools/blockAreaPlayer`。
    #[serde(default)]
    pub output_dir: String,
}

#[derive(Serialize, Clone, Default)]
#[serde(rename_all = "camelCase")]
pub struct VideoMeta {
    pub duration: f64,
    pub width: u32,
    pub height: u32,
    pub fps: f64,
    pub has_audio: bool,
}

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct ChartReport {
    /// 生成的谱面包（`.pez`）。谱面文件夹的四个文件平铺在包根上，渲染页「导入谱面」直接认它。
    pub file: String,
    /// 谱面包所在的文件夹。
    pub dir: String,
    /// `blockAreaList` 的条目数。
    pub entries: u64,
    pub cols: u32,
    pub rows: u32,
    /// 实际读到的帧数。
    pub frames: u64,
    /// 截取段的秒数。
    pub duration: f64,
}

// ---------------------------------------------------------------------------
// 对外的三步：读视频信息 / 转换 / 列产物
// ---------------------------------------------------------------------------

/// 读视频的时长、分辨率、帧率、有没有音轨。
pub async fn probe_video(source: &mut dyn VideoSource, path: &str) -> Result<VideoMeta> {
    let video = PathBuf::from(path.trim());
    if !video.is_file() {
        bail!("tool-video.video-missing");
    }
    source.probe(&video)
}

/// 转换：同一时间只跑一趟（两趟同时抽帧既抢 CPU，又会往同一个输出目录里写）。
///
/// `default_dir` 是参数里没指定输出目录时用的那个目录，由调用方按程序目录与设置算好 ——
/// 这一层不认「程序目录」这种东西。
///
/// 解码交给传进来的 [`VideoSource`]：Android 上是 MediaCodec，桌面端是 ffmpeg。
pub async fn convert(
    source: &mut dyn VideoSource,
    default_dir: &Path,
    params: VideoNoiseParams,
) -> Result<ChartReport> {
    if BUSY.swap(true, AtomicOrdering::SeqCst) {
        bail!("tool-video.busy");
    }
    let result = convert_inner(source, default_dir, params).await;
    BUSY.store(false, AtomicOrdering::SeqCst);
    report_done(if result.is_ok() { "done" } else { "failed" });
    result
}

/// 「输出列表」里的一行。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ToolOutput {
    /// 文件名（带 `.pez` 后缀）。
    pub name: String,
    /// 绝对路径，前端拿它去渲染页载入。
    pub path: String,
    /// 字节数。
    pub size: u64,
    /// 修改时间（毫秒时间戳）；取不到时是 0。
    pub modified: i64,
}

/// 列出输出目录里的 `.pez`，按修改时间从新到旧（新的在上面）。
///
/// 目录还不存在（一次都没生成过）时返回空列表，不报错 —— 前端那栏就显示「还没有生成过谱面」。
pub async fn outputs(dir: &str) -> Result<Vec<ToolOutput>> {
    let dir = PathBuf::from(dir.trim());
    if dir.as_os_str().is_empty() || !dir.is_dir() {
        return Ok(Vec::new());
    }
    let mut outputs = Vec::new();
    let mut entries = tokio::fs::read_dir(&dir).await?;
    while let Some(entry) = entries.next_entry().await? {
        let path = entry.path();
        let is_pez = path
            .extension()
            .is_some_and(|ext| ext.to_string_lossy().eq_ignore_ascii_case("pez"));
        if !is_pez || !path.is_file() {
            continue;
        }
        let Ok(metadata) = entry.metadata().await else {
            continue;
        };
        let modified = metadata
            .modified()
            .ok()
            .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|delta| delta.as_millis() as i64)
            .unwrap_or(0);
        outputs.push(ToolOutput {
            name: path
                .file_name()
                .map(|name| name.to_string_lossy().to_string())
                .unwrap_or_default(),
            path: path.to_string_lossy().to_string(),
            size: metadata.len(),
            modified,
        });
    }
    outputs.sort_by(|a, b| b.modified.cmp(&a.modified).then_with(|| a.name.cmp(&b.name)));
    Ok(outputs)
}

// ---------------------------------------------------------------------------
// 主流程
// ---------------------------------------------------------------------------

async fn convert_inner(
    source: &mut dyn VideoSource,
    default_dir: &Path,
    params: VideoNoiseParams,
) -> Result<ChartReport> {
    let video = PathBuf::from(params.video.trim());
    if !video.is_file() {
        bail!("tool-video.video-missing");
    }
    report("probe", 0, 0);
    let meta = source.probe(&video)?;

    // 截取段：终点越界就收到视频结尾，起点夹在片子中间。
    let start = params.start.max(0.).min((meta.duration - 0.05).max(0.));
    let end = if params.end > start + 0.05 {
        params.end.min(meta.duration)
    } else {
        meta.duration
    };
    let duration = end - start;
    if duration <= 0.05 {
        bail!("tool-video.range-empty");
    }

    let cols = params.cols.clamp(2, 256);
    let rows = if params.rows == 0 {
        ((cols as f64 * meta.height as f64 / meta.width as f64).round() as u32)
            .max(1)
            .min(256)
    } else {
        params.rows.clamp(1, 256)
    };
    if cols * rows > MAX_CELLS {
        bail!("tool-video.grid-too-large");
    }
    let rate = params.rate.clamp(1., 60.);
    let tolerance = params.tolerance.min(MAX_TOLERANCE) as u8;
    // 输出比例：0 = 跟视频；选了比例就夹一下（免得写出 0 或无穷大那种宽高比）
    let video_aspect = meta.width as f64 / meta.height as f64;
    let aspect = if params.aspect > 0. {
        params.aspect.clamp(0.1, 10.)
    } else {
        video_aspect
    };
    let force_aspect = params.aspect > 0.;

    let name = {
        let requested = params.name.trim();
        if requested.is_empty() {
            video
                .file_stem()
                .map(|it| it.to_string_lossy().into_owned())
                .unwrap_or_default()
        } else {
            requested.to_owned()
        }
    };
    let name = sanitize(&name);

    // 输出目录先算出来：谱面包直接在这里成型，不再经临时目录 —— 谱面 JSON 有几十 MB，
    // 先写进临时目录、打包时再读回来压缩，等于把同样的字节在磁盘上搬两遍。
    let dir = if params.output_dir.trim().is_empty() {
        default_dir.to_path_buf()
    } else {
        PathBuf::from(params.output_dir.trim())
    };
    tokio::fs::create_dir_all(&dir)
        .await
        .with_context(|| format!("tool-video.output-dir: {}", dir.display()))?;
    let pez = dir.join(format!("{name}.pez"));

    // 音频与曲绘先取到内存（几百 KB 到几 MB）：它们要成为包里的条目，而条目一旦开始写
    // 就没法撤销，所以等 ffmpeg 真交出内容之后再动手。背景取不到也不打断整趟转换。
    report("audio", 0, 0);
    let (music, music_data) = source.audio(&video, start, duration, meta.has_audio && params.keep_audio)?;
    let cover = source.cover(&video, aspect).ok().flatten();

    // 打成**一个 `.pez`**（谱面文件夹的四个文件平铺在包根上，渲染页「导入谱面」直接认
    // 这种包）。先写 `<名字>.pez.part`，全部成型才改名，半路失败不会留下半套文件。
    // 压缩级别取 3：谱面 JSON 是这一趟里最大的一块（一份 60 s / 847k 条的谱面约 144 MB
    // 文本），实测 9 级 4.5 s、6 级 2.9 s、3 级 2.1 s、1 级 1.6 s，而 3 级只比 6 级大 4%
    // （1 级要大一倍多）—— 再往上调省不下几个字节，纯粹烧时间。
    let mut pack = ZipPack::create(&pez, 3)?;
    pack.bytes(
        "info.yml",
        info_yaml(&name, duration, aspect, &music, cover.is_some())?.as_bytes(),
    )?;
    pack.bytes(
        "config.toml",
        chart_config_toml(aspect, force_aspect, meta.width, meta.height, meta.fps).as_bytes(),
    )?;
    pack.bytes(&music, &music_data)?;
    if let Some(cover) = &cover {
        pack.bytes("background.png", cover)?;
    }

    let total = (duration * rate).round().max(1.) as u64;
    report("frames", 0, total);
    let mut grid = Grid::new(cols, rows, tolerance);
    let frames = {
        let mut sink = GridSink { grid: &mut grid, rate, total, frames: 0 };
        source.decode(&video, start, duration, cols, rows, rate, &mut sink)?;
        sink.frames()
    };
    if frames == 0 {
        bail!("tool-video.decode-failed: 一帧都没取到");
    }
    grid.frames = frames;
    grid.close_all(duration);
    let runs = grid.finish();

    let entries = runs.len() as u64;
    report("chart", 0, entries);
    // 谱面 JSON 直接从内存流进 zip 里那个条目：不落盘，也就没有「写完再读回来压缩」那一趟。
    pack.entry("chart.json", |out| write_chart(out, &runs, cols, rows))?;
    // 收尾：写完中央目录再改名成 `.pez`，这一步只剩几毫秒
    report("save", 0, 0);
    pack.finish()?;

    Ok(ChartReport {
        file: pez.display().to_string(),
        dir: dir.display().to_string(),
        entries,
        cols,
        rows,
        frames,
        duration,
    })
}

// ---------------------------------------------------------------------------
// 解码：交给宿主（Android 侧 MediaCodec）
// ---------------------------------------------------------------------------
//
// 桌面端这一段是起一个 `ffmpeg` 子进程取 rgb24 帧。Android 上没有 ffmpeg，改成由宿主
// 用系统自带的 `MediaCodec` 解码，再把**已经缩到 `cols × rows` 的 rgb24 帧**喂进来。
//
// 这样切的好处是：取色、行程编码、谱面 JSON、`info.yml`、打包这几步一行都不用改 ——
// 它们只认「一帧 `cols*rows*3` 字节的像素」，不关心像素是怎么来的。
//
// 宿主那边需要提供三样东西：
//   1. 视频元数据（时长 / 宽高 / 帧率 / 有无音轨）—— `MediaMetadataRetriever`；
//   2. 从 `start` 开始的连续帧，按 `rate` 抽、每帧缩到 `cols × rows`，
//      逐帧通过 [`FrameSink::push`] 送去；
//   3. 截取段的音频与一张封面。

/// 宿主喂帧的接口。实现方负责解码与缩放，只把缩好的 rgb24 帧交过来。
pub trait FrameSink {
    /// 收到一帧。`time` 是这一帧相对截取段起点的秒数。
    fn push(&mut self, frame: &[u8], time: f64) -> Result<()>;
    /// 已收到的帧数（进度回报用）。
    fn frames(&self) -> u64;
}

/// 宿主必须提供的能力。桌面端用 ffmpeg 实现，Android 用 MediaCodec 实现。
pub trait VideoSource {
    /// 读视频信息。`path` 是视频绝对路径。
    fn probe(&mut self, path: &Path) -> Result<VideoMeta>;

    /// 解码并逐帧送出。
    ///
    /// * `start` / `duration` —— 截取段（秒）
    /// * `cols` / `rows` —— 目标网格，每一帧都要缩到这个尺寸后交出
    /// * `rate` —— 每秒抽多少帧
    fn decode(
        &mut self,
        path: &Path,
        start: f64,
        duration: f64,
        cols: u32,
        rows: u32,
        rate: f64,
        sink: &mut dyn FrameSink,
    ) -> Result<()>;

    /// 取截取段的音频。返回 `(包里的文件名, 音频内容)`。
    ///
    /// 谱面的 `music` 必须存在（渲染管线开跑第一件事就是读它），所以**永远**要交出一份：
    /// 取不到原声时返回等长静音。
    fn audio(&mut self, path: &Path, start: f64, duration: f64, keep: bool) -> Result<(String, Vec<u8>)>;

    /// 生成封面图（PNG）。返回 `None` 表示这一趟不带封面 —— 谱面照样能跑。
    fn cover(&mut self, path: &Path, aspect: f64) -> Result<Option<Vec<u8>>>;
}

/// 把 `Grid` 接到 [`FrameSink`] 上，顺便把进度回报出去。
struct GridSink<'a> {
    grid: &'a mut Grid,
    rate: f64,
    total: u64,
    frames: u64,
}

impl FrameSink for GridSink<'_> {
    fn push(&mut self, frame: &[u8], time: f64) -> Result<()> {
        self.grid.push_frame(frame, time);
        self.frames += 1;
        if self.frames % 4 == 0 {
            report("frames", self.frames, self.total);
        }
        Ok(())
    }

    fn frames(&self) -> u64 {
        self.frames
    }
}

// ---------------------------------------------------------------------------
// 取色与行程编码
// ---------------------------------------------------------------------------

struct Run {
    cell: u32,
    start: f64,
    end: f64,
    color: [u8; 3],
}

/// 逐格攒「颜色连续的一段」（行程编码）。
///
/// 每一段最后写成一条噪域。不做这层合并的话，条目数就是 `格数 × 帧数`，
/// 一分钟的视频能写出上百万条 —— 谱面文件上百 MB，渲染时每帧还要把所有条目扫一遍。
struct Grid {
    tolerance: u8,
    /// 每格当前那段颜色；`None` = 还没开始（或已收口）。
    open: Vec<Option<[u8; 3]>>,
    start: Vec<f64>,
    runs: Vec<Run>,
    frames: u64,
}

impl Grid {
    fn new(cols: u32, rows: u32, tolerance: u8) -> Self {
        let cells = (cols * rows) as usize;
        Self {
            tolerance,
            open: vec![None; cells],
            start: vec![0.; cells],
            runs: Vec::new(),
            frames: 0,
        }
    }

    fn push_frame(&mut self, frame: &[u8], time: f64) {
        for cell in 0..self.open.len() {
            let at = cell * 3;
            let color = [frame[at], frame[at + 1], frame[at + 2]];
            match self.open[cell] {
                Some(previous) if within(previous, color, self.tolerance) => {}
                Some(_) => {
                    self.close(cell, time);
                    self.start_at(cell, time, color);
                }
                None => self.start_at(cell, time, color),
            }
        }
    }

    fn start_at(&mut self, cell: usize, time: f64, color: [u8; 3]) {
        self.open[cell] = Some(color);
        self.start[cell] = time;
    }

    fn close(&mut self, cell: usize, end: f64) {
        let Some(color) = self.open[cell].take() else {
            return;
        };
        let start = self.start[cell];
        // 零长的段在谱面里永远不可见，不如不写。
        if end > start + 1e-4 {
            self.runs.push(Run {
                cell: cell as u32,
                start,
                end,
                color,
            });
        }
    }

    fn close_all(&mut self, end: f64) {
        for cell in 0..self.open.len() {
            self.close(cell, end);
        }
    }

    /// 按时间排一遍：谱面条目通常也按时间顺序读，排好之后文件里的顺序就是播放顺序。
    fn finish(mut self) -> Vec<Run> {
        self.runs.sort_by(|a, b| {
            a.start
                .partial_cmp(&b.start)
                .unwrap_or(Ordering::Equal)
                .then_with(|| a.cell.cmp(&b.cell))
        });
        self.runs
    }
}

fn within(a: [u8; 3], b: [u8; 3], tolerance: u8) -> bool {
    a.iter()
        .zip(b.iter())
        .all(|(x, y)| x.abs_diff(*y) <= tolerance)
}

// ---------------------------------------------------------------------------
// 写谱面 / info.yml
// ---------------------------------------------------------------------------

/// 一条**不可见**的判定线：`alpha` 恒 0，没有音符。
///
/// 输出只要噪域，判定线与按键都不该出现；但留一条线比留空列表稳 ——
/// 引擎里几处「取第一条线」的地方不必为此多一个分支。
const JUDGE_LINE: &str = concat!(
    r#"{"bpm":120.0,"#,
    r#""judgeLineDisappearEvents":[{"startTime":0.0,"endTime":0.0,"start":0.0,"end":0.0,"start2":0.0,"end2":0.0}],"#,
    r#""judgeLineRotateEvents":[{"startTime":0.0,"endTime":0.0,"start":0.0,"end":0.0}],"#,
    r#""judgeLineMoveEvents":[{"startTime":0.0,"endTime":0.0,"start":0.0,"end":0.0,"start2":0.0,"end2":0.0}],"#,
    r#""speedEvents":[{"startTime":0.0,"endTime":0.0,"value":1.0}],"#,
    r#""notesAbove":[],"notesBelow":[]}"#,
);

/// 把谱面 JSON 写进 `out` —— 打包时 `out` 就是 zip 里那个条目，所以这几十 MB 文本不落盘，
/// 写完也不必再读回来。每 4096 条报一次进度（这一阶段的分母是噪域条目数）。
///
/// 噪域写的是紧凑表 `simpleBlockArea`（格式见 `dps::core::simple_block_area`）：一条记录
/// 6~9 字节，同一份画面比「一条一个 JSON 对象」小一个数量级。这不只是省磁盘 —— 上百万个
/// 对象能把 chart.json 撑到几 GB，而 zip 的单个条目超过 4 GiB 会直接写不进去。
fn write_chart(out: &mut dyn Write, runs: &[Run], cols: u32, rows: u32) -> Result<()> {
    let mut out = BufWriter::with_capacity(1 << 20, out);
    out.write_all(br#"{"formatVersion":3,"offset":0.0,"judgeLineList":["#)?;
    out.write_all(JUDGE_LINE.as_bytes())?;
    let data = simple_block_area::pack(
        runs.iter()
            .map(|run| (run.cell as u16, millis(run.start), millis(run.end), run.color)),
        |done, total| report("chart", done, total),
    );
    out.write_all(br#"],"blockAreaList":[],"simpleBlockArea":"#)?;
    out.write_all(simple_block_area::field_prefix(cols, rows).as_bytes())?;
    out.write_all(simple_block_area::encode(&data).as_bytes())?;
    // 关掉 `data` 的引号、`simpleBlockArea` 对象、以及谱面根对象
    out.write_all(br#""}}"#)?;
    out.flush()?;
    Ok(())
}

/// 秒 → 毫秒（紧凑表的时间单位）。视频长过 49 天才会越界，直接截住。
fn millis(seconds: f64) -> u32 {
    (seconds.max(0.) * 1000.).round().min(u32::MAX as f64) as u32
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct InfoFile {
    name: String,
    composer: String,
    charter: String,
    illustrator: String,
    level: String,
    /// 定数（数字），谱面难度文本在 `level` 里，见 `DPS::fs::info_from_yaml`。
    difficulty: f64,
    format: String,
    chart: String,
    music: String,
    illustration: String,
    aspect_ratio: f64,
    preview_start: f64,
    preview_end: f64,
    offset: f64,
    /// 背景压暗程度；纯白曲绘要写 0，否则白底会压成灰。
    background_dim: f32,
    tags: Vec<String>,
}

fn info_yaml(name: &str, duration: f64, aspect: f64, music: &str, cover: bool) -> Result<String> {
    let info = InfoFile {
        name: name.to_owned(),
        composer: name.to_owned(),
        charter: "DPRecorder".to_owned(),
        illustrator: "DPRecorder".to_owned(),
        level: "SP Lv.0".to_owned(),
        difficulty: 0.,
        format: "pgr".to_owned(),
        chart: "chart.json".to_owned(),
        music: music.to_owned(),
        illustration: if cover {
            "background.png".to_owned()
        } else {
            String::new()
        },
        aspect_ratio: aspect,
        preview_start: 0.,
        preview_end: duration,
        offset: 0.,
        background_dim: 0.,
        tags: vec!["噪域".to_owned()],
    };
    Ok(serde_yaml::to_string(&info)?)
}

/// 谱面自带的渲染配置（`config.toml`）：这张谱面只该长出噪域，别的元素一概不画。
///
/// 只有 DPRecorder 读它（引擎不读），键名与程序的 `config.toml` 一致（见
/// `chart_config::ALLOWED`）。写死的这几项是「噪域播放器的成品长什么样」：
/// 偏移 0（音画已经对齐）、总分 1、只留噪域；宽高比按工具页选的输出比例，
/// 选过比例才带 `forceAspectRatio`（没选就让画面自己按视频比例换边）。
/// 出片分辨率与帧率跟原视频一致（`resolution` / `fps`），成片就与视频同尺寸、同节奏。
/// 背景：`renderBg` 打开、压在 0 —— 曲绘是一张纯白图，底就是白的；要别的底色
/// 在渲染页「界面 → 纯色背景」里填，那项优先于这里。
fn chart_config_toml(aspect: f64, force_aspect: bool, width: u32, height: u32, fps: f64) -> String {
    // 帧率取整、至少 1：出片帧率是整数，视频里的 29.97 这种按四舍五入走
    let fps = fps.round().clamp(1., 240.) as u32;
    format!(
        "# 这张谱面自带的渲染配置：只留噪域，其它谱面元素全部关掉。\n\
         # 只有 DPRecorder 读它（引擎不读），键名与程序的 config.toml 一致。\n\
         offset = 0.0\n\
         scoreTotal = 1\n\
         aspectRatio = {aspect:.6}\n\
         forceAspectRatio = {force_aspect}\n\
         backgroundDim = 0.00\n\
         resolution = [{width}, {height}]\n\
         fps = {fps}\n\
         \n\
         renderBlockArea = true\n\
         renderLine = false\n\
         renderNote = false\n\
         renderDoubleHint = false\n\
         renderPendingNote = false\n\
         renderBg = true\n\
         renderUiPause = false\n\
         renderUiName = false\n\
         renderUiLevel = false\n\
         renderUiDifficulty = false\n\
         renderUiScore = false\n\
         renderUiCombo = false\n\
         renderUiBar = false\n"
    )
}

/// 文件名里不能出现的字符换掉，首尾的点与空白也去掉（Windows 上会被静默丢弃）。
fn sanitize(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| {
            if c.is_control() || r#"\/:*?"<>|"#.contains(c) {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.').trim().to_owned();
    if trimmed.is_empty() {
        "噪域谱面".to_owned()
    } else {
        trimmed
    }
}

/// 已经是压缩格式的后缀：再 deflate 一遍体积几乎不变，只是白烧 CPU（几十 MB 的谱面包里
/// 音频与图片占大头，跳过它们能省下打包时间的大半）。
fn zip_method_of(path: &Path) -> CompressionMethod {
    let extension = path
        .extension()
        .map(|it| it.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    match extension.as_str() {
        "mp3" | "ogg" | "m4a" | "aac" | "flac" | "jpg" | "jpeg" | "png" | "webp" | "zip"
        | "pez" => CompressionMethod::Stored,
        _ => CompressionMethod::Deflated,
    }
}

/// 边生成边打包的 zip 写入器：条目的内容由调用方现写（内存块或者流），**不落中间文件**。
///
/// 谱面 JSON 有几十 MB，先写进临时目录再读回来压缩，等于把同样的字节在磁盘上搬两遍；这里
/// 内容直接从生成处流进 zip，谱面包从一开始就写在输出目录里。
///
/// 写到一半失败要能收场：先落 `<目标名>.part`，[`Self::finish`] 时才改名成目标名 ——
/// 半路出错（抽帧失败、程序被杀）不会在输出目录里留下一个看起来能打开、其实不完整的包。
///
/// 与 DPR 的 `common::ZipPack` 是同一套行为；这里自带一份是为了让这一层不反过来依赖那边。
struct ZipPack {
    /// `finish` 之后变成 `None`：那时文件已经改名，`Drop` 不该再删。
    zip: Option<ZipWriter<BufWriter<File>>>,
    path: PathBuf,
    part: PathBuf,
    level: i64,
}

impl ZipPack {
    /// 建一个包，`level` 是 deflate 压缩级别（0~9）。
    fn create(path: impl Into<PathBuf>, level: i64) -> Result<Self> {
        let path = path.into();
        let part = path.with_extension(match path.extension() {
            Some(extension) => format!("{}.part", extension.to_string_lossy()),
            None => "part".to_owned(),
        });
        let file = File::create(&part)?;
        Ok(Self {
            zip: Some(ZipWriter::new(BufWriter::new(file))),
            path,
            part,
            level,
        })
    }

    /// 写一个已经在内存里的条目（`info.yml`、`config.toml`、音频、曲绘这类）。
    fn bytes(&mut self, name: &str, data: &[u8]) -> Result<()> {
        self.entry(name, |out| Ok(out.write_all(data)?))
    }

    /// 写一个内容现生成的条目：`write` 拿到的是 zip 里那条数据的写入端。
    fn entry<F>(&mut self, name: &str, write: F) -> Result<()>
    where
        F: FnOnce(&mut dyn Write) -> Result<()>,
    {
        let zip = self.zip.as_mut().ok_or_else(|| anyhow!("zip 已经收尾"))?;
        let method = zip_method_of(Path::new(name));
        let options = FileOptions::<()>::default()
            .compression_method(method)
            // `Stored` 不接受压缩级别：给了会得到 `Unsupported compression level`
            .compression_level(matches!(method, CompressionMethod::Deflated).then_some(self.level))
            .unix_permissions(0o755);
        zip.start_file_from_path(name, options)?;
        write(zip)
    }

    /// 收尾：写完中央目录，再把 `.part` 改名成目标文件。
    fn finish(mut self) -> Result<()> {
        let zip = self.zip.take().ok_or_else(|| anyhow!("zip 已经收尾"))?;
        let mut file = zip.finish()?;
        file.flush()?;
        drop(file);
        std::fs::rename(&self.part, &self.path)?;
        Ok(())
    }
}

impl Drop for ZipPack {
    fn drop(&mut self) {
        // 没收尾就丢掉：删掉半成品
        if self.zip.is_some() {
            let _ = std::fs::remove_file(&self.part);
        }
    }
}
