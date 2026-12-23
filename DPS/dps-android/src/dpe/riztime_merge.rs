//! 「Riztime 合并」的安卓后端（从桌面端 `DPR/src-tauri/src/riztime_merge.rs` 搬来，去掉 tauri 包装）。
//!
//! 把 Rizline 谱面的 `challengeTimes` / `themes` 按它的变速表换算成秒，写进 Phigros 谱面 JSON 的
//! `riztime` 字段；Phigros 谱面包的其它文件原样保留，只替换谱面文件并补一份 `info.yml`
//! （以及可选的 `config.toml` 按键描边开关）。

use std::collections::HashMap;
use std::io::{Cursor, Read, Write};
use std::ops::DerefMut;
use std::path::{Path, PathBuf};

use anyhow::{bail, Context, Result};
use dps::fs::{self};
use dps::info::{ChartFormat, ChartInfo};
use dps::rizline::time_conv::tick_to_seconds;
use serde::Serialize;
use serde_json::{json, Value};

#[derive(Clone, Copy, Debug)]
pub struct Options {
    pub offset: f64,
    pub non_riztime_bg: bool,
    pub note_outline: bool,
}

#[derive(Serialize)]
pub struct Converted {
    pub path: String,
    pub notes: usize,
    pub name: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PhigrosProbe {
    pub name: String,
    pub composer: String,
    pub charter: String,
    pub diff: String,
    pub lvl: f32,
    pub difficulty: String,
    pub illustration: String,
    pub music: String,
    pub aspect_ratio: f32,
    pub notes: usize,
    pub root: String,
    pub has_riztime: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RizlineProbe {
    pub name: String,
    pub composer: String,
    pub charter: String,
    pub diff: String,
    pub lvl: f32,
    pub difficulty: String,
    pub illustration: String,
    pub notes: usize,
    pub challenges: usize,
    pub themes: usize,
    pub root: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportProbe {
    pub kind: String,
    pub rizline: Option<RizlineProbe>,
    pub phigros: Option<PhigrosProbe>,
}

/// 把一串可能不 `Send` 的 future 在一个新开的 current-thread 运行时上跑完（阻塞调用方线程）。
fn block_on<T>(f: impl std::future::Future<Output = Result<T>>) -> Result<T> {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .context("创建本地运行时失败")?
        .block_on(f)
}

pub fn probe_sync(path: String) -> Result<ImportProbe> {
    block_on(probe(&path))
}

pub fn merge_sync(rizline_path: String, phigros_path: String, options: Options, out_dir: String) -> Result<Converted> {
    block_on(merge(&rizline_path, &phigros_path, options, &out_dir))
}

async fn probe(path: &str) -> Result<ImportProbe> {
    let path = PathBuf::from(path);
    // 先按 Phigros 谱面包读：有 judgeLineList 的谱面优先当成 Phigros，
    // 已经合并过 Riztime 的 Phigros 谱面也不会被误判成 Rizline。
    if let Ok((info, text)) = load_phigros(&path).await {
        if is_pgr(&info, &text) {
            let notes = count_notes(&text);
            return Ok(ImportProbe {
                kind: "phigros".to_string(),
                rizline: None,
                phigros: Some(PhigrosProbe {
                    name: info.name,
                    composer: info.composer,
                    charter: info.charter,
                    diff: info.diff,
                    lvl: info.lvl,
                    difficulty: info.difficulty,
                    illustration: info.illustration,
                    music: info.music,
                    aspect_ratio: info.aspect_ratio,
                    notes,
                    root: path.to_string_lossy().to_string(),
                    has_riztime: text.contains("\"riztime\""),
                }),
            });
        }
    }
    let chart = read_rizline_chart(&path)?;
    let mut info = ChartInfo::default();
    if let Ok(mut f) = fs::fs_from_file(&path) {
        if let Ok(loaded) = fs::load_info(f.deref_mut()).await {
            info = loaded;
        }
    }
    let notes: usize = chart.lines.iter().map(|line| line.notes.len()).sum();
    Ok(ImportProbe {
        kind: "rizline".to_string(),
        rizline: Some(RizlineProbe {
            name: info.name,
            composer: info.composer,
            charter: info.charter,
            diff: info.diff,
            lvl: info.lvl,
            difficulty: info.difficulty,
            illustration: info.illustration,
            notes,
            challenges: chart.challengeTimes.len(),
            themes: chart.themes.len(),
            root: path.to_string_lossy().to_string(),
        }),
        phigros: None,
    })
}

async fn load_phigros(path: &Path) -> Result<(ChartInfo, String)> {
    let mut f = fs::fs_from_file(path).with_context(|| format!("读取谱面失败：{}", path.display()))?;
    let info = fs::load_info(f.deref_mut())
        .await
        .with_context(|| format!("读取谱面信息失败：{}", path.display()))?;
    let bytes = f
        .load_file(&info.chart)
        .await
        .with_context(|| format!("读取谱面里的 {} 失败：{}", info.chart, path.display()))?;
    let text = String::from_utf8(bytes).with_context(|| format!("谱面 {} 不是 UTF-8", path.display()))?;
    Ok((info, text))
}

fn is_pgr(info: &ChartInfo, text: &str) -> bool {
    match info.format {
        Some(ChartFormat::Pgr) => true,
        Some(_) => false,
        None => text.contains("judgeLineList"),
    }
}

async fn merge(rizline_path: &str, phigros_path: &str, options: Options, out_dir: &str) -> Result<Converted> {
    let rizline_path = PathBuf::from(rizline_path);
    let phigros_path = PathBuf::from(phigros_path);
    let chart = read_rizline_chart(&rizline_path)?;
    let (info, text) = load_phigros(&phigros_path).await?;
    if !is_pgr(&info, &text) {
        bail!("只能把 Riztime 合并进 Phigros 谱面");
    }

    // Rizline 的时间字段（start / end / transTime）都是 tick，按它自己的 BPM 变速表换算成秒。
    // transTime 分别加在 start 与 end 后，变速段里进入与退出的换算结果可能不同，所以分开写。
    let challenges: Vec<Value> = chart
        .challengeTimes
        .iter()
        .map(|ct| {
            let start = tick_to_seconds(ct.start, &chart);
            let end = tick_to_seconds(ct.end, &chart);
            json!({
                "checkPoint": ct.check_point,
                "start": start,
                "end": end,
                "transTime": tick_to_seconds(ct.start + ct.trans_time, &chart) - start,
                "transTimeEnd": tick_to_seconds(ct.end + ct.trans_time, &chart) - end,
            })
        })
        .collect();
    let themes: Vec<Value> = chart
        .themes
        .iter()
        .map(|theme| {
            let colors: Vec<Value> = theme
                .colors_list
                .iter()
                .map(|c| json!([c.r, c.g, c.b, c.a]))
                .collect();
            json!({ "colorsList": colors })
        })
        .collect();
    let riztime = json!({
        "offset": options.offset,
        "challenges": challenges,
        "themes": themes,
        "nonRiztimeBg": options.non_riztime_bg,
    });

    let mut value: Value = serde_json::from_str(&text).context("无法识别为 Phigros 谱面：不是合法 JSON")?;
    let object = value.as_object_mut().context("Phigros 谱面不是 JSON 对象")?;
    object.insert("riztime".to_string(), riztime);
    let chart_bytes = serde_json::to_vec(&value)?;
    let info_yaml = serde_yaml::to_string(&info)?.into_bytes();

    // 谱面包自带的 `config.toml`：保住原包里的有效项，再按开关写入按键描边。
    let existing_config = read_config(&phigros_path, &text);
    let config_bytes = patch_config(existing_config, options.note_outline);
    let mut patches: HashMap<String, Vec<u8>> = HashMap::new();
    patches.insert(info.chart.clone(), chart_bytes);
    patches.insert("info.yml".to_string(), info_yaml);
    if let Some(bytes) = &config_bytes {
        patches.insert("config.toml".to_string(), bytes.clone());
    }

    let dir = PathBuf::from(out_dir);
    std::fs::create_dir_all(&dir)?;
    let stem = format!("{}.Riztime", sanitize_stem(&info.name));
    let target = dir.join(format!("{stem}.pez"));

    let bytes = if phigros_path.is_dir() {
        let mut files: Vec<(String, Vec<u8>)> = Vec::new();
        collect_dir(&phigros_path, "", &mut files)?;
        for (name, data) in &mut files {
            if let Some(patch) = patches.get(name) {
                *data = patch.clone();
            }
        }
        for (name, data) in &patches {
            if !files.iter().any(|(n, _)| n == name) {
                files.push((name.clone(), data.clone()));
            }
        }
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = zip::ZipWriter::new(&mut cursor);
            for (name, data) in files {
                let zip_opts = zip::write::FileOptions::<()>::default()
                    .compression_method(zip::CompressionMethod::Deflated);
                writer.start_file(name, zip_opts)?;
                writer.write_all(&data)?;
            }
            writer.finish()?;
        }
        cursor.into_inner()
    } else {
        let raw = std::fs::read(&phigros_path)?;
        let ext = phigros_path
            .extension()
            .map(|it| it.to_string_lossy().to_ascii_lowercase())
            .unwrap_or_default();
        let is_archive = matches!(ext.as_str(), "pez" | "zip") || raw.starts_with(b"PK");
        if is_archive {
            let mut archive = fs::open_zip(raw).context("无法识别为 Phigros 谱面包：不是合法 zip")?;
            fs::update_zip(&mut archive, patches)?
        } else {
            // 单独的谱面 JSON：连同 info.yml 打一个最小谱面包。
            let mut files: Vec<(String, Vec<u8>)> = Vec::new();
            for (name, data) in patches {
                files.push((name, data));
            }
            let mut cursor = Cursor::new(Vec::new());
            {
                let mut writer = zip::ZipWriter::new(&mut cursor);
                for (name, data) in files {
                    let zip_opts = zip::write::FileOptions::<()>::default()
                        .compression_method(zip::CompressionMethod::Deflated);
                    writer.start_file(name, zip_opts)?;
                    writer.write_all(&data)?;
                }
                writer.finish()?;
            }
            cursor.into_inner()
        }
    };

    std::fs::write(&target, bytes).with_context(|| format!("无法写入 {}", target.display()))?;
    let notes = count_notes(&text);
    let name = format!("{}.Riztime", info.name);
    Ok(Converted {
        path: target.to_string_lossy().to_string(),
        notes,
        name,
    })
}

fn read_config(path: &Path, _chart_text: &str) -> Option<String> {
    if path.is_dir() {
        return std::fs::read_to_string(path.join("config.toml")).ok();
    }
    let raw = std::fs::read(path).ok()?;
    if !raw.starts_with(b"PK") {
        return None;
    }
    let mut archive = zip::ZipArchive::new(Cursor::new(raw)).ok()?;
    let mut file = archive.by_name("config.toml").ok()?;
    let mut text = String::new();
    file.read_to_string(&mut text).ok()?;
    Some(text)
}

/// 按开关写入 / 移除 `noteOutline`；关闭且原包没有配置时不留空文件。
fn patch_config(existing: Option<String>, note_outline: bool) -> Option<Vec<u8>> {
    match existing {
        None => note_outline.then(|| b"noteOutline = true\n".to_vec()),
        Some(text) => {
            let mut lines: Vec<String> = text
                .lines()
                .filter(|line| !line.trim_start().starts_with("noteOutline"))
                .map(|line| line.to_string())
                .collect();
            if note_outline {
                lines.push("noteOutline = true".to_string());
            }
            if lines.iter().all(|line| line.trim().is_empty()) {
                return None;
            }
            let mut out = lines.join("\n");
            out.push('\n');
            Some(out.into_bytes())
        }
    }
}

fn collect_dir(root: &Path, prefix: &str, out: &mut Vec<(String, Vec<u8>)>) -> Result<()> {
    for entry in std::fs::read_dir(root)? {
        let entry = entry?;
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().to_string();
        if path.is_dir() {
            collect_dir(&path, &format!("{prefix}{name}/"), out)?;
        } else {
            out.push((format!("{prefix}{name}"), std::fs::read(&path)?));
        }
    }
    Ok(())
}

fn sanitize_stem(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| if matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|') { '_' } else { c })
        .collect();
    let cleaned = cleaned.trim().to_string();
    if cleaned.is_empty() { "chart".to_string() } else { cleaned }
}

fn count_notes(text: &str) -> usize {
    let Ok(value) = serde_json::from_str::<Value>(text) else {
        return 0;
    };
    value
        .get("judgeLineList")
        .and_then(Value::as_array)
        .map(|lines| {
            lines
                .iter()
                .map(|line| {
                    ["notesAbove", "notesBelow"]
                        .iter()
                        .map(|key| line.get(*key).and_then(Value::as_array).map_or(0, Vec::len))
                        .sum::<usize>()
                })
                .sum()
        })
        .unwrap_or(0)
}

/// 从文件夹、zip/pez 或单个 JSON 里找出第一张 Rizline 谱面。
fn read_rizline_chart(path: &Path) -> Result<dps::rizline::Chart> {
    if path.is_file() {
        let bytes = std::fs::read(path)?;
        if bytes.starts_with(b"PK") {
            let mut archive = zip::ZipArchive::new(Cursor::new(bytes))?;
            for i in 0..archive.len() {
                let mut file = archive.by_index(i)?;
                if file.is_dir() {
                    continue;
                }
                let name = file.name().to_string();
                if !could_be_chart(&name) {
                    continue;
                }
                let mut data = Vec::new();
                file.read_to_end(&mut data)?;
                if let Some(chart) = parse_rizline_bytes(&data) {
                    return Ok(chart);
                }
            }
        } else if let Some(chart) = parse_rizline_bytes(&bytes) {
            return Ok(chart);
        }
    } else if path.is_dir() {
        let mut list: Vec<(String, PathBuf)> = Vec::new();
        collect_paths(path, path, &mut list)?;
        list.sort_by(|a, b| a.0.cmp(&b.0));
        for (name, file) in list {
            if !could_be_chart(&name) {
                continue;
            }
            let Ok(bytes) = std::fs::read(&file) else {
                continue;
            };
            if let Some(chart) = parse_rizline_bytes(&bytes) {
                return Ok(chart);
            }
        }
    }
    bail!("无法识别为 Rizline 谱面：{}", path.display())
}

fn collect_paths(root: &Path, dir: &Path, out: &mut Vec<(String, PathBuf)>) -> Result<()> {
    for entry in std::fs::read_dir(dir)? {
        let entry = entry?;
        let p = entry.path();
        if p.is_dir() {
            collect_paths(root, &p, out)?;
        } else {
            let rel = p
                .strip_prefix(root)
                .map(|r| r.to_string_lossy().replace('\\', "/"))
                .unwrap_or_else(|_| p.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default());
            out.push((rel, p));
        }
    }
    Ok(())
}

fn could_be_chart(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    lower.ends_with(".json") || lower.ends_with(".rizline") || !lower.contains('.')
}

fn parse_rizline_bytes(bytes: &[u8]) -> Option<dps::rizline::Chart> {
    let value: Value = serde_json::from_slice(bytes).ok()?;
    value.get("bPM")?;
    value.get("themes")?;
    value.get("challengeTimes")?;
    serde_json::from_value(value).ok()
}
