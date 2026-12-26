//! 离线视频导出：离屏 FBO 逐帧渲染 + glReadPixels + RGBA→NV12 + JNI 回调。
//!
//! **多线程管线**：GL 线程只做「渲染 → glReadPixels → 投递」，颜色转换 + JNI
//! 回调交给后台工作线程；转换内部再按 2 行块拆到多核并行。三段流水线重叠，
//! 导出吞吐显著提升。
//!
//! 输出格式是 **NV12**（Y 平面 + 交错的 UV），不是 I420：Android 的 MediaCodec
//! 配 `COLOR_FormatYUV420Flexible` 之后绝大多数编码器要的就是半平面布局，
//! 直接给交错数据，Kotlin 那边就能整行 `put` 进输入 Image，省掉一次逐像素重排。
//!
//! 坐标系：glReadPixels 的原点在左下角，视频要左上角 → 逐行翻转在转换里顺手做掉。

use crate::to_jstring_with;
use std::os::raw::c_void;
use std::sync::mpsc;
use std::thread;

use macroquad::texture::{render_target, RenderTarget};
use miniquad::gl::*;

// ─────────────────────────── 管线结构 ───────────────────────────

/// 送进转换线程的一帧任务。
struct ConvertJob {
    rgba: Vec<u8>,
    frame: u32,
    total: u32,
    width: u32,
    height: u32,
}

/// 一次导出的全部参数。生命周期覆盖整段视频。
pub struct ExportState {
    pub width: u32,
    pub height: u32,
    pub fps: f64,
    pub total_frames: u32,
    /// 当前帧号（0-based）。
    pub frame: u32,
    /// 离屏渲染目标，分辨率 = `width × height`。
    pub target: RenderTarget,
    /// 当前帧的 RGBA 读回缓冲（`width * height * 4` 字节）。
    rgba_buf: Vec<u8>,
    /// 投递转换任务的通道（有界，满时阻塞形成背压）。
    job_tx: Option<mpsc::SyncSender<ConvertJob>>,
    /// 转换线程归还的空 RGBA 缓冲池：1080p 一帧 8MB，每帧新建会把吞吐吃掉一大半。
    buf_rx: mpsc::Receiver<Vec<u8>>,
    /// 转换线程句柄，`finish` 时 join。
    worker: Option<thread::JoinHandle<()>>,
}

impl ExportState {
    pub fn new(width: u32, height: u32, fps: f64, total_frames: u32) -> Self {
        // 宽高对齐到偶数：I420 的色度平面是半分辨率，奇数尺寸要向下取整。
        let width = width & !1;
        let height = height & !1;
        let target = render_target(width, height);
        let rgba_len = (width * height * 4) as usize;

        // 启动转换工作线程：接收 RGBA → 转 I420 → JNI 回调。
        let (job_tx, job_rx) = mpsc::sync_channel::<ConvertJob>(4);
        let (buf_tx, buf_rx) = mpsc::sync_channel::<Vec<u8>>(4);
        let (w, h) = (width, height);
        let worker = thread::Builder::new()
            .name("dpr-export-convert".into())
            .spawn(move || {
                // 本线程每帧都会 attach JNI；退出时由 RAII guard detach，
                // 避免反复导出累积线程 / ART 报 native thread exited without detaching（R08）。
                let _detach = JniDetachGuard;
                // NV12 输出缓冲只分配一次，整段导出复用。
                let yuv_len = (w * h * 3 / 2) as usize;
                let mut yuv = vec![0u8; yuv_len];
                // 分段耗时统计：导出慢的时候先看这行，能分清是「转换」吃掉了
                // CPU，还是「JNI + 硬件编码」把线程堵住了。
                let (mut conv_ms, mut enc_ms, mut stat) = (0f64, 0f64, 0u32);
                while let Ok(job) = job_rx.recv() {
                    let ConvertJob { rgba, frame, total, width, height } = job;
                    let t0 = std::time::Instant::now();
                    rgba_to_nv12_flipped_parallel(&rgba, &mut yuv, width, height);
                    let t1 = std::time::Instant::now();
                    export_frame_to_java(&yuv, frame, total);
                    let t2 = std::time::Instant::now();
                    conv_ms += t1.duration_since(t0).as_secs_f64() * 1000.;
                    enc_ms += t2.duration_since(t1).as_secs_f64() * 1000.;
                    stat += 1;
                    if stat % 120 == 0 {
                        crate::log_error(&format!(
                            "export worker: convert {:.1}ms | jni+encode {:.1}ms (per frame)",
                            conv_ms / 120.,
                            enc_ms / 120.
                        ));
                        conv_ms = 0.;
                        enc_ms = 0.;
                    }
                    // 缓冲归还给 GL 线程循环使用，避免每帧 8MB 的分配/释放。
                    // 必须用 try_send：导出结束时 GL 线程不再取缓冲，容量满时阻塞会
                    // 让工作线程卡在 send 上，finish() 的 join 就永远等不到返回。
                    let _ = buf_tx.try_send(rgba);
                }
            })
            .expect("spawn export convert thread");

        Self {
            width,
            height,
            fps,
            total_frames,
            frame: 0,
            target,
            rgba_buf: vec![0u8; rgba_len],
            job_tx: Some(job_tx),
            buf_rx,
            worker: Some(worker),
        }
    }

