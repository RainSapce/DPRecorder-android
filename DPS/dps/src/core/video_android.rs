//! 视频解码的 Android 实现：把 `com.daogemm.dpr.engine.VideoDecoder`（MediaCodec）包成
//! 引擎侧的 [`VideoSource`]。
//!
//! 这一层只做三件事：创建 / 销毁 Java 对象、把「第几微秒」传下去、把返回的 I420
//! 字节数组按平面切出来交给调用方。解码本身全在 Kotlin 侧 —— Android 构建里已经
//! 没有 FFmpeg 了。
//!
//! 线程：只会被渲染线程调用（`Main::update` → `GameScene::update` → `Video::update`），
//! 所以 `attach_jni_env` 拿到的是同一条已 attach 的线程。
//!
//! 这里刻意避开变参 JNI 函数（`NewObject` / `CallObjectMethod`），统一用带 `jvalue`
//! 数组的 `*A` 版本 —— C 变参在 Rust 里跨平台传递时最容易出问题，而 `*A` 版本参数固定。

use super::video::VideoSource;
use anyhow::{anyhow, Result};
use ndk_sys::{jbyte, jbyteArray, jclass, jmethodID, jobject, jstring, jvalue, JNIEnv};
use std::{
    ffi::{c_void, CString},
    sync::atomic::{AtomicPtr, Ordering},
};

/// `VideoDecoder` 的全局类引用。由 Kotlin 启动时通过
/// `Java_com_daogemm_dpr_engine_NativeEngine_cacheVideoClass` 交进来 ——
/// 原生线程上 `FindClass` 用的是 bootstrap classloader，找不到应用自己的类。
static DECODER_CLASS: AtomicPtr<c_void> = AtomicPtr::new(std::ptr::null_mut());

pub fn cache_class(class: jclass) {
    DECODER_CLASS.store(class as *mut c_void, Ordering::SeqCst);
}

fn class() -> Result<jclass> {
    let p = DECODER_CLASS.load(Ordering::SeqCst);
    if p.is_null() {
        Err(anyhow!("VideoDecoder 类还没交给 native（缺 cacheVideoClass）"))
    } else {
        Ok(p as jclass)
    }
}

unsafe fn env() -> *mut JNIEnv {
    miniquad::native::attach_jni_env()
}

/// 取一个 JNI 函数指针；缺失时返回 `None`（正常 JVM 不会缺，兜底防段错误）。
macro_rules! jf {
    ($env:expr, $field:ident) => {
        (**$env).$field
    };
}

pub struct AndroidVideo {
    jobj: jobject,
    next_frame: jmethodID,
    close: jmethodID,
    get_last_pts: jmethodID,
    width: u32,
    height: u32,
    duration: f64,
}

// 句柄只在渲染线程用；`Send` 只是满足 `VideoSource: Send` 的约束
// （`GameScene` 持有它，但 `GameScene` 本身不会跨线程移动）。
unsafe impl Send for AndroidVideo {}

