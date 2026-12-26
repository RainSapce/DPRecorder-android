//! DPS 引擎的 Android JNI 入口。
//!
//! 这里有两组符号：
//!
//! - `Java_quad_1native_QuadNative_*` —— miniquad 渲染后端自己的约定（类名 / 包名写死），
//!   提供窗口、触摸、生命周期、资源目录。**一个都不能少**，否则 Java 侧 `native` 声明
//!   会在调用时抛 `UnsatisfiedLinkError`。
//! - `Java_com_daogemm_dpr_engine_NativeEngine_*` —— 本移植新增的引擎控制面，
//!   Compose 界面通过它装载谱面、暂停、跳转、调音量。
//!
//! 两者共用同一条渲染线程：控制面只往命令队列里塞指令，真正的动作在 `engine::run()`
//! 那一侧执行，避免和 GL 上下文抢状态。

mod engine;
mod export;
/// 后台导出时用 pbuffer 顶住 EGL 上下文（窗口 surface 被系统销毁之后还要继续渲）。
mod egl_pb;
/// DPE 的工具能力（Malody 转谱等）：从桌面端 `DPR/src-tauri/src/dpe/` 搬过来的，
/// 那一份只依赖 `dps::fs` / `anyhow` / `serde`，所以引擎宿主可以直接用同一套实现。
mod dpe;

use std::ffi::{c_void, CString};

use dps::config::Config;
use ndk_sys::{jboolean, jclass, jfloat, jint, jlong, jobject, jstring, JNIEnv};
use serde_json::Value;
use tracing::{error, info};

// ─────────────────────────── miniquad 后端 ───────────────────────────

#[no_mangle]
pub extern "C" fn quad_main() {
    macroquad::Window::from_config(dps::build_conf(), async {
        if let Err(err) = engine::run().await {
            // `tracing` 在安卓上没有任何输出端，这里必须显式写 logcat，否则启动失败是静默的。
            log_error(&format!("engine 退出: {err:?}"));
            error!("engine 退出: {err:?}");
        }
    });
}

/// 安卓上没有可写的「程序目录」：`appendant/`、`data/`、`respack/` 全挂在 Java 传进来的
/// 应用私有目录下，这里把根目录同步给引擎。
#[no_mangle]
pub unsafe extern "C" fn Java_quad_1native_QuadNative_setDataPath(_: *mut c_void, _: *const c_void, path: jstring) {
    let path = string_from_java(path);
    let _ = std::fs::create_dir_all(&path);
    dps::core::appendant::set_data_root(&path);
    info!("data root: {path}");
}

#[no_mangle]
pub unsafe extern "C" fn Java_quad_1native_QuadNative_setTempDir(_: *mut c_void, _: *const c_void, path: jstring) {
    let path = string_from_java(path);
    std::env::set_var("TMPDIR", path);
}

#[no_mangle]
pub unsafe extern "C" fn Java_quad_1native_QuadNative_setDpi(_: *mut c_void, _: *const c_void, dpi: jint) {
    dps::core::DPI_VALUE.store(dpi as _, std::sync::atomic::Ordering::SeqCst);
}

#[no_mangle]
pub unsafe extern "C" fn Java_quad_1native_QuadNative_updateGyroScope(
    _: JNIEnv,
    _: jclass,
    x: jfloat,
    y: jfloat,
    z: jfloat,
    timestamp: jlong,
) {
    let data = dps::gyro::GyroData {
        angular_velocity: nalgebra::Vector3::new(x, y, z),
        timestamp: std::time::Duration::from_nanos(timestamp as u64),
    };
    dps::gyro::GYRO.lock().unwrap().update_gyroscope(data);
}

#[no_mangle]
pub unsafe extern "C" fn Java_quad_1native_QuadNative_updateGravity(_: JNIEnv, _: jclass, roll: jfloat, pitch: jfloat, yaw: jfloat) {
    dps::gyro::GYRO.lock().unwrap().update_gravity(nalgebra::Vector3::new(roll, pitch, yaw));
}