    /// 当前帧的谱面时间（秒）。
    pub fn frame_time(&self) -> f64 {
        self.frame as f64 / self.fps.max(1.0)
    }

    /// 渲染结果读回 RGBA，投给转换线程。返回 `true` 表示还有下一帧。
    pub fn capture_frame(&mut self) -> bool {
        let (w, h) = (self.width as i32, self.height as i32);
        unsafe {
            // 绑定离屏 FBO 的颜色附件作为读取源。
            let fbo = internal_id(self.target);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, self.rgba_buf.as_mut_ptr() as *mut c_void);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
        // 优先复用转换线程归还的缓冲；没有现成的才分配新的。
        let mut recycled = self.buf_rx.try_recv().unwrap_or_else(|_| {
            vec![0u8; (self.width * self.height * 4) as usize]
        });
        std::mem::swap(&mut self.rgba_buf, &mut recycled);
        let rgba = recycled;
        if let Some(tx) = &self.job_tx {
            let _ = tx.send(ConvertJob {
                rgba,
                frame: self.frame,
                total: self.total_frames,
                width: self.width,
                height: self.height,
            });
        }
        self.frame += 1;
        self.frame < self.total_frames
    }

    /// 等转换线程把队列里所有帧处理完（导出结束 / 取消时调用）。
    pub fn finish(&mut self) {
        self.job_tx = None; // 关闭通道 → worker 的 recv 返回 Err → 自然退出
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
    }
}

impl Drop for ExportState {
    fn drop(&mut self) {
        self.finish();
    }
}

/// 把交错 f32 立体声采样写成 16-bit PCM 的 wav（导出时的打击音轨）。
///
/// 走 16-bit 而不是 f32：一条 4 分钟的片子 f32 单声道要 ~90MB，手机上没必要 ——
/// 打击音本身是短促的采样，16-bit 完全够。文件直接交给 ffmpeg 混音（见 `AudioMux`）。
pub fn write_pcm16_wav(path: &str, samples: &[f32], sample_rate: u32) -> std::io::Result<()> {
    use std::io::Write;
    let mut f = std::io::BufWriter::new(std::fs::File::create(path)?);
    let channels: u16 = 2;
    let bits: u16 = 16;
    let data_len = (samples.len() * 2) as u32;
    f.write_all(b"RIFF")?;
    f.write_all(&(36 + data_len).to_le_bytes())?;
    f.write_all(b"WAVEfmt ")?;
    f.write_all(&16u32.to_le_bytes())?; // fmt 块长度
    f.write_all(&1u16.to_le_bytes())?; // PCM
    f.write_all(&channels.to_le_bytes())?;
    f.write_all(&sample_rate.to_le_bytes())?;
    f.write_all(&(sample_rate * channels as u32 * (bits as u32 / 8)).to_le_bytes())?; // 字节率
    f.write_all(&(channels * bits / 8).to_le_bytes())?; // 块对齐
    f.write_all(&bits.to_le_bytes())?;
    f.write_all(b"data")?;
    f.write_all(&data_len.to_le_bytes())?;
    let mut buf: Vec<u8> = Vec::with_capacity(8192);
    for s in samples {
        let v = (s.clamp(-1., 1.) * 32767.) as i16;
        buf.extend_from_slice(&v.to_le_bytes());
        if buf.len() >= 8192 {
            f.write_all(&buf)?;
            buf.clear();
        }
    }
    f.write_all(&buf)?;
    f.flush()
}

/// 拿到 RenderTarget 底层 FBO 的 GL id。
fn internal_id(target: RenderTarget) -> GLuint {
    target.render_pass.gl_internal_id(unsafe { macroquad::window::get_internal_gl() }.quad_context)
}

