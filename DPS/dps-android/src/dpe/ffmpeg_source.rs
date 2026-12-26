//! 用 **ffmpeg 可执行文件**实现的 [`VideoSource`]。
//!
//! 命令与滤镜跟桌面端 `noise_player.rs` 里那套一致（`fps=..,scale=..:flags=area` 出 rgb24 裸帧），
//! 只有两点不同：
//!   * 用同步 `std::process::Command` —— 抽帧本来就在后台线程里跑，没必要再套一层 async；
//!   * ffmpeg 的路径由宿主传进来（APK 里 `assets/ffmpeg/<abi>/ffmpeg`，首启解到 filesDir）。
//!
//! 为什么要能 exec：`targetSdk` 降到 28 就是为了这一条 —— 29 起系统禁止应用执行自己私有
//! 目录里的文件（W^X），而 ffmpeg 只能以可执行文件的形式用。

use std::{
    io::{ErrorKind, Read},
    path::Path,
    process::{Child, Command, Stdio},
    sync::mpsc,
    thread,
    time::Duration,
};

use anyhow::{bail, Result};

use super::noise_player::{FrameSink, VideoMeta, VideoSource};

/// 单次 ffmpeg 调用无进展上限；超时即 kill + wait，避免 BUSY 永久卡住转换（R10）。
const CMD_TIMEOUT: Duration = Duration::from_secs(120);

/// 子进程守卫：无论正常结束还是中途 `?` 返回，都 kill + wait 回收，不留僵尸进程。
struct ChildGuard {
    child: Child,
    stderr: Option<thread::JoinHandle<String>>,
}

impl Drop for ChildGuard {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        if let Some(handle) = self.stderr.take() {
            let _ = handle.join();
        }
    }
}

/// 带硬超时的 `Command::output()` 等价物：worker 线程读 stdout/stderr，主线程按超时回收子进程。
fn run_with_timeout(cmd: &mut Command, timeout: Duration) -> Result<std::process::Output> {
    let child = cmd.stdout(Stdio::piped()).stderr(Stdio::piped()).spawn()?;
    let pid = child.id() as i32;
    let (tx, rx) = mpsc::channel();
    let worker = thread::spawn(move || {
        let res = child.wait_with_output();
        let _ = tx.send(res);
    });
    match rx.recv_timeout(timeout) {
        Ok(Ok(output)) => {
            let _ = worker.join();
            Ok(output)
        }
        Ok(Err(err)) => {
            let _ = worker.join();
            Err(err.into())
        }
        Err(_) => {
            unsafe { libc::kill(pid, libc::SIGKILL) };
            let _ = worker.join();
            bail!("ffmpeg 执行超时（{}s）", timeout.as_secs())
        }
    }
}

/// ffmpeg 子进程版的 [`VideoSource`]。
pub struct FfmpegSource {
    program: String,
}

impl FfmpegSource {
    pub fn new(program: impl Into<String>) -> Self {
        Self {
            program: program.into(),
        }
    }

    fn base(&self) -> Command {
        let mut cmd = Command::new(&self.program);
        cmd.stdin(Stdio::null());
        cmd
    }
}

impl VideoSource for FfmpegSource {
    fn probe(&mut self, path: &Path) -> Result<VideoMeta> {
        // 不指定输出文件：ffmpeg 把流信息打到 stderr 后以非 0 退出，
        // 这里要的就是那段文字，所以退出码不看。
        let output = run_with_timeout(
            self.base()
                .args(["-hide_banner", "-nostdin", "-i"])
                .arg(path)
                .stdout(Stdio::null()),
            CMD_TIMEOUT,
        )?;
        let text = String::from_utf8_lossy(&output.stderr).into_owned();

        let mut meta = VideoMeta::default();
        if let Some(caps) = regex::Regex::new(r"Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)")
            .unwrap()
            .captures(&text)
        {
            let hours: f64 = caps[1].parse().unwrap_or(0.);
            let minutes: f64 = caps[2].parse().unwrap_or(0.);
            let seconds: f64 = caps[3].parse().unwrap_or(0.);
            meta.duration = hours * 3600. + minutes * 60. + seconds;
        }
        let size = regex::Regex::new(r"(\d{2,5})x(\d{2,5})").unwrap();
        let fps = regex::Regex::new(r"(\d+(?:\.\d+)?)\s+fps").unwrap();
        // 封面图（attached picture）也是一条 `Video:` 流，取面积最大的那条才是正片。
        for line in text
            .lines()
            .filter(|line| line.contains("Video:") && !line.contains("attached pic"))
        {
            let Some(caps) = size.captures(line) else {
                continue;
            };
            let width: u32 = caps[1].parse().unwrap_or(0);
            let height: u32 = caps[2].parse().unwrap_or(0);
            if width as u64 * height as u64 > meta.width as u64 * meta.height as u64 {
                meta.width = width;
                meta.height = height;
            }
            if let Some(caps) = fps.captures(line) {
                meta.fps = caps[1].parse().unwrap_or(0.);
            }
        }
        meta.has_audio = text.lines().any(|line| line.contains("Audio:"));
        if meta.duration <= 0. || meta.width == 0 || meta.height == 0 {
            bail!("读不出视频信息：{}", tail(&text));
        }
        Ok(meta)
    }

