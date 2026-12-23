//! DPE 的工具能力。
//!
//! 这里放从桌面端 `DPR/src-tauri/src/dpe/` 搬过来的模块。`malody` / `noise_player` 是纯逻辑，
//! 只依赖 `dps::fs`、`anyhow`、`serde`，两端共用同一份实现 —— 转换规则逐字相同，不会出现
//! 「手机上转出来和电脑上不一样」。
//!
//! 视频抽帧这一层是平台相关的，抽象成 [`noise_player::VideoSource`] 之后：
//! * 桌面端直接用 ffmpeg 子进程；
//! * Android 也用 ffmpeg 子进程（[`ffmpeg_source`]），只是可执行文件从 APK 里解出来 ——
//!   这也是 `targetSdk` 停在 28 的原因（29 起禁止 exec 应用私有目录里的文件）。
pub(crate) mod berry;
pub(crate) mod ffmpeg_source;
pub(crate) mod jni;
pub(crate) mod malody;
pub(crate) mod noise_player;
pub(crate) mod pjsk;
pub(crate) mod riztime_merge;
pub(crate) mod score_calc;