// ─────────────────────────── 颜色转换（并行） ───────────────────────────

/// 一行 RGBA → 一行 Y（BT.601 全范围）的标量实现。
///
/// 定点写法 `(77R + 150G + 29B + 128) >> 8`：三项之和最大 `255 × 256 = 65280`，
/// 加 128 仍然塞得进 u16，所以整条链能在 u16 里跑完，不用转 f32；
/// 和浮点 `round(0.299R + 0.587G + 0.114B)` 的差最多 1 个色阶。
///
/// aarch64 上它同时是 NEON 版本的对照实现（见 [`check_neon`]）。
#[inline]
unsafe fn y_row_scalar(src: *const u8, dst: *mut u8, w: usize) {
    for col in 0..w {
        let p = src.add(col * 4);
        let (r, g, b) = (*p as u32, *p.add(1) as u32, *p.add(2) as u32);
        *dst.add(col) = ((77 * r + 150 * g + 29 * b + 128) >> 8) as u8;
    }
}

/// NEON 可用性：0 = 还没验过，1 = 通过（走 NEON），2 = 不一致（永久退回标量）。
#[cfg(target_arch = "aarch64")]
static NEON_OK: std::sync::atomic::AtomicU8 = std::sync::atomic::AtomicU8::new(0);

#[cfg(target_arch = "aarch64")]
#[inline]
unsafe fn y_row(src: *const u8, dst: *mut u8, w: usize) {
    let mut state = NEON_OK.load(std::sync::atomic::Ordering::Relaxed);
    if state == 0 {
        state = check_neon();
    }
    if state == 1 {
        neon::y_row(src, dst, w);
    } else {
        y_row_scalar(src, dst, w);
    }
}

#[cfg(not(target_arch = "aarch64"))]
#[inline]
unsafe fn y_row(src: *const u8, dst: *mut u8, w: usize) {
    y_row_scalar(src, dst, w);
}

/// 第一次用 NEON 之前，拿 16 个像素和标量实现逐字节对一遍。
///
/// 指令语义（`vld4q_u8` 的解交错顺序、`vget_low/high` 与 `vcombine` 的配对）
/// 一旦理解错，成片会是整体变色 / 像素错行 —— 而这种错很难靠读代码发现。
/// 自检只要几微秒，换来的是「最差也只是慢，不会出一片绿」。
#[cfg(target_arch = "aarch64")]
fn check_neon() -> u8 {
    use std::sync::atomic::Ordering;
    let mut src = [0u8; 16 * 4];
    for i in 0..16usize {
        src[i * 4] = (i * 17) as u8;
        src[i * 4 + 1] = (255 - i * 13) as u8;
        src[i * 4 + 2] = (i * 7 + 9) as u8;
        src[i * 4 + 3] = 255;
    }
    let mut simd = [0u8; 16];
    let mut scalar = [0u8; 16];
    unsafe {
        neon::y_row(src.as_ptr(), simd.as_mut_ptr(), 16);
        y_row_scalar(src.as_ptr(), scalar.as_mut_ptr(), 16);
    }
    let ok = simd == scalar;
    NEON_OK.store(if ok { 1 } else { 2 }, Ordering::Relaxed);
    if !ok {
        crate::log_error(&format!(
            "NEON y_row self-check FAILED (simd={simd:?} scalar={scalar:?})，本次导出退回标量转换"
        ));
    }
    if ok {
        1
    } else {
        2
    }
}

#[cfg(target_arch = "aarch64")]
mod neon {
    use core::arch::aarch64::*;

    /// 8 个像素的 Y（u16 中间值，还没右移）。
    #[inline]
    unsafe fn eight(r: uint8x8_t, g: uint8x8_t, b: uint8x8_t, bias: uint16x8_t) -> uint16x8_t {
        let acc = vaddq_u16(
            vaddq_u16(vmulq_n_u16(vmovl_u8(r), 77), vmulq_n_u16(vmovl_u8(g), 150)),
            vaddq_u16(vmulq_n_u16(vmovl_u8(b), 29), bias),
        );
        vshrq_n_u16::<8>(acc)
    }

