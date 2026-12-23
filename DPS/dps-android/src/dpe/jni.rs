//! DPE 工具能力的 JNI 入口（Malody 转谱）。
//!
//! 转换规则全部在 [`crate::dpe::malody`] 里（从桌面端原样搬来），这里只做三件事：
//! 起一个 tokio 运行时、把参数从 JNI 读出来、把结果写成 JSON 交回去。
//!
//! 两条命令都是**同步**的：转一张谱面通常几十毫秒，界面侧放到 IO 线程调用即可。

use crate::dpe::noise_player::VideoSource as _;
use crate::dpe::{berry, ffmpeg_source::FfmpegSource, malody, noise_player, pjsk, riztime_merge, score_calc};
use crate::{json_str, log_error, string_from_java, to_jstring};
use ndk_sys::{jboolean, jclass, jfloat, jint, jstring, JNIEnv};
use std::path::Path;

/// 探明一份 Malody 输入里能转什么。
///
/// 返回 `{"charts":[{...}],"audio":[...],"illustration":[...],"root":"..."}`；失败返回
/// `{"error":"..."}`。字段名与桌面端 `MalodyProbe` 一致，Kotlin 侧共用同一份解析。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_probeMalody(
    _: JNIEnv,
    _: jclass,
    path: jstring,
) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build()?;
        rt.block_on(async move {
            let mut source = malody::Source::open(Path::new(&path))?;
            let probe = source.probe().await?;
            Ok(serde_json::to_string(&probe)?)
        })
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("probeMalody 失败: {err:?}"));
        format!(r#"{{"error":{}}}"#, json_str(&format!("{err:?}")))
    });
    to_jstring(&json)
}

/// 转换第 `chart` 张谱面，把产物写成 `<output_dir>/<名字>.pez`。
///
/// `chart` 是 [`Java_com_daogemm_dpr_engine_NativeEngine_probeMalody`] 返回列表里的下标；
/// `line_y` / `gap` / `speed` / `width` 是排版参数（见 `malody::Options`）。
/// 返回 `{"name":..,"notes":..,"path":..}` 或 `{"error":".."}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_convertMalody(
    _: JNIEnv,
    _: jclass,
    path: jstring,
    chart: jint,
    output_dir: jstring,
    line_y: jfloat,
    gap: jfloat,
    speed: jfloat,
    width: jfloat,
) -> jstring {
    let path = string_from_java(path);
    let out_dir = string_from_java(output_dir);
    let json = (|| -> anyhow::Result<String> {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build()?;
        rt.block_on(async move {
            let options = malody::Options {
                line_y: line_y as f32,
                gap: gap as f32,
                speed: speed as f64,
                width: width as f64,
            };
            let mut source = malody::Source::open(Path::new(&path))?;
            let output = source.convert(chart.max(0) as usize, None, None, options).await?;

            let dir = Path::new(&out_dir);
            std::fs::create_dir_all(dir)?;
            let dest = malody::output_path(dir, &output.name);
            write_pez(&dest, &output.files)?;
            Ok(serde_json::json!({
                "name": output.name,
                "notes": output.notes,
                "path": dest.to_string_lossy(),
            })
            .to_string())
        })
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("convertMalody 失败: {err:?}"));
        format!(r#"{{"error":{}}}"#, json_str(&format!("{err:?}")))
    });
    to_jstring(&json)
}

