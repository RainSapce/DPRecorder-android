//! 谱面导入校验：把任意文件 / 目录 / 压缩包严格验成一份可游玩的谱面。
//!
//! 游戏里 `fs::load_info` 是「容错读信息」：找不到 `info.*` 就退回默认 `ChartInfo`，
//! 单文件又会被 `fs_from_file` 包成 `SingleFileSystem`，于是随手一张图片、一个空文本
//! 甚至损坏的 zip 都可能被当成谱面导入。这里相反，任何不合法的输入都**明确拒绝**并给出
//! 能直接显示给用户的具体原因；通过时除了元信息还返回格式、版本、判定线数、按键数和时长，
//! 让桌面端（`parse_chart`）和 Android（`probeChart`）共享同一套判定口径。

use anyhow::{bail, Context, Result};
use serde::{Deserialize, Serialize};
use std::io::Cursor;

use crate::{
    bin::{BinaryData, BinaryReader},
    core::{Chart, ChartExtra},
    fs::{self, detect_chart_format, human_size, FileSystem, MAX_CHART_FILE_SIZE, MAX_CHART_NOTES},
    info::{ChartFormat, ChartInfo},
    parse::{self, RizlineOptions},
};

/// 一份通过校验、可以直接交给引擎装载的谱面。
#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ChartValidation {
    /// 供界面显示 / 填写草稿的元信息，与游玩时读到的完全一致。
    pub info: ChartInfo,
    /// 小写格式名：`rpe` / `pec` / `pgr` / `pbc` / `rizline`。
    pub format: String,
    /// 格式版本：PGR 的 `formatVersion`、RPE 的 `RPEVersion`；其余格式没有显式版本号。
    pub format_version: Option<i64>,
    /// 判定线数量。
    pub lines: usize,
    /// 按键数量（长按算一个）。
    pub notes: usize,
    /// 最后一个按键结束的时刻（秒）。
    pub duration: f64,
    /// 实际读到的信息文件名（如 `info.yml` / `info.txt`）。
    pub info_file: String,
    /// 实际解析的谱面文件名（如 `chart.json`）。
    pub chart_file: String,
    /// 不影响游玩但值得提醒的缺失项（无音乐、无曲绘、难度未填等）。
    pub warnings: Vec<String>,
}