// ---- DPS 生命周期 ----
//
// 桌面端这几个符号由 dps-ui 提供，用来让**界面**在切前后台时暂停/恢复。
// 现在的界面归 Compose 管，引擎只需要跟着停/开判定，所以直接转成暂停指令。

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_libActivityOnPause(_: *mut c_void, _: *const c_void) {
    engine::post(engine::Cmd::Pause);
}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_libActivityOnResume(_: *mut c_void, _: *const c_void) {
    engine::post(engine::Cmd::Resume);
}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_libActivityOnWindowFocusChanged(_: *mut c_void, _: *const c_void, _has_focus: jboolean) {}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_libActivityOnDestroy(_: *mut c_void, _: *const c_void) {}

// ---- DPS 文件导入 / 文本输入 ----
//
// 桌面端这两组是「引擎弹文件选择框 / 输入框，Java 把结果回填」。界面搬到 Compose 之后，
// 选谱面、填设置都在 Kotlin 里完成，引擎不再发起这类请求；符号保留成空实现，
// 免得 Java 侧那批 `native` 声明在调用时抛 UnsatisfiedLinkError。

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_setChosenFile(_: *mut c_void, _: *const c_void, _: jstring) {}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_markImport(_: *mut c_void, _: *const c_void) {}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_markImportRespack(_: *mut c_void, _: *const c_void) {}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_setInputText(_: *mut c_void, _: *const c_void, _: jstring) {}

#[no_mangle]
pub extern "C" fn Java_quad_1native_QuadNative_antiAddictionCallback(_: *mut c_void, _: *const c_void, _: jint) {}

// ─────────────────────────── 诊断 ───────────────────────────

/// 安卓进程的 stderr 是 /dev/null，Rust 默认的 panic 输出**看不到**。更要命的是
/// panic 一旦越过 `extern "C"` 边界就会 abort（`panic_cannot_unwind`），栈里只剩一句
/// SIGABRT，根本不知道为什么挂。
///
/// 所以界面层在 `System.loadLibrary` 之后、任何其他 native 调用之前先调这里，把默认的
/// panic 打印改道到 logcat（tag `DPS`）。
#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_installPanicHook(_: JNIEnv, _: jclass) {
    std::panic::set_hook(Box::new(|info| {
        // `{info}` 只给 Debug 形态（payload 是 `Any { .. }`，看不到话）；真正有用的
        // 是人话消息，得自己从 payload 里 downcast 出来。
        let payload = info.payload();
        let text = payload
            .downcast_ref::<&str>()
            .map(|it| (*it).to_owned())
            .or_else(|| payload.downcast_ref::<String>().cloned())
            .unwrap_or_else(|| "<非字符串 panic>".to_owned());
        let at = info
            .location()
            .map(|it| format!("{}:{}:{}", it.file(), it.line(), it.column()))
            .unwrap_or_else(|| "<unknown>".to_owned());
        log_error(&format!("RUST PANIC at {at}: {text}"));
        // 顺带把 panic 时的返回地址打出来，配合 `llvm-addr2line` 能定位到具体行。
        if std::env::var("DPS_BACKTRACE").is_ok() {
            let bt = std::backtrace::Backtrace::force_capture();
            log_error(&format!("{bt}"));
        }
    }));
    log_error("panic hook installed");
    // 引擎核心（`dps` crate）自己不做 IO，诊断日志统一从这里转进 logcat。
    dps::core::diag::set_hook(log_error);
}

