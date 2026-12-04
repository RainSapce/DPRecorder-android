//! 后台导出时把 GL 上下文「续上」。
//!
//! 问题：导出切到后台，系统很快销毁 Activity 的 Surface。miniquad 收到
//! `SurfaceDestroyed` 会把 EGL 上下文从当前线程上摘下来（`eglMakeCurrent(NO_SURFACE…)`），
//! 从此这个线程里的每一条 GL 命令都无效 —— 离屏 FBO 也渲不了、`glReadPixels` 也读不出来，
//! 于是「后台不渲染」。
//!
//! 但导出根本不需要屏幕：画面是渲进自己的 FBO 再读回的。缺的只是一个能 `eglMakeCurrent`
//! 的**载体 surface**。这里在窗口 surface 消失时临时挂一个 1×1 的 pbuffer 上去，
//! 上下文就一直是 current 的，帧循环照跑；窗口回来（miniquad 会自己重建窗口 surface）
//! 就把 pbuffer 拆掉。
//!
//! 只碰 EGL，不碰 miniquad 的内部状态：display / context / config 都是第一次看到
//! 上下文还 current 的时候抄下来的。
//!
//! 调用点：`engine.rs` 帧循环里，**仅在导出期间**每帧调一次（几个 `eglGetCurrent*`，
//! 开销可以忽略）。

use std::ffi::CString;
use std::os::raw::{c_char, c_int, c_void};
use std::sync::Mutex;

// EGL 常量（eglext.h 里的老几位，值稳定）
const EGL_NONE: c_int = 0x3038;
const EGL_DRAW: c_int = 0x3059;
const EGL_WIDTH: c_int = 0x3057;
const EGL_HEIGHT: c_int = 0x3056;
const EGL_CONFIG_ID: c_int = 0x3028;

type EglDisplay = *mut c_void;
type EglConfig = *mut c_void;
type EglSurface = *mut c_void;
type EglContext = *mut c_void;

type FnGetCurrentContext = unsafe extern "C" fn() -> EglContext;
type FnGetCurrentDisplay = unsafe extern "C" fn() -> EglDisplay;
type FnGetCurrentSurface = unsafe extern "C" fn(typ: c_int) -> EglSurface;
type FnQueryContext = unsafe extern "C" fn(dpy: EglDisplay, ctx: EglContext, attr: c_int, value: *mut c_int) -> c_int;
type FnChooseConfig =
    unsafe extern "C" fn(dpy: EglDisplay, attrib: *const c_int, configs: *mut EglConfig, n: c_int, num: *mut c_int) -> c_int;
type FnCreatePbufferSurface =
    unsafe extern "C" fn(dpy: EglDisplay, cfg: EglConfig, attrib: *const c_int) -> EglSurface;
type FnDestroySurface = unsafe extern "C" fn(dpy: EglDisplay, surf: EglSurface) -> c_int;
type FnMakeCurrent = unsafe extern "C" fn(dpy: EglDisplay, draw: EglSurface, read: EglSurface, ctx: EglContext) -> c_int;

#[derive(Clone, Copy)]
struct EglFns {
    get_current_context: FnGetCurrentContext,
    get_current_display: FnGetCurrentDisplay,
    get_current_surface: FnGetCurrentSurface,
    query_context: FnQueryContext,
    choose_config: FnChooseConfig,
    create_pbuffer: FnCreatePbufferSurface,
    destroy_surface: FnDestroySurface,
    make_current: FnMakeCurrent,
}

/// 抄下来的上下文三件套 + 我们挂上去的 pbuffer。
#[derive(Clone, Copy)]
struct State {
    display: EglDisplay,
    context: EglContext,
    config: EglConfig,
    pbuffer: EglSurface,
}

unsafe impl Send for State {}

static STATE: Mutex<Option<State>> = Mutex::new(None);
static FNS: Mutex<Option<EglFns>> = Mutex::new(None);

extern "C" {
    fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
}

const RTLD_NOW: c_int = 2;