// `ChartInfo` 没有实现 Debug，这里手写一份摘要，方便测试里 `.unwrap()` / `.unwrap_err()`。
impl std::fmt::Debug for ChartValidation {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ChartValidation")
            .field("name", &self.info.name)
            .field("format", &self.format)
            .field("format_version", &self.format_version)
            .field("lines", &self.lines)
            .field("notes", &self.notes)
            .field("duration", &self.duration)
            .field("info_file", &self.info_file)
            .field("chart_file", &self.chart_file)
            .field("warnings", &self.warnings)
            .finish()
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PgrHeader {
    #[serde(rename = "formatVersion")]
    format_version: u32,
    #[serde(rename = "judgeLineList")]
    judge_line_list: Vec<serde_json::Value>,
}

#[derive(Deserialize)]
struct RpeHeader {
    #[serde(rename = "META")]
    meta: RpeMeta,
    #[serde(rename = "BPMList")]
    bpm_list: Vec<serde_json::Value>,
    #[serde(rename = "judgeLineList")]
    judge_line_list: Vec<serde_json::Value>,
}

#[derive(Deserialize)]
struct RpeMeta {
    #[serde(rename = "RPEVersion")]
    version: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RizHeader {
    #[serde(rename = "bPM")]
    bpm: f64,
    lines: Vec<serde_json::Value>,
}

fn format_name(format: &ChartFormat) -> &'static str {
    match format {
        ChartFormat::Rpe => "rpe",
        ChartFormat::Pec => "pec",
        ChartFormat::Pgr => "pgr",
        ChartFormat::Pbc => "pbc",
        ChartFormat::Rizline => "rizline",
    }
}

/// 严格校验一个谱面源（目录 / `.pez` / `.zip` / 散装谱面文件）。
///
/// 失败时的 `anyhow::Error` 用 `{:#}` 打印就是完整的中文原因链。
pub async fn validate_chart(fs: &mut dyn FileSystem) -> Result<ChartValidation> {
    let root = fs.list_root().context("读不到内容（不是有效的压缩包或目录）")?;
    if root.is_empty() {
        bail!("文件为空或压缩包里没有内容");
    }

    // 1) 元数据：必须有信息文件，且能按对应格式解析。
    let (mut info, info_file) = fs::load_info_strict(fs).await?;

    // 2) 定位谱面文件：优先信信息文件点名的那一份，否则在包根找。
    let chart_file = if !info.chart.trim().is_empty() {
        info.chart.trim().to_owned()
    } else {
        root.iter()
            .filter(|name| {
                name.rsplit_once('.')
                    .is_some_and(|(_, ext)| matches!(ext.to_ascii_lowercase().as_str(), "json" | "pec" | "pgr" | "pbc"))
            })
            .cloned()
            .next()
            .context("缺少谱面文件（需要 .json / .pec / .pgr / .pbc）")?
    };
    info.chart = chart_file.clone();
    if !fs.exists(&chart_file).await? {
        bail!("谱面信息里指定的谱面文件不存在：{chart_file}");
    }
    let size = fs.file_size(&chart_file).await?;
    if size == 0 {
        bail!("谱面文件为空：{chart_file}");
    }
    if size > MAX_CHART_FILE_SIZE {
        bail!(
            "谱面文件过大：{}（上限 {}）",
            human_size(size),
            human_size(MAX_CHART_FILE_SIZE)
        );
    }
    let bytes = fs
        .load_file(&chart_file)
        .await
        .with_context(|| format!("读不出谱面文件：{chart_file}"))?;
    if bytes.is_empty() {
        bail!("谱面文件为空：{chart_file}");
    }

    // 3) 按内容判格式，和信息文件里声明的格式核对。
    let format = detect_chart_format(&bytes);
    if let Some(declared) = &info.format {
        if format_name(declared) != format_name(&format) {
            bail!(
                "格式不兼容：信息文件声明的是 {}，谱面文件内容却是 {}",
                format_name(declared),
                format_name(&format)
            );
        }
    }
    info.format = Some(format.clone());

    // 4) 检查必要结构、格式版本，并真正把整份谱面解析一遍。
    let text = std::str::from_utf8(&bytes).ok().map(|it| it.trim_start_matches('\u{feff}'));
    let (chart, format_version): (Chart, Option<i64>) = match format {
        ChartFormat::Pgr => {
            let text = text.context("Phigros 谱面不是 UTF-8 文本，文件可能已损坏")?;
            let header: PgrHeader = serde_json::from_str(text)
                .context("Phigros 谱面 JSON 语法错误或缺少 formatVersion / judgeLineList")?;
            if !(1..=3).contains(&header.format_version) {
                bail!(
                    "不支持的 Phigros 谱面格式版本：{}（支持 1 / 2 / 3）",
                    header.format_version
                );
            }
            if header.judge_line_list.is_empty() {
                bail!("Phigros 谱面里没有判定线（judgeLineList 为空）");
            }
            let chart = parse::parse_phigros(text, ChartExtra::default())
                .context("Phigros 谱面内容解析失败（事件或按键字段缺失 / 类型错误）")?;
            (chart, Some(header.format_version as i64))
        }
        ChartFormat::Rpe => {
            let text = text.context("RPE 谱面不是 UTF-8 文本，文件可能已损坏")?;
            let header: RpeHeader = serde_json::from_str(text)
                .context("RPE 谱面 JSON 语法错误或缺少 META.RPEVersion / BPMList / judgeLineList")?;
            if !(1..=999).contains(&header.meta.version) {
                bail!("不支持的 RPE 谱面格式版本：{}", header.meta.version);
            }
            if header.bpm_list.is_empty() {
                bail!("RPE 谱面缺少 BPMList（BPM 列表为空）");
            }
            if header.judge_line_list.is_empty() {
                bail!("RPE 谱面里没有判定线（judgeLineList 为空）");
            }
            let chart = parse::parse_rpe(text, fs, ChartExtra::default())
                .await
                .context("RPE 谱面内容解析失败（事件或按键字段缺失 / 类型错误）")?;
            (chart, Some(header.meta.version as i64))
        }
        ChartFormat::Rizline => {
            let text = text.context("Rizline 谱面不是 UTF-8 文本，文件可能已损坏")?;
            let header: RizHeader = serde_json::from_str(text)
                .context("Rizline 谱面 JSON 语法错误或缺少 bPM / lines")?;
            if !header.bpm.is_finite() || header.bpm <= 0. {
                bail!("Rizline 谱面 BPM 非法：{}", header.bpm);
            }
            if header.lines.is_empty() {
                bail!("Rizline 谱面里没有判定线（lines 为空）");
            }
            let chart = parse::parse_rizline(
                &bytes,
                ChartExtra::default(),
                RizlineOptions { offset: info.offset, ..Default::default() },
            )
            .context("Rizline 谱面内容解析失败（线段或按键字段缺失 / 类型错误）")?;
            (chart, None)
        }
        ChartFormat::Pec => {
            let text = text.context("PEC 谱面不是 UTF-8 文本，文件可能已损坏")?;
            let has_bpm = text.lines().any(|line| {
                let line = line.trim_start_matches('\u{feff}').trim_start();
                line.split_whitespace().next() == Some("bp")
            });
            let has_line = text.lines().any(|line| {
                let line = line.trim_start_matches('\u{feff}').trim_start();
                line.split_whitespace().next() == Some("cv")
            });
            if !has_bpm || !has_line {
                bail!(
                    "PEC 谱面内容解析失败：缺少必要的 {} 指令",
                    if !has_bpm && !has_line { "bp 和 cv" } else if !has_bpm { "bp（BPM）" } else { "cv（判定线）" }
                );
            }
            let chart = parse::parse_pec(text, ChartExtra::default())
                .context("PEC 谱面内容解析失败（指令参数缺失或格式不兼容）")?;
            (chart, None)
        }
        ChartFormat::Pbc => {
            let mut reader = BinaryReader::new(Cursor::new(bytes.as_slice()));
            let chart: Chart = reader.read().context("二进制谱面（PBC）损坏或版本不兼容")?;
            if reader.0.position() as usize != bytes.len() {
                bail!("二进制谱面（PBC）尾部有无法识别的数据，文件可能已损坏");
            }
            (chart, None)
        }
    };

    // 5) 真正的谱面内容：判定线、按键、时间都必须有效且可用。
    let lines = chart.lines.len();
    let notes: usize = chart.lines.iter().map(|it| it.notes.len()).sum();
    if lines == 0 {
        bail!("谱面里没有判定线，不是可游玩的谱面");
    }
    if notes == 0 {
        bail!("谱面里没有任何按键，不是可游玩的谱面");
    }
    if notes > MAX_CHART_NOTES {
        bail!("谱面按键数 {} 超过上限 {}", notes, MAX_CHART_NOTES);
    }
    for (li, line) in chart.lines.iter().enumerate() {
        for note in &line.notes {
            if !note.time.is_finite() {
                bail!("第 {} 条判定线上存在非法按键时间（NaN / 无穷）", li + 1);
            }
            if let crate::core::NoteKind::Hold { end_time, .. } = &note.kind {
                if !end_time.is_finite() || *end_time + 1e-6 < note.time {
                    bail!("第 {} 条判定线上存在非法长按尾端", li + 1);
                }
            }
        }
    }
    let duration = chart.last_note_time();
    if !duration.is_finite() {
        bail!("谱面时长非法");
    }

    // 6) 元数据必要字段：曲名不能留在默认占位值，引用的音乐 / 曲绘 / 难度只提醒不拒绝。
    let mut warnings = Vec::new();
    if info_file.is_empty() {
        // 散装单文件谱面：没有 info.*，曲名退到文件名。
        let stem = chart_file.rsplit_once('.').map(|(s, _)| s).unwrap_or(&chart_file);
        if info.name.trim().is_empty() || info.name.trim() == "UK" {
            info.name = stem.to_owned();
        }
        warnings.push("散装谱面没有信息文件，曲名取文件名".to_owned());
    }
    // 超过 MAX_CHART_META_READ 的谱面在 fix_info 里跳过 META 补名，曲名可能停在默认「UK」，
    // 这种情况只要求非空，并给一条提醒；其余情况占位「UK」说明元数据没填，拒绝。
    if info.name.trim().is_empty() || (info.name.trim() == "UK" && size <= fs::MAX_CHART_META_READ) {
        bail!("谱面信息缺少曲名（name），或信息文件没有可识别的字段");
    }
    if !info.offset.is_finite() {
        bail!("谱面信息里的偏移（offset）不是合法数字");
    }
    if info.music.trim().is_empty() || !fs.exists(&info.music).await.unwrap_or(false) {
        warnings.push("没有找到音乐文件，播放 / 导出将无声".to_owned());
    }
    if info.illustration.trim().is_empty() || !fs.exists(&info.illustration).await.unwrap_or(false) {
        warnings.push("没有找到曲绘图片".to_owned());
    }
    if info.diff == "UK" || info.level.trim().is_empty() {
        warnings.push("谱面信息里的难度未填写".to_owned());
    }

    Ok(ChartValidation {
        info,
        format: format_name(&format).to_owned(),
        format_version,
        lines,
        notes,
        duration,
        info_file,
        chart_file,
        warnings,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fs::ZipFileSystem;
    use std::io::Write;
    use zip::write::SimpleFileOptions;

    fn zip_of(files: &[(&str, &[u8])]) -> Vec<u8> {
        let mut buf = Vec::new();
        {
            let mut writer = zip::ZipWriter::new(Cursor::new(&mut buf));
            for (name, data) in files {
                writer.start_file(*name, SimpleFileOptions::default()).unwrap();
                writer.write_all(data).unwrap();
            }
            writer.finish().unwrap();
        }
        buf
    }

    fn info_yml() -> &'static [u8] {
        b"name: Test\ndifficulty: 15.0\nlevel: IN Lv.15\ncharter: Tester\nchart: chart.json\nmusic: song.ogg\n"
    }

    const MINIMAL_PGR: &[u8] = br#"{"formatVersion":3,"offset":0,"judgeLineList":[{"bpm":120,"judgeLineDisappearEvents":[],"judgeLineRotateEvents":[],"judgeLineMoveEvents":[],"speedEvents":[],"notesAbove":[{"time":0,"type":1,"positionX":0,"holdTime":0,"speed":1,"floorPosition":0}],"notesBelow":[]}]}"#;

    fn run<F: std::future::Future>(f: F) -> F::Output {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(f)
    }

    async fn check(files: &[(&str, &[u8])]) -> Result<ChartValidation> {
        let mut fs = ZipFileSystem::new(zip_of(files))?;
        validate_chart(&mut fs).await
    }

    #[test]
    fn rejects_empty_archive() {
        run(async {
            let err = check(&[]).await.unwrap_err();
            assert!(format!("{err:#}").contains("空"), "{err:#}");
        });
    }

    #[test]
    fn rejects_random_non_chart_text() {
        run(async {
            let err = check(&[("readme.txt", b"hello world, not a chart at all")]).await.unwrap_err();
            assert!(format!("{err:#}").contains("信息文件"), "{err:#}");
        });
    }

    #[test]
    fn rejects_broken_info_file() {
        run(async {
            let err = check(&[("info.yml", b"name: [unclosed"), ("chart.json", MINIMAL_PGR)])
                .await
                .unwrap_err();
            assert!(format!("{err:#}").contains("信息文件"), "{err:#}");
        });
    }

    #[test]
    fn rejects_empty_chart_file() {
        run(async {
            let err = check(&[("info.yml", info_yml()), ("chart.json", b"")]).await.unwrap_err();
            assert!(format!("{err:#}").contains("谱面文件为空"), "{err:#}");
        });
    }

    #[test]
    fn rejects_broken_chart_json() {
        run(async {
            let err = check(&[("info.yml", info_yml()), ("chart.json", b"File size exceeded the configured limit of 20 MB.")])
                .await
                .unwrap_err();
            assert!(format!("{err:#}").contains("解析失败"), "{err:#}");
        });
    }

    #[test]
    fn rejects_unsupported_pgr_version() {
        run(async {
            let bad = br#"{"formatVersion":99,"offset":0,"judgeLineList":[{"bpm":120}]}"#;
            let err = check(&[("info.yml", info_yml()), ("chart.json", bad)]).await.unwrap_err();
            assert!(format!("{err:#}").contains("格式版本"), "{err:#}");
        });
    }

    #[test]
    fn rejects_chart_without_notes() {
        run(async {
            let empty = br#"{"formatVersion":3,"offset":0,"judgeLineList":[{"bpm":120,"judgeLineDisappearEvents":[],"judgeLineRotateEvents":[],"judgeLineMoveEvents":[],"speedEvents":[],"notesAbove":[],"notesBelow":[]}]}"#;
            let err = check(&[("info.yml", info_yml()), ("chart.json", empty)]).await.unwrap_err();
            assert!(format!("{err:#}").contains("没有任何按键"), "{err:#}");
        });
    }

    #[test]
    fn accepts_valid_pgr_with_bom() {
        run(async {
            let mut bom = vec![0xEF, 0xBB, 0xBF];
            bom.extend_from_slice(MINIMAL_PGR);
            let info = b"name: Test\ndifficulty: 15.0\nlevel: IN Lv.15\nchart: chart.json\n";
            let v = check(&[("info.yml", info), ("chart.json", &bom)]).await.unwrap();
            assert_eq!(v.format, "pgr");
            assert_eq!(v.format_version, Some(3));
            assert_eq!(v.notes, 1);
            assert_eq!(v.lines, 1);
            assert_eq!(v.info.name, "Test");
            assert!(v.warnings.iter().any(|w| w.contains("音乐")));
        });
    }

    #[test]
    fn rejects_mismatched_declared_format() {
        run(async {
            let info = b"name: Test\nchart: chart.json\nformat: rpe\n";
            let err = check(&[("info.yml", info), ("chart.json", MINIMAL_PGR)]).await.unwrap_err();
            assert!(format!("{err:#}").contains("格式不兼容"), "{err:#}");
        });
    }

    #[test]
    fn accepts_standalone_chart_file() {
        run(async {
            let mut fs = crate::fs::SingleFileSystem::new("chart.json", MINIMAL_PGR.to_vec());
            let v = validate_chart(&mut fs).await.unwrap();
            assert_eq!(v.format, "pgr");
            assert_eq!(v.notes, 1);
            assert_eq!(v.info.name, "chart");
            assert!(v.info_file.is_empty());
        });
    }

    #[test]
    fn rejects_standalone_non_chart_file() {
        run(async {
            let mut fs = crate::fs::SingleFileSystem::new("notes.json", br#"{"hello":"world"}"#.to_vec());
            let err = validate_chart(&mut fs).await.unwrap_err();
            assert!(format!("{err:#}").contains("JSON"), "{err:#}");
        });
    }
}