    pub unsafe fn y_row(src: *const u8, dst: *mut u8, w: usize) {
        let bias = vdupq_n_u16(128);
        let mut col = 0usize;
        // 一次 16 像素：`vld4q_u8` 把 64 字节直接拆成 R/G/B/A 四个 u8x16。
        while col + 16 <= w {
            let px = vld4q_u8(src.add(col * 4));
            let lo = eight(vget_low_u8(px.0), vget_low_u8(px.1), vget_low_u8(px.2), bias);
            let hi = eight(vget_high_u8(px.0), vget_high_u8(px.1), vget_high_u8(px.2), bias);
            vst1q_u8(dst.add(col), vcombine_u8(vmovn_u16(lo), vmovn_u16(hi)));
            col += 16;
        }
        while col < w {
            let p = src.add(col * 4);
            let (r, g, b) = (*p as u32, *p.add(1) as u32, *p.add(2) as u32);
            *dst.add(col) = ((77 * r + 150 * g + 29 * b + 128) >> 8) as u8;
            col += 1;
        }
    }
}

/// RGBA（GL 读回，行序自下而上）→ NV12（行序自上而下），按 2 行块多核并行。
///
/// NV12 布局：Y 平面 `w*h` 字节，后面是交错的色度 `U,V,U,V…`（`w*h/2` 字节）。
/// 色度 2×2 下采样取均值，转换公式用 BT.601 全范围。
///
/// 内层按 **2×2 块**处理：四个像素的 16 字节只读一次，同时算出 4 个 Y 和 1 对 UV。
/// 旧写法是「每个像素算 Y，再在偶数行列上把 4 个像素重读一遍算色度」——
/// 等于每个像素读两遍、Y 算两遍，1080p 一帧多干一半的活。
fn rgba_to_nv12_flipped_parallel(rgba: &[u8], yuv: &mut [u8], w: u32, h: u32) {
    let (w, h) = (w as usize, h as usize);
    let y_size = w * h;

    let num_threads = thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4)
        .min(8)
        .max(1);
    // 按 2 行一组分块，保证 2×2 色度块不跨线程。
    let total_pairs = h / 2;
    let pairs_per_thread = (total_pairs + num_threads - 1) / num_threads;
    let rows_per_chunk = (pairs_per_thread * 2).max(2);

    // 各线程写入的行范围不重叠：Y 平面按行独立，色度按 2 行块独立。
    // 用 usize 传指针地址绕开 `*const u8: !Send` 的限制。
    let rgba_addr = rgba.as_ptr() as usize;
    let yuv_addr = yuv.as_mut_ptr() as usize;

    // 复用 rayon 全局线程池；原先每帧 thread::scope + spawn 最多 8 条 OS 线程（R22）。
    rayon::scope(|s| {
        for chunk_start in (0..h).step_by(rows_per_chunk) {
            let chunk_end = (chunk_start + rows_per_chunk).min(h);
            s.spawn(move |_| {
                let rgba = rgba_addr as *const u8;
                let yuv = yuv_addr as *mut u8;
                // 一块两块地处理（色度块跨这两行）
                let mut row = chunk_start;
                while row + 1 < chunk_end {
                    // GL 读回的第 0 行是画面最底行 → 翻转成视频的顶行优先。
                    let src0 = (h - 1 - row) * w * 4;
                    let src1 = (h - 2 - row) * w * 4;
                    let dst0 = row * w;
                    let dst1 = (row + 1) * w;
                    // 先把这两行的 Y 整行算完（aarch64 上是 NEON，一次 16 像素）。
                    // 亮度占全部像素，是这趟转换最重的一段；单独成一行还能顺序写，
                    // 比和色度挤在同一个 2×2 循环里更 cache 友好。色度用量化前的浮点 Y
                    // 参与计算，避免 8-bit 回读误差。
                    unsafe {
                        y_row(rgba.add(src0), yuv.add(dst0), w);
                        y_row(rgba.add(src1), yuv.add(dst1), w);
                    }
                    let uv_base = y_size + (row / 2) * w;

                    for col in (0..w).step_by(2) {
                        // 四个像素：上排两个、下排两个（源里是相邻两行同一列区间）
                        let p00 = src0 + col * 4;
                        let p01 = p00 + 4;
                        let p10 = src1 + col * 4;
                        let p11 = p10 + 4;

                        // 色度用量化前的浮点 Y（与 y_row 同一系数），避免从 8-bit Y 平面回读
                        // 带来的暗部 / 高饱和边缘色度误差（R31）。
                        let yf = |p: usize| unsafe {
                            (77.0 * *rgba.add(p) as f32
                                + 150.0 * *rgba.add(p + 1) as f32
                                + 29.0 * *rgba.add(p + 2) as f32
                                + 128.0) / 256.0
                        };
                        let (r00, r01, r10, r11) = unsafe {
                            (
                                *rgba.add(p00) as f32,
                                *rgba.add(p01) as f32,
                                *rgba.add(p10) as f32,
                                *rgba.add(p11) as f32,
                            )
                        };
                        let (b00, b01, b10, b11) = unsafe {
                            (
                                *rgba.add(p00 + 2) as f32,
                                *rgba.add(p01 + 2) as f32,
                                *rgba.add(p10 + 2) as f32,
                                *rgba.add(p11 + 2) as f32,
                            )
                        };
                        let (y00, y01, y10, y11) = (yf(p00), yf(p01), yf(p10), yf(p11));

                        // 2×2 下采样取均值，BT.601 全范围（和原来的公式同一个常数）
                        let u = ((b00 - y00) + (b01 - y01) + (b10 - y10) + (b11 - y11))
                            * (0.564 / 4.)
                            + 128.;
                        let v = ((r00 - y00) + (r01 - y01) + (r10 - y10) + (r11 - y11))
                            * (0.713 / 4.)
                            + 128.;
                        let uv_col = col; // 交错：U 在 col、V 在 col+1
                        unsafe {
                            *yuv.add(uv_base + uv_col) = u.round().clamp(0., 255.) as u8;
                            *yuv.add(uv_base + uv_col + 1) = v.round().clamp(0., 255.) as u8;
                        }
                    }
                    row += 2;
                }
            });
        }
    });
}

