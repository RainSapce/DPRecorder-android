//! 离线视频导出：离屏 FBO 逐帧渲染 + glReadPixels + RGBA→I420 + JNI 回调。
//!
//! **多线程管线**：GL 线程只做「渲染 → glReadPixels → 投递」，颜色转换 + JNI
//! 回调交给后台工作线程；转换内部再按 2 行块拆到多核并行。三段流水线重叠，
//! 导出吞吐显著提升。
//!
//! 坐标系：glReadPixels 的原点在左下角，视频要左上角 → 逐行翻转在 `rgba_to_i420`
//! 里顺手做掉，不额外占一趟缓冲。

use std::ffi::CString;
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
                // I420 输出缓冲只分配一次，整段导出复用。
                let yuv_len = (w * h * 3 / 2) as usize;
                let mut yuv = vec![0u8; yuv_len];
                while let Ok(job) = job_rx.recv() {
                    let ConvertJob { rgba, frame, total, width, height } = job;
                    rgba_to_i420_flipped_parallel(&rgba, &mut yuv, width, height);
                    export_frame_to_java(&yuv, frame, total);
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

/// 拿到 RenderTarget 底层 FBO 的 GL id。
fn internal_id(target: RenderTarget) -> GLuint {
    target.render_pass.gl_internal_id(unsafe { macroquad::window::get_internal_gl() }.quad_context)
}

// ─────────────────────────── 颜色转换（并行） ───────────────────────────

/// RGBA（GL 读回，行序自下而上）→ I420（行序自上而下），按 2 行块多核并行。
///
/// I420 布局：Y 平面 `w*h` 字节、U 平面 `w/2*h/2` 字节、V 平面 `w/2*h/2` 字节。
/// 色度 2×2 下采样：每 2×2 块取 U/V 均值。转换公式用 BT.601 全范围。
/// 按 2 行一组分块保证色度块不跨线程。
fn rgba_to_i420_flipped_parallel(rgba: &[u8], yuv: &mut [u8], w: u32, h: u32) {
    let (w, h) = (w as usize, h as usize);
    let y_size = w * h;
    let uv_w = w / 2;
    let uv_h = h / 2;
    let u_off = y_size;
    let v_off = y_size + uv_w * uv_h;

    let num_threads = thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4)
        .min(8)
        .max(1);
    // 按 2 行一组分块，保证 2×2 色度块不跨线程。
    let total_pairs = (h + 1) / 2;
    let pairs_per_thread = (total_pairs + num_threads - 1) / num_threads;
    let rows_per_chunk = pairs_per_thread * 2;

    // 各线程写入的行范围不重叠：Y 平面按行独立，UV 平面按 2 行块独立。
    // 用 usize 传指针地址绕开 `*const u8: !Send` 的限制。
    let rgba_addr = rgba.as_ptr() as usize;
    let yuv_addr = yuv.as_mut_ptr() as usize;

    thread::scope(|s| {
        for chunk_start in (0..h).step_by(rows_per_chunk) {
            let chunk_end = (chunk_start + rows_per_chunk).min(h);
            s.spawn(move || {
                let rgba = rgba_addr as *const u8;
                let yuv = yuv_addr as *mut u8;
                for row in chunk_start..chunk_end {
                    // GL 读回的第 0 行是画面最底行 → 翻转成视频的顶行优先。
                    let src_row = h - 1 - row;
                    let src_base = src_row * w * 4;
                    let dst_base = row * w;

                    for col in 0..w {
                        let si = src_base + col * 4;
                        let r = unsafe { *rgba.add(si) } as f32;
                        let g = unsafe { *rgba.add(si + 1) } as f32;
                        let b = unsafe { *rgba.add(si + 2) } as f32;

                        // BT.601 全范围
                        let y = 0.299 * r + 0.587 * g + 0.114 * b;
                        unsafe { *yuv.add(dst_base + col) = y.round().clamp(0., 255.) as u8 };

                        // 色度只在偶数行列采样（2×2 块的左上角），块内求均值。
                        if row % 2 == 0 && col % 2 == 0 {
                            let (mut u_sum, mut v_sum) = (0f32, 0f32);
                            for dy in 0..2 {
                                for dx in 0..2 {
                                    let rr = row + dy;
                                    let cc = col + dx;
                                    if rr >= h || cc >= w {
                                        continue;
                                    }
                                    let si2 = (h - 1 - rr) * w * 4 + cc * 4;
                                    let r2 = unsafe { *rgba.add(si2) } as f32;
                                    let g2 = unsafe { *rgba.add(si2 + 1) } as f32;
                                    let b2 = unsafe { *rgba.add(si2 + 2) } as f32;
                                    let y2 = 0.299 * r2 + 0.587 * g2 + 0.114 * b2;
                                    u_sum += (b2 - y2) * 0.564 + 128.;
                                    v_sum += (r2 - y2) * 0.713 + 128.;
                                }
                            }
                            let uv_row = row / 2;
                            let uv_col = col / 2;
                            let ui = u_off + uv_row * uv_w + uv_col;
                            let vi = v_off + uv_row * uv_w + uv_col;
                            unsafe {
                                *yuv.add(ui) = (u_sum / 4.).round().clamp(0., 255.) as u8;
                                *yuv.add(vi) = (v_sum / 4.).round().clamp(0., 255.) as u8;
                            }
                        }
                    }
                }
            });
        }
    });
}

// ─────────────────────────── JNI 回调 ───────────────────────────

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
        let Ok(cstr) = CString::new(reason) else { return };
        let s = ((**env).NewStringUTF.unwrap())(env, cstr.as_ptr());
        ((**env).CallVoidMethod.unwrap())(env, ctx as jobject, mid, s);
        ((**env).DeleteLocalRef.unwrap())(env, s as jobject);
        ((**env).DeleteLocalRef.unwrap())(env, class);
    }
}

use ndk_sys::{jint, jobject};