    fn decode(
        &mut self,
        path: &Path,
        start: f64,
        duration: f64,
        cols: u32,
        rows: u32,
        rate: f64,
        sink: &mut dyn FrameSink,
    ) -> Result<()> {
        // `area` 是平均采样：缩小时比默认双线性更接近「这一格的平均颜色」
        let filter = format!("fps={rate:.6},scale={cols}:{rows}:flags=area+accurate_rnd+full_chroma_int");
        let mut child = self
            .base()
            .args(["-hide_banner", "-nostdin", "-v", "error", "-ss"])
            .arg(format!("{start:.3}"))
            .arg("-i")
            .arg(path)
            .arg("-t")
            .arg(format!("{duration:.3}"))
            .args(["-an", "-vf", &filter])
            .args(["-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1"])
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()?;

        let mut stdout = child.stdout.take().expect("stdout piped");
        let mut stderr = child.stderr.take().expect("stderr piped");
        // stderr 必须有人一直读：管道写满时 ffmpeg 会卡住，最后表现成「读帧超时」。
        let drain = thread::spawn(move || {
            let mut text = String::new();
            let _ = stderr.read_to_string(&mut text);
            text
        });
        let mut guard = ChildGuard { child, stderr: Some(drain) };

        // 读帧放到独立线程，主线程按每帧超时接收：既不阻塞 sink，也能在 ffmpeg 卡死时强杀回收。
        let frame_size = (cols * rows * 3) as usize;
        let (tx, rx) = mpsc::sync_channel::<Result<Vec<u8>>>(4);
        let reader = thread::spawn(move || {
            let mut frame = vec![0u8; frame_size];
            loop {
                match stdout.read_exact(&mut frame) {
                    Ok(_) => {
                        if tx.send(Ok(frame.clone())).is_err() {
                            break;
                        }
                    }
                    // 末尾不足一帧的残片直接丢掉：`-t` 截出来的最后一帧本来就可能只写了一半。
                    Err(err) if err.kind() == ErrorKind::UnexpectedEof => break,
                    Err(err) => {
                        let _ = tx.send(Err(err.into()));
                        break;
                    }
                }
            }
        });

        let mut index = 0u64;
        let mut read_error = None;
        loop {
            match rx.recv_timeout(CMD_TIMEOUT) {
                Ok(Ok(frame)) => {
                    if let Err(err) = sink.push(&frame, index as f64 / rate) {
                        read_error = Some(format!("{err:#}"));
                        break;
                    }
                    index += 1;
                }
                Ok(Err(err)) => {
                    read_error = Some(format!("抽帧失败：{err}"));
                    break;
                }
                Err(mpsc::RecvTimeoutError::Timeout) => {
                    read_error = Some(format!("ffmpeg 抽帧超时（{}s）", CMD_TIMEOUT.as_secs()));
                    break;
                }
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
            }
        }
        let _ = reader.join();
        if let Some(msg) = read_error {
            bail!("{msg}");
        }
        let status = guard.child.wait()?;
        let text = guard.stderr.take().map(|h| h.join().unwrap_or_default()).unwrap_or_default();
        if !status.success() || index == 0 {
            bail!("抽帧失败：{}", tail(&text));
        }
        Ok(())
    }

    fn audio(&mut self, path: &Path, start: f64, duration: f64, keep: bool) -> Result<(String, Vec<u8>)> {
        let seconds = format!("{duration:.3}");
        let input = path.display().to_string();

        /// 编码器 → 包里的文件名 → 容器格式。
        const CODECS: [(&str, &str, &str); 2] = [
            ("libmp3lame", "song.mp3", "mp3"),
            ("pcm_s16le", "song.wav", "wav"),
        ];

        // 1) 截取段原声；2) 同长度静音（ffmpeg 的 anullsrc）
        let mut attempts: Vec<(Vec<String>, &'static str, &'static str)> = Vec::new();
        if keep {
            for (codec, file, format) in CODECS {
                let mut args = source_args(start, &input, &seconds);
                args.push("-c:a".into());
                args.push(codec.into());
                args.extend(bitrate(codec));
                args.extend(["-f".into(), format.into(), "pipe:1".into()]);
                attempts.push((args, file, format));
            }
        }
        for (codec, file, format) in CODECS {
            let mut args: Vec<String> = [
                "-hide_banner", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "anullsrc=r=44100:cl=stereo", "-t", &seconds, "-c:a", codec,
            ]
            .iter()
            .map(|it| it.to_string())
            .collect();
            args.extend(bitrate(codec));
            args.extend(["-f".into(), format.into(), "pipe:1".into()]);
            attempts.push((args, file, format));
        }

        for (args, file, format) in attempts {
            if let Ok(mut data) = self.capture(&args) {
                // wav 写到管道时 ffmpeg 回填不了两处长度（头里留 0xFFFFFFFF），这里补上
                if format == "wav" {
                    fix_wav_sizes(&mut data);
                }
                return Ok((file.to_owned(), data));
            }
        }
        // 连静音都编不出来（ffmpeg 被裁过）：自己生成一份等长的 wav，至少谱面能跑
        Ok(("song.wav".to_owned(), silent_wav(duration)))
    }