/// 逐字段容错地解析配置。
///
/// 引擎 `Config` 是强类型 serde，任何一个字段类型不符都会让整份 `from_str` 失败，
/// 调用方一旦回落 `Config::default()`，所有效果开关就变回默认 true —— 用户看到的就是
/// 「开关关不掉」。这里先直接严格解析；失败时以默认配置序列化的 JSON 为底，把用户
/// JSON 里能单独解析成功的字段逐条叠进去，坏字段跳过并写日志，保证其余设置照常生效。
fn parse_config_lenient(text: &str) -> Config {
    match serde_json::from_str::<Config>(text) {
        Ok(cfg) => return cfg,
        Err(err) => log_error(&format!("config 严格解析失败，转逐字段容错: {err}")),
    }

    let Ok(mut user) = serde_json::from_str::<Value>(text) else {
        log_error("config 不是合法 JSON，整体回落默认值");
        return Config::default();
    };
    let mut base = match serde_json::to_value(Config::default()) {
        Ok(v) => v,
        Err(_) => return Config::default(),
    };
    if (!user.is_object()) || (!base.is_object()) {
        return Config::default();
    }
    // 按引擎字段的期望类型逐个测试：把「默认字段 + 单个用户字段」交给 serde 解析，
    // 成功才接受，失败就丢弃该字段（并报出键名），避免一颗老鼠屎坏了一锅粥。
    // 每轮都重新借用 base 的可变引用，用完立刻释放，才能 clone 整个 base 去做解析。
    let accepted_keys: Vec<(String, Value)> = user
        .as_object()
        .map(|o| o.iter().map(|(k, v)| (k.clone(), v.clone())).collect())
        .unwrap_or_default();
    for (key, user_value) in accepted_keys {
        let original = {
            let base_obj = base.as_object_mut().unwrap();
            let prev = base_obj.get(&key).cloned();
            base_obj.insert(key.clone(), user_value);
            prev
        };
        if let Err(err) = serde_json::from_value::<Config>(base.clone()) {
            log_error(&format!("config 字段 {key} 类型不符，已忽略: {err}"));
            let base_obj = base.as_object_mut().unwrap();
            match original {
                Some(v) => { base_obj.insert(key, v); }
                None => { base_obj.remove(&key); }
            }
        }
    }
    match serde_json::from_value::<Config>(base) {
        Ok(cfg) => cfg,
        Err(err) => {
            log_error(&format!("config 容错合并后仍失败，回落默认值: {err}"));
            Config::default()
        }
    }
}

/// 直接写 logcat。liblog 已经在 NEEDED 里，不用额外依赖。
pub(crate) fn log_error(text: &str) {
    const ANDROID_LOG_ERROR: i32 = 6;
    extern "C" {
        fn __android_log_write(prio: i32, tag: *const std::ffi::c_char, text: *const std::ffi::c_char) -> i32;
    }
    let Ok(tag) = CString::new("DPS") else { return };
    // logcat 单条上限 4KB，超了会被截断；这里按行切，保证前面的信息不丢。
    for line in text.lines() {
        let Ok(line) = CString::new(line) else { continue };
        unsafe {
            __android_log_write(ANDROID_LOG_ERROR, tag.as_ptr(), line.as_ptr());
        }
    }
}

// ─────────────────────────── 引擎控制面 ───────────────────────────