/// 把 `(条目名, 内容)` 列表写成一份 `.pez`（就是普通 zip，与桌面端同一个口径）。
///
/// 手写 zip 写出而不是引 `zip` crate：Android 这边只需要「不压缩地一个个写进去」——
/// 谱面包里的音频与曲绘本来就已是压缩格式，再压一遍既慢又几乎没有收益。
pub(crate) fn write_pez(dest: &Path, files: &[(String, Vec<u8>)]) -> anyhow::Result<()> {
    use std::io::Write as _;

    let mut out = std::io::BufWriter::new(std::fs::File::create(dest)?);
    let mut central: Vec<u8> = Vec::new();
    let mut offset: u32 = 0;

    for (name, data) in files {
        let name_bytes = name.as_bytes();
        let crc = crc32(data);
        let size = data.len() as u32;

        // 本地文件头
        let mut head = Vec::with_capacity(30 + name_bytes.len());
        push_u32(&mut head, 0x0403_4b50);
        push_u16(&mut head, 20); // 需要版本
        push_u16(&mut head, 0x0800); // 名字用 UTF-8
        push_u16(&mut head, 0); // 存储（不压缩）
        push_u16(&mut head, 0); // 修改时间
        push_u16(&mut head, 0); // 修改日期
        push_u32(&mut head, crc);
        push_u32(&mut head, size); // 压缩后大小
        push_u32(&mut head, size); // 原始大小
        push_u16(&mut head, name_bytes.len() as u16);
        push_u16(&mut head, 0); // 额外字段长度
        head.extend_from_slice(name_bytes);
        out.write_all(&head)?;
        out.write_all(data)?;

        // 中央目录项
        push_u32(&mut central, 0x0201_4b50);
        push_u16(&mut central, 20); // 创建版本
        push_u16(&mut central, 20); // 需要版本
        push_u16(&mut central, 0x0800);
        push_u16(&mut central, 0);
        push_u16(&mut central, 0);
        push_u16(&mut central, 0);
        push_u32(&mut central, crc);
        push_u32(&mut central, size);
        push_u32(&mut central, size);
        push_u16(&mut central, name_bytes.len() as u16);
        push_u16(&mut central, 0); // 额外字段
        push_u16(&mut central, 0); // 注释
        push_u16(&mut central, 0); // 起始磁盘
        push_u16(&mut central, 0); // 内部属性
        push_u32(&mut central, 0); // 外部属性
        push_u32(&mut central, offset); // 本地头偏移
        central.extend_from_slice(name_bytes);

        offset += 30 + name_bytes.len() as u32 + size;
    }

    let central_offset = offset;
    let central_size = central.len() as u32;
    out.write_all(&central)?;

    // 中央目录结束记录
    let mut end = Vec::with_capacity(22);
    push_u32(&mut end, 0x0605_4b50);
    push_u16(&mut end, 0);
    push_u16(&mut end, 0);
    push_u16(&mut end, files.len() as u16);
    push_u16(&mut end, files.len() as u16);
    push_u32(&mut end, central_size);
    push_u32(&mut end, central_offset);
    push_u16(&mut end, 0);
    out.write_all(&end)?;
    out.flush()?;
    Ok(())
}

fn push_u16(buf: &mut Vec<u8>, v: u16) {
    buf.extend_from_slice(&v.to_le_bytes());
}

fn push_u32(buf: &mut Vec<u8>, v: u32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

/// 标准 CRC-32（zip 用的那一份）。表很小，直接每次算，省掉一个静态初始化的依赖。
fn crc32(data: &[u8]) -> u32 {
    let mut crc = 0xFFFF_FFFFu32;
    for byte in data {
        crc ^= *byte as u32;
        for _ in 0..8 {
            crc = if crc & 1 != 0 { 0xEDB8_8320 ^ (crc >> 1) } else { crc >> 1 };
        }
    }
    crc ^ 0xFFFF_FFFF
}

// ─────────────────────────── DPE 工具：噪域播放器 ───────────────────────────
//
// 取色与写谱面在 `noise_player.rs`（桌面端原样搬来），解码在 `video_android.rs`
// （Android 侧用 MediaCodec 换掉 ffmpeg）。这里只做参数搬运与结果回报。

/// 读出视频信息：`{"duration":..,"width":..,"height":..,"fps":..,"hasAudio":..}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_probeVideo(
    _: JNIEnv,
    _: jclass,
    path: jstring,
    ffmpeg: jstring,
) -> jstring {
    let path = string_from_java(path);
    let ffmpeg = string_from_java(ffmpeg);
    let json = (|| -> anyhow::Result<String> {
        let mut src = FfmpegSource::new(ffmpeg);
        let meta = {
            let p = std::path::PathBuf::from(path.trim());
            if !p.is_file() {
                anyhow::bail!("找不到视频：{}", p.display());
            }
            src.probe(&p)?
        };
        Ok(serde_json::to_string(&meta)?)
    })()
    .unwrap_or_else(|err| format!(r#"{{"error":{}}}"#, json_str(&format!("{err:?}"))));
    to_jstring(&json)
}

/// 生成噪域谱面。参数与桌面端 `VideoNoiseParams` 同义。
///
/// 返回 `{"file":..,"dir":..,"entries":..,"cols":..,"rows":..,"frames":..,"duration":..}`
/// 或 `{"error":".."}`。这是一条**长任务**（抽帧 + 写几十 MB 谱面），Kotlin 侧放后台线程调。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_convertVideoNoise(
    _: JNIEnv,
    _: jclass,
    video: jstring,
    output_dir: jstring,
    cols: jint,
    rows: jint,
    rate: jfloat,
    start: jfloat,
    end: jfloat,
    tolerance: jint,
    keep_audio: jboolean,
    aspect: jfloat,
    name: jstring,
    ffmpeg: jstring,
) -> jstring {
    let video = string_from_java(video);
    let output_dir = string_from_java(output_dir);
    let name = string_from_java(name);
    let ffmpeg = string_from_java(ffmpeg);
    let json = (|| -> anyhow::Result<String> {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build()?;
        rt.block_on(async move {
            let params = crate::dpe::noise_player::VideoNoiseParams {
                video,
                cols: cols.max(2) as u32,
                rows: rows.max(0) as u32,
                rate: rate.max(0.1) as f64,
                start: start.max(0.) as f64,
                end: end.max(0.) as f64,
                tolerance: tolerance.max(0) as u32,
                keep_audio: keep_audio != 0,
                aspect: aspect.max(0.) as f64,
                name,
                output_dir,
            };
            let mut src = FfmpegSource::new(ffmpeg);
            let report = crate::dpe::noise_player::convert(&mut src, std::path::Path::new("/tmp"), params).await?;
            Ok(serde_json::to_string(&report)?)
        })
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("convertVideoNoise 失败: {err:?}"));
        format!(r#"{{"error":{}}}"#, json_str(&format!("{err:?}")))
    });
    to_jstring(&json)
}

/// 生成进度：`{"running":..,"stage":"..","frame":..,"frames":..}`，界面按固定间隔轮询。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_noiseProgress(_: JNIEnv, _: jclass) -> jstring {
    let p = crate::dpe::noise_player::progress();
    let json = format!(
        r#"{{"running":{},"stage":{},"frame":{},"frames":{}}}"#,
        p.running,
        json_str(&p.stage),
        p.frame,
        p.frames
    );
    to_jstring(&json)
}