fn load() -> Option<EglFns> {
    if let Some(f) = *FNS.lock().unwrap() {
        return Some(f);
    }
    unsafe {
        let name = CString::new("libEGL.so").ok()?;
        let handle = dlopen(name.as_ptr(), RTLD_NOW);
        if handle.is_null() {
            return None;
        }
        macro_rules! sym {
            ($name:literal) => {{
                let s = CString::new($name).ok()?;
                let p = dlsym(handle, s.as_ptr());
                if p.is_null() {
                    return None;
                }
                p
            }};
        }
        let fns = EglFns {
            get_current_context: std::mem::transmute::<*mut c_void, FnGetCurrentContext>(sym!(
                "eglGetCurrentContext"
            )),
            get_current_display: std::mem::transmute::<*mut c_void, FnGetCurrentDisplay>(sym!(
                "eglGetCurrentDisplay"
            )),
            get_current_surface: std::mem::transmute::<*mut c_void, FnGetCurrentSurface>(sym!(
                "eglGetCurrentSurface"
            )),
            query_context: std::mem::transmute::<*mut c_void, FnQueryContext>(sym!("eglQueryContext")),
            choose_config: std::mem::transmute::<*mut c_void, FnChooseConfig>(sym!("eglChooseConfig")),
            create_pbuffer: std::mem::transmute::<*mut c_void, FnCreatePbufferSurface>(sym!(
                "eglCreatePbufferSurface"
            )),
            destroy_surface: std::mem::transmute::<*mut c_void, FnDestroySurface>(sym!(
                "eglDestroySurface"
            )),
            make_current: std::mem::transmute::<*mut c_void, FnMakeCurrent>(sym!("eglMakeCurrent")),
        };
        *FNS.lock().unwrap() = Some(fns);
        Some(fns)
    }
}

/// 每帧调一次（导出期间）。第一次调用会把 display / context / config 记下来，
/// 之后只在「窗口 surface 没了」和「窗口 surface 回来了」这两个时刻动手。
pub fn maintain() {
    let Some(fns) = load() else { return };
    let mut guard = STATE.lock().unwrap();

    let (cur_ctx, cur_surf, cur_dpy) = unsafe {
        (
            (fns.get_current_context)(),
            (fns.get_current_surface)(EGL_DRAW),
            (fns.get_current_display)(),
        )
    };

    // ── 上下文还 current：顺手把三件套记下来备用 ──
    if !cur_ctx.is_null() && !cur_dpy.is_null() {
        if guard.as_ref().map(|s| s.context != cur_ctx).unwrap_or(true) {
            let cfg = query_config(&fns, cur_dpy, cur_ctx);
            *guard = Some(State { display: cur_dpy, context: cur_ctx, config: cfg, pbuffer: std::ptr::null_mut() });
        }
    }

    let Some(state) = *guard else { return };

    // ── 窗口 surface 回来了（或本来就在）：把 pbuffer 拆掉 ──
    if !cur_surf.is_null() && cur_surf != state.pbuffer {
        if !state.pbuffer.is_null() {
            unsafe { (fns.destroy_surface)(state.display, state.pbuffer) };
            if let Some(s) = guard.as_mut() {
                s.pbuffer = std::ptr::null_mut();
            }
        }
        return;
    }
    // 没有窗口 surface，而且我们的 pbuffer 已经顶上去了：什么都不用做。
    if !state.pbuffer.is_null() && cur_surf == state.pbuffer {
        return;
    }

    // ── 需要挂 pbuffer：上下文可能是 current 但没有 draw surface，
    //    也可能已经被 miniquad 摘成 NO_CONTEXT（这种情况必须用记下来的 context 重新挂）──
    if state.config.is_null() || state.display.is_null() || state.context.is_null() {
        return;
    }
    let attrib = [EGL_WIDTH as c_int, 1, EGL_HEIGHT as c_int, 1, EGL_NONE];
    let pb = unsafe { (fns.create_pbuffer)(state.display, state.config, attrib.as_ptr()) };
    if pb.is_null() {
        return;
    }
    let ok = unsafe { (fns.make_current)(state.display, pb, pb, state.context) };
    if ok == 0 {
        unsafe { (fns.destroy_surface)(state.display, pb) };
        return;
    }
    if let Some(s) = guard.as_mut() {
        s.pbuffer = pb;
    }
    crate::log_error("export: 窗口 surface 没了，已用 1×1 pbuffer 续上 GL 上下文");
}

fn query_config(fns: &EglFns, dpy: EglDisplay, ctx: EglContext) -> EglConfig {
    unsafe {
        let mut id: c_int = 0;
        if (fns.query_context)(dpy, ctx, EGL_CONFIG_ID, &mut id) == 0 {
            return std::ptr::null_mut();
        }
        let attrib = [EGL_CONFIG_ID as c_int, id, EGL_NONE];
        let mut cfg: EglConfig = std::ptr::null_mut();
        let mut n: c_int = 0;
        if (fns.choose_config)(dpy, attrib.as_ptr(), &mut cfg, 1, &mut n) == 0 || n < 1 {
            return std::ptr::null_mut();
        }
        cfg
    }
}