#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_loadChart(
    env: JNIEnv,
    _: jclass,
    path: jstring,
    mode: jint,
    config_json: jstring,
    start: jfloat,
    end: jfloat,
    native_ui: jboolean,
) {
    let path = jstring_owned(env, path);
    let config = if config_json.is_null() {
        None
    } else {
        let text = jstring_owned(env, config_json);
        // 解析失败不能丢弃整份配置：一个字段类型不对就让所有效果开关回到默认 true，
        // 表现就是「效果关不掉」。这里改成逐字段容错：以 Config::default() 序列化出的
        // JSON 为底，把用户 JSON 里类型兼容的字段逐条叠上去，坏字段跳过并打日志。
        Some(parse_config_lenient(&text))
    };
    let range = if start.is_nan() {
        None
    } else {
        let end = if (end as f64).is_nan() { None } else { Some(end as f64) };
        Some((start as f64, end))
    };
    engine::post(engine::Cmd::Load {
        path,
        mode: mode as i32,
        config,
        range,
        native_ui: native_ui != 0,
    });
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_unload(_: JNIEnv, _: jclass) {
    engine::post(engine::Cmd::Unload);
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_seek(_: JNIEnv, _: jclass, t: jfloat) {
    engine::post(engine::Cmd::Seek(t as f64));
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_pause(_: JNIEnv, _: jclass) {
    engine::post(engine::Cmd::Pause);
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_resume(_: JNIEnv, _: jclass) {
    engine::post(engine::Cmd::Resume);
}

/// 加载页退场期间的静默冻结：停时间轴与音乐，不弹暂停界面。
#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_setHold(_: JNIEnv, _: jclass, hold: jboolean) {
    engine::post(engine::Cmd::Hold(hold != 0));
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_restart(_: JNIEnv, _: jclass) {
    engine::post(engine::Cmd::Restart);
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_setVolume(_: JNIEnv, _: jclass, music: jfloat, sfx: jfloat) {
    engine::post(engine::Cmd::SetVolume(music, sfx));
}

#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_currentTime(_: JNIEnv, _: jclass) -> jfloat {
    engine::current_time() as jfloat
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_isRunning(_: JNIEnv, _: jclass) -> jboolean {
    engine::is_running() as jboolean
}

/// 开始离线视频导出。`duration` 是谱面总时长（秒），用来算总帧数；
/// `sfx_wav` 是打击音轨的落地路径（空串 / null 表示不生成按键音）。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_startExport(
    env: JNIEnv,
    _: jclass,
    width: jint,
    height: jint,
    fps: jfloat,
    duration: jfloat,
    sfx_wav: jstring,
) {
    let sfx_wav = if sfx_wav.is_null() {
        None
    } else {
        let path = jstring_owned(env, sfx_wav);
        (!path.is_empty()).then_some(path)
    };
    engine::post(engine::Cmd::Export {
        width: width as u32,
        height: height as u32,
        fps: fps as f64,
        duration: duration as f64,
        sfx_wav,
    });
}

/// 中止正在进行的导出。
#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_cancelExport(_: JNIEnv, _: jclass) {
    engine::post(engine::Cmd::CancelExport);
}

/// 把 `com.daogemm.dpr.engine.VideoDecoder` 的类引用交给 native。
///
/// 原生线程里 `FindClass` 用的是 bootstrap classloader，找不到应用自己的类，
/// 所以必须由 Kotlin 在启动时把 `VideoDecoder::class.java` 递过来，这里转成全局引用。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_cacheVideoClass(_: JNIEnv, _: jclass, clazz: jclass) {
    if clazz.is_null() {
        return;
    }
    let env = miniquad::native::attach_jni_env();
    let global = ((**env).NewGlobalRef.unwrap())(env, clazz as jobject);
    dps::core::cache_video_class(global as jclass);
    log_error("video class cached");
}

/// 严格校验一份谱面，返回可使用的谱面数据（元信息 + 格式 / 版本 / 判定线数 / 按键数 / 时长 / 警告）。
///
/// 与游戏内容错读信息的区别：空文件、损坏文件、非谱面文件、字段缺失、格式不兼容一律拒绝，
/// 返回 `{"error":"具体中文原因"}`，不抛异常。通过时的 JSON 是 `ChartValidation` 的 camelCase 序列化，
/// `info` 字段与游玩时读到的 `ChartInfo` 完全一致，Kotlin 侧按原有键名可直接解析。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_probeChart(_: JNIEnv, _: jclass, path: jstring) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build()?;
        rt.block_on(async move {
            let mut fs = dps::fs::fs_from_file(std::path::Path::new(&path))?;
            let validated = dps::chart_probe::validate_chart(fs.as_mut()).await?;
            Ok(serde_json::to_string(&validated)?)
        })
    })()
    .unwrap_or_else(|err| format!(r#"{{"error":{}}}"#, json_str(&format!("{err:#}"))));
    to_jstring(&json)
}

// ─────────────────────────── 状态回报 ───────────────────────────

/// 把引擎状态转发到 Java 的 `onEngineMessage(String)`。
#[no_mangle]
pub extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_startReporting(_: JNIEnv, _: jclass) {
    engine::set_reporter(deliver);
}

/// 真正把 JSON 送到 Java 的那一跳。走 `ndk_context` 里的 Activity，方法名固定为
/// `onEngineMessage`，界面层按 `type` 字段分发。
fn deliver(json: &str) {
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
            b"onEngineMessage\0".as_ptr() as _,
            b"(Ljava/lang/String;)V\0".as_ptr() as _,
        );
        if mid.is_null() {
            ((**env).DeleteLocalRef.unwrap())(env, class);
            clear_exception(env);
            return;
        }
        // 谱面 JSON 可能含 emoji / CJK 扩展字符（真实 UTF-8 的 4 字节序列），
        // 而 NewStringUTF 要求 Modified UTF-8，ART 会直接 abort；一律走 UTF-16。
        let s = to_jstring_with(env, json);
        if !s.is_null() {
            ((**env).CallVoidMethod.unwrap())(env, ctx as jobject, mid, s);
            ((**env).DeleteLocalRef.unwrap())(env, s as jobject);
        }
        ((**env).DeleteLocalRef.unwrap())(env, class);
    }
}