// ─────────────────────────── DPE 工具：Berry / PJSK 转谱（1.4.0） ───────────────────────────

fn err_json(msg: impl AsRef<str>) -> String {
    format!(r#"{{"error":{}}}"#, json_str(msg.as_ref()))
}

/// 探明一份 Berry Melody 输入里能转什么。返回 `Probe` 的 JSON 或 `{"error":"..."}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_probeBerry(
    _: JNIEnv,
    _: jclass,
    path: jstring,
) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let source = berry::Source::open(Path::new(&path))?;
        Ok(serde_json::to_string(&source.probe()?)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("probeBerry 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 转换 Berry 第 `chart` 张谱面，落成 `<output_dir>/<名字>.pez`。返回 `{"name","notes","path"}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_convertBerry(
    _: JNIEnv,
    _: jclass,
    path: jstring,
    chart: jint,
    output_dir: jstring,
    line_y: jfloat,
    speed: jfloat,
    width: jfloat,
    level: jfloat,
    delay: jfloat,
) -> jstring {
    let path = string_from_java(path);
    let out_dir = string_from_java(output_dir);
    let json = (|| -> anyhow::Result<String> {
        let options = berry::Options {
            line_y: line_y as f32,
            speed: speed as f64,
            width: width as f64,
            level: level as f32,
            delay: delay as f64,
        };
        let source = berry::Source::open(Path::new(&path))?;
        let output = source.convert(chart.max(0) as usize, options)?;
        let dir = Path::new(&out_dir);
        std::fs::create_dir_all(dir)?;
        let dest = berry::output_path(dir, &output.name);
        write_pez(&dest, &output.files)?;
        Ok(serde_json::json!({
            "name": output.name,
            "notes": output.notes,
            "path": dest.to_string_lossy(),
        })
        .to_string())
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("convertBerry 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 探明一份 Project SEKAI 输入里能转什么。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_probePjsk(
    _: JNIEnv,
    _: jclass,
    path: jstring,
) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let source = pjsk::Source::open(Path::new(&path))?;
        Ok(serde_json::to_string(&source.probe()?)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("probePjsk 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 转换 PJSK 第 `chart` 张谱面，落成 `<output_dir>/<名字>.pez`。返回 `{"name","notes","path"}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_convertPjsk(
    _: JNIEnv,
    _: jclass,
    path: jstring,
    chart: jint,
    output_dir: jstring,
    line_y: jfloat,
    speed: jfloat,
    width: jfloat,
    drag_width: jfloat,
    level: jfloat,
    delay: jfloat,
) -> jstring {
    let path = string_from_java(path);
    let out_dir = string_from_java(output_dir);
    let json = (|| -> anyhow::Result<String> {
        let options = pjsk::Options {
            line_y: line_y as f32,
            speed: speed as f64,
            width: width as f64,
            drag_width: drag_width as f64,
            level: level as f32,
            delay: delay as f64,
        };
        let source = pjsk::Source::open(Path::new(&path))?;
        let output = source.convert(chart.max(0) as usize, options)?;
        let dir = Path::new(&out_dir);
        std::fs::create_dir_all(dir)?;
        let dest = pjsk::output_path(dir, &output.name);
        write_pez(&dest, &output.files)?;
        Ok(serde_json::json!({
            "name": output.name,
            "notes": output.notes,
            "path": dest.to_string_lossy(),
        })
        .to_string())
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("convertPjsk 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

// ─────────────────────────── DPE 工具：分数计算器（1.4.0） ───────────────────────────

/// 读谱面：返回谱面信息 + 各键型数量（`ScoreChartInfo` JSON）。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_scoreCalcProbe(
    _: JNIEnv,
    _: jclass,
    path: jstring,
) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let info = score_calc::probe_sync(path)?;
        Ok(serde_json::to_string(&info)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("scoreCalcProbe 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 按目标分算候选策略：返回 `Vec<StrategyOption>` 的 JSON 数组。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_scoreCalcPlan(
    _: JNIEnv,
    _: jclass,
    path: jstring,
    score_total: jint,
    target_score: jint,
    limit: jint,
) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let list = score_calc::plan_sync(
            path,
            score_total.max(0) as u32,
            target_score.max(0) as u32,
            limit.clamp(1, 24) as usize,
        )?;
        Ok(serde_json::to_string(&list)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("scoreCalcPlan 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 把选中的策略写进新谱面包，返回产物路径 JSON 字符串（`"路径"`）或 `{"error":".."}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_scoreCalcWrite(
    _: JNIEnv,
    _: jclass,
    source: jstring,
    name: jstring,
    note_count: jint,
    perfect: jint,
    good: jint,
    bad: jint,
    miss: jint,
    max_combo: jint,
    notes_json: jstring,
    score_total: jint,
    target_score: jint,
    output_dir: jstring,
) -> jstring {
    let source = string_from_java(source);
    let name = string_from_java(name);
    let notes_text = string_from_java(notes_json);
    let out_dir = string_from_java(output_dir);
    let json = (|| -> anyhow::Result<String> {
        let notes: Vec<dps::score::PlannedNote> = serde_json::from_str(&notes_text)
            .map_err(|err| anyhow::anyhow!("策略按键列表解析失败：{err}"))?;
        let option = score_calc::StrategyInput {
            name,
            note_count: note_count.max(0) as u32,
            counts: [
                perfect.max(0) as u32,
                good.max(0) as u32,
                bad.max(0) as u32,
                miss.max(0) as u32,
            ],
            max_combo: max_combo.max(0) as u32,
            notes,
        };
        let path = score_calc::write_sync(
            source,
            option,
            score_total.max(0) as u32,
            target_score.max(0) as u32,
            out_dir,
        )?;
        Ok(serde_json::to_string(&path)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("scoreCalcWrite 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 「Riztime 合并」：按内容探测一份谱面是 Rizline 还是 Phigros。
///
/// 返回 `ImportProbe` JSON；失败返回 `{"error":"..."}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_riztimeProbe(
    _: JNIEnv,
    _: jclass,
    path: jstring,
) -> jstring {
    let path = string_from_java(path);
    let json = (|| -> anyhow::Result<String> {
        let probe = riztime_merge::probe_sync(path)?;
        Ok(serde_json::to_string(&probe)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("riztimeProbe 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}

/// 合并 Riztime 到 Phigros 谱面，产物写到 `<output_dir>/<曲名>.Riztime.pez`。
///
/// 返回 `{"path":..,"notes":..,"name":..}` 或 `{"error":".."}`。
#[no_mangle]
pub unsafe extern "C" fn Java_com_daogemm_dpr_engine_NativeEngine_riztimeMerge(
    _: JNIEnv,
    _: jclass,
    rizline_path: jstring,
    phigros_path: jstring,
    offset: jfloat,
    non_riztime_bg: jboolean,
    note_outline: jboolean,
    output_dir: jstring,
) -> jstring {
    let rizline_path = string_from_java(rizline_path);
    let phigros_path = string_from_java(phigros_path);
    let out_dir = string_from_java(output_dir);
    let json = (|| -> anyhow::Result<String> {
        let options = riztime_merge::Options {
            offset: offset as f64,
            non_riztime_bg: non_riztime_bg != 0,
            note_outline: note_outline != 0,
        };
        let out = riztime_merge::merge_sync(rizline_path, phigros_path, options, out_dir)?;
        Ok(serde_json::to_string(&out)?)
    })()
    .unwrap_or_else(|err| {
        log_error(&format!("riztimeMerge 失败: {err:?}"));
        err_json(format!("{err:?}"))
    });
    to_jstring(&json)
}