    fn cover(&mut self, _path: &Path, aspect: f64) -> Result<Option<Vec<u8>>> {
        // 纯白图：噪域之间总有缝，背景色会从缝里透出来，用视频首帧那种花底会让画面发闷。
        let height = ((1280. / aspect.clamp(0.1, 10.)).round() as u32).clamp(2, 4096) & !1;
        let source = format!("color=c=0xFFFFFF:s=1280x{height}:d=1");
        let args = [
            "-hide_banner", "-nostdin", "-v", "error", "-f", "lavfi", "-i", &source,
            "-frames:v", "1", "-f", "image2pipe", "-c:v", "png", "pipe:1",
        ]
        .iter()
        .map(|it| it.to_string())
        .collect::<Vec<_>>();
        Ok(self.capture(&args).ok())
    }
}

impl FfmpegSource {
    /// 跑一趟 ffmpeg，收下它写到 stdout 的全部内容（`pipe:1` 的产物）。
    fn capture(&self, args: &[String]) -> Result<Vec<u8>> {
        let output = run_with_timeout(
            self.base().args(args),
            CMD_TIMEOUT,
        )?;
        if !output.status.success() {
            bail!("{}", tail(&String::from_utf8_lossy(&output.stderr)));
        }
        if output.stdout.is_empty() {
            bail!("ffmpeg 没有输出内容");
        }
        Ok(output.stdout)
    }
}

/// `-ss` 放输入之前是「先定位再解码」，比解码到起点再丢弃快得多。
fn source_args(start: f64, input: &str, seconds: &str) -> Vec<String> {
    [
        "-hide_banner", "-nostdin", "-v", "error", "-ss", &format!("{start:.3}"), "-i", input,
        "-t", seconds, "-vn", "-ac", "2", "-ar", "44100",
    ]
    .iter()
    .map(|it| it.to_string())
    .collect()
}

fn bitrate(codec: &str) -> Vec<String> {
    if codec == "libmp3lame" {
        vec!["-b:a".into(), "192k".into()]
    } else {
        Vec::new()
    }
}

/// 修一下流式写出的 wav：`RIFF` 与 `data` 两处大小写管道时填不回去。
fn fix_wav_sizes(data: &mut [u8]) {
    if data.len() < 12 || &data[0..4] != b"RIFF" || &data[8..12] != b"WAVE" {
        return;
    }
    let length = (data.len() - 8) as u32;
    data[4..8].copy_from_slice(&length.to_le_bytes());
    let mut at = 12;
    while at + 8 <= data.len() {
        let size = u32::from_le_bytes([data[at + 4], data[at + 5], data[at + 6], data[at + 7]]) as usize;
        let next = at + 8 + size + (size & 1);
        if &data[at..at + 4] == b"data" {
            let length = (data.len() - at - 8) as u32;
            data[at + 4..at + 8].copy_from_slice(&length.to_le_bytes());
            return;
        }
        at = next;
    }
}

/// 44.1kHz / 立体声 / 16bit 的等长静音 wav。
fn silent_wav(duration: f64) -> Vec<u8> {
    let frames = (duration.max(0.) * 44_100.) as u32;
    let data_len = frames * 4; // 2 声道 × 2 字节
    let mut out = Vec::with_capacity(44 + data_len as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data_len).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes()); // fmt 块长度
    out.extend_from_slice(&1u16.to_le_bytes()); // PCM
    out.extend_from_slice(&2u16.to_le_bytes()); // 声道
    out.extend_from_slice(&44_100u32.to_le_bytes());
    out.extend_from_slice(&(44_100u32 * 4).to_le_bytes()); // 字节率
    out.extend_from_slice(&4u16.to_le_bytes()); // 块对齐
    out.extend_from_slice(&16u16.to_le_bytes()); // 位深
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_len.to_le_bytes());
    out.resize(44 + data_len as usize, 0);
    out
}

/// 报错时只留最后几行：ffmpeg 的 stderr 前面全是无害的横幅与警告。
fn tail(text: &str) -> String {
    let lines: Vec<&str> = text.lines().filter(|it| !it.trim().is_empty()).collect();
    let from = lines.len().saturating_sub(3);
    lines[from..].join(" | ")
}