// ─────────────────────────── JNI 回调 ───────────────────────────

/// 导出转换线程退出时 detach 当前线程，配对每次 `attach_jni_env()`。
struct JniDetachGuard;

impl Drop for JniDetachGuard {
    fn drop(&mut self) {
        unsafe {
            let vm = ndk_context::android_context().vm() as *mut ndk_sys::JavaVM;
            if !vm.is_null() {
                if let Some(detach) = (**vm).DetachCurrentThread {
                    detach(vm);
                }
            }
        }
    }
}

/// 一次导出的帧数据送到 Kotlin：`onExportFrame(byte[] yuv, int frame, int total)`。
fn export_frame_to_java(yuv: &[u8], frame: u32, total: u32) {
    unsafe {
        let env = miniquad::native::attach_jni_env();
        if env.is_null() {
            return;
        }
        let ctx = ndk_context::android_context().context();
        if ctx.is_null() {
            return;
        }
        let class = ((**env).GetObjectClass.unwrap())(env, ctx as jobject);
        if class.is_null() {
            return;
        }
        let mid = ((**env).GetMethodID.unwrap())(
            env,
            class,
            b"onExportFrame\0".as_ptr() as _,
            b"([BII)V\0".as_ptr() as _,
        );
        if mid.is_null() {
            ((**env).DeleteLocalRef.unwrap())(env, class);
            return;
        }
        let len = yuv.len() as i32;
        let arr = ((**env).NewByteArray.unwrap())(env, len);
        if arr.is_null() {
            ((**env).DeleteLocalRef.unwrap())(env, class);
            return;
        }
        ((**env).SetByteArrayRegion.unwrap())(env, arr, 0, len, yuv.as_ptr() as _);
        ((**env).CallVoidMethod.unwrap())(env, ctx as jobject, mid, arr, frame as jint, total as jint);
        ((**env).DeleteLocalRef.unwrap())(env, arr as jobject);
        ((**env).DeleteLocalRef.unwrap())(env, class);
    }
}

/// 导出结束 / 出错 → `onExportDone(String reason)`，reason 为空串表示正常完成。
pub fn export_done_to_java(reason: &str) {
    unsafe {
        let env = miniquad::native::attach_jni_env();
        if env.is_null() {
            return;
        }
        let ctx = ndk_context::android_context().context();
        if ctx.is_null() {
            return;
        }
        let class = ((**env).GetObjectClass.unwrap())(env, ctx as jobject);
        if class.is_null() {
            return;
        }
        let mid = ((**env).GetMethodID.unwrap())(
            env,
            class,
            b"onExportDone\0".as_ptr() as _,
            b"(Ljava/lang/String;)V\0".as_ptr() as _,
        );
        if mid.is_null() {
            ((**env).DeleteLocalRef.unwrap())(env, class);
            return;
        }
        let s = to_jstring_with(env, reason);
        ((**env).CallVoidMethod.unwrap())(env, ctx as jobject, mid, s);
        ((**env).DeleteLocalRef.unwrap())(env, s as jobject);
        ((**env).DeleteLocalRef.unwrap())(env, class);
    }
}

use ndk_sys::{jint, jobject};