/// 清除 JNI 调用留下的 pending exception，避免把 Java 异常带回渲染线程导致崩溃。
pub(crate) unsafe fn clear_exception(env: *mut JNIEnv) {
    if let Some(check) = (**env).ExceptionCheck {
        if check(env) != 0 {
            if let Some(clear) = (**env).ExceptionClear {
                clear(env);
            }
        }
    }
}

/// 把 Java `String` 读成 Rust `String`。用 `GetStringChars`（UTF-16）而不是
/// `GetStringUTFChars`（Modified UTF-8），非 BMP 字符不会被替换成 U+FFFD。
pub(crate) unsafe fn string_from_java(s: jstring) -> String {
    if s.is_null() {
        return String::new();
    }
    let env = miniquad::native::attach_jni_env();
    if env.is_null() {
        return String::new();
    }
    let Some(len_fn) = (**env).GetStringLength else { return String::new() };
    let Some(get) = (**env).GetStringChars else { return String::new() };
    let Some(release) = (**env).ReleaseStringChars else { return String::new() };
    let len = len_fn(env, s) as usize;
    if len == 0 {
        clear_exception(env);
        return String::new();
    }
    let ptr = get(env, s, std::ptr::null_mut());
    if ptr.is_null() {
        clear_exception(env);
        return String::new();
    }
    let units = std::slice::from_raw_parts(ptr, len);
    let out = String::from_utf16_lossy(units);
    release(env, s, ptr);
    clear_exception(env);
    out
}

/// `JNIEnv` 传进来时是可变的，但 `attach_jni_env` 自己会拿一份稳定的环境，
/// 这里只是为了满足 `*mut` 的调用约定。
unsafe fn jstring_owned(_env: JNIEnv, s: jstring) -> String {
    string_from_java(s)
}

/// 反向：把 Rust 字符串交给 Java，走 `NewString`（UTF-16），返回局部引用。
/// 调用方负责在合适的地方释放（回到 Java 后 ART 也会回收）。
pub(crate) unsafe fn to_jstring(s: &str) -> jstring {
    to_jstring_with(miniquad::native::attach_jni_env(), s)
}

pub(crate) unsafe fn to_jstring_with(env: *mut JNIEnv, s: &str) -> jstring {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let Some(new_string) = (**env).NewString else { return std::ptr::null_mut() };
    let units: Vec<u16> = s.encode_utf16().collect();
    let out = new_string(env, units.as_ptr(), units.len() as ndk_sys::jsize);
    clear_exception(env);
    out
}

#[cfg(test)]
mod tests {
    #[test]
    fn utf16_roundtrip_handles_non_bmp() {
        let text = r#"{"name":"🎵 冰墩墩𠀀","path":"/sdcard/DPRecorder/out/歌🎵.pez"}"#;
        let units: Vec<u16> = text.encode_utf16().collect();
        assert_eq!(String::from_utf16_lossy(&units), text);
    }
}

/// 最小 JSON 字符串转义，与 `engine` 里那份同义（这里不能复用，模块是私有的）。
pub(crate) fn json_str(s: &str) -> String {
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