impl AndroidVideo {
    pub fn open(path: &str) -> Result<Self> {
        unsafe {
            let env = env();
            if env.is_null() {
                return Err(anyhow!("JNI 环境未就绪"));
            }
            let cls = class()?;

            let get_method = jf!(env, GetMethodID).ok_or_else(|| anyhow!("GetMethodID 缺失"))?;
            let new_string = jf!(env, NewStringUTF).ok_or_else(|| anyhow!("NewStringUTF 缺失"))?;
            let new_object = jf!(env, NewObjectA).ok_or_else(|| anyhow!("NewObjectA 缺失"))?;
            let call_int = jf!(env, CallIntMethodA).ok_or_else(|| anyhow!("CallIntMethodA 缺失"))?;
            let call_long = jf!(env, CallLongMethodA).ok_or_else(|| anyhow!("CallLongMethodA 缺失"))?;
            let delete_local = jf!(env, DeleteLocalRef).ok_or_else(|| anyhow!("DeleteLocalRef 缺失"))?;

            let ctor = get_method(env, cls, b"<init>\0".as_ptr() as _, b"(Ljava/lang/String;)V\0".as_ptr() as _);
            if ctor.is_null() {
                return Err(anyhow!("VideoDecoder 没有 (String) 构造器"));
            }

            let cpath = CString::new(path)?;
            let jpath = new_string(env, cpath.as_ptr()) as jstring;
            let mut args: [jvalue; 1] = std::mem::zeroed();
            args[0].l = jpath as jobject;
            let obj = new_object(env, cls, ctor, args.as_ptr()) as jobject;
            delete_local(env, jpath as jobject);
            if obj.is_null() {
                return Err(anyhow!("创建 VideoDecoder 失败：{path}"));
            }

            let mid = |name: &[u8], sig: &[u8]| -> jmethodID { get_method(env, cls, name.as_ptr() as _, sig.as_ptr() as _) };
            let get_width = mid(b"getWidth\0", b"()I\0");
            let get_height = mid(b"getHeight\0", b"()I\0");
            let get_duration = mid(b"getDurationUs\0", b"()J\0");
            let next_frame = mid(b"nextFrame\0", b"(J)[B\0");
            let close = mid(b"close\0", b"()V\0");
            let get_last_pts = mid(b"getLastPts\0", b"()J\0");

            let no_args: [jvalue; 0] = [];
            let width = call_int(env, obj, get_width, no_args.as_ptr()) as u32;
            let height = call_int(env, obj, get_height, no_args.as_ptr()) as u32;
            let duration_us = call_long(env, obj, get_duration, no_args.as_ptr());

            if width == 0 || height == 0 || next_frame.is_null() || next_frame as usize == 0 {
                if let Some(call_void) = jf!(env, CallVoidMethodA) {
                    let empty: [jvalue; 0] = [];
                    call_void(env, obj, close, empty.as_ptr());
                }
                delete_local(env, obj);
                return Err(anyhow!("视频尺寸为 0 或 nextFrame 缺失：{path}"));
            }

            // 之后一直要用，转成全局引用。
            let global = jf!(env, NewGlobalRef).ok_or_else(|| anyhow!("NewGlobalRef 缺失"))?(env, obj);
            delete_local(env, obj);

            Ok(Self {
                jobj: global,
                next_frame,
                close,
                get_last_pts,
                width,
                height,
                duration: duration_us as f64 / 1e6,
            })
        }
    }
}

impl VideoSource for AndroidVideo {
    fn duration(&self) -> f64 {
        self.duration
    }

    fn size(&self) -> (u32, u32) {
        (self.width, self.height)
    }

    fn timestamp_of(&self, elapsed: f64) -> i64 {
        // MediaCodec 的 pts 就是微秒，不需要像 libav 那样按 time_base 换算。
        (elapsed.max(0.) * 1e6) as i64
    }

    fn frame_at(&mut self, ts_us: i64, cb: &mut dyn FnMut(&[u8], &[u8], &[u8], i64)) {
        unsafe {
            let env = env();
            if env.is_null() {
                return;
            }
            let Some(call_obj) = jf!(env, CallObjectMethodA) else { return };
            let Some(call_long) = jf!(env, CallLongMethodA) else { return };
            let Some(get_len) = jf!(env, GetArrayLength) else { return };
            let Some(get_elems) = jf!(env, GetByteArrayElements) else { return };
            let Some(release_elems) = jf!(env, ReleaseByteArrayElements) else { return };
            let Some(delete_local) = jf!(env, DeleteLocalRef) else { return };

            let mut args: [jvalue; 1] = std::mem::zeroed();
            args[0].j = ts_us;
            let arr = call_obj(env, self.jobj, self.next_frame, args.as_ptr()) as jbyteArray;
            if arr.is_null() {
                return;
            }

            let len = get_len(env, arr) as usize;
            let ylen = (self.width as usize) * (self.height as usize);
            let uvlen = ylen / 4;

            if len >= ylen + 2 * uvlen {
                let ptr = get_elems(env, arr, std::ptr::null_mut()) as *mut jbyte;
                if !ptr.is_null() {
                    let data = std::slice::from_raw_parts(ptr as *const u8, ylen + 2 * uvlen);
                    let no_args: [jvalue; 0] = [];
                    let pts = call_long(env, self.jobj, self.get_last_pts, no_args.as_ptr());
                    cb(
                        &data[..ylen],
                        &data[ylen..ylen + uvlen],
                        &data[ylen + uvlen..ylen + 2 * uvlen],
                        pts,
                    );
                    // JNI_ABORT：只读，不用把内容写回 Java 堆。
                    release_elems(env, arr, ptr, ndk_sys::JNI_ABORT as i32);
                }
            }
            delete_local(env, arr as jobject);
        }
    }
}

impl Drop for AndroidVideo {
    fn drop(&mut self) {
        unsafe {
            let env = env();
            if env.is_null() || self.jobj.is_null() {
                return;
            }
            if let Some(call_void) = jf!(env, CallVoidMethodA) {
                let empty: [jvalue; 0] = [];
                call_void(env, self.jobj, self.close, empty.as_ptr());
            }
            if let Some(delete) = jf!(env, DeleteGlobalRef) {
                delete(env, self.jobj);
            }
            self.jobj = std::ptr::null_mut();
        }
    }
}
