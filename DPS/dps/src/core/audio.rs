//! 音频解封装。
//!
//! 原实现走 libavformat + libswresample（`prpr-avc::demux_audio`），把任意容器解成
//! 48kHz 立体声 float 帧。这里换成纯 Rust 的 symphonia：
//!
//! - `sasa::AudioClip::decode` 内部就是 symphonia 的 probe + decode，输出 `Frame(f32, f32)`，
//!   正是播放层要的数据结构；
//! - codec 覆盖由各个依赖声明的 feature 求并集决定，`dps` 自己已经打开了
//!   flac / mp3 / ogg / vorbis / wav / pcm，`sasa` 打开了 mp3 / aac，合起来就是谱面里会出现的全部格式；
//! - 采样率**不再统一重采样到 48k**：`AudioClip::from_raw` 带着原采样率交给 sasa，
//!   播放时由音频后端按设备采样率重采样，少一次离线转换（长曲目能省几百毫秒加载时间）。
//!
//! 换掉之后 `dps` 与 libav* 之间只剩视频解码这一条边，`video` feature 关掉就能完全不链 FFmpeg。

use anyhow::Result;
use sasa::AudioClip;

/// 把音频文件解成可直接播放的 `AudioClip`。
///
/// 没有音频轨（比如纯视频容器）时返回 `Ok(None)`——与原来的 libav 版本行为一致。
pub fn demux_audio(file: impl AsRef<str>) -> Result<Option<AudioClip>> {
    let path = file.as_ref();
    let data = std::fs::read(path)?;
    if data.is_empty() {
        return Ok(None);
    }
    let (frames, sample_rate) = AudioClip::decode(data)?;
    if frames.is_empty() {
        return Ok(None);
    }
    Ok(Some(AudioClip::from_raw(frames, sample_rate)))
}
