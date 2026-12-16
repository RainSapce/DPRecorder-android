//! 分数计算器的后端（从桌面端 `DPR/src-tauri/src/score_calc.rs` 搬来，去掉 tauri 包装）。
//!
//! 计算本身在 `dps::score`（引擎侧）：这里只负责把谱面读出来、把结果写回一个**新的谱面包**。
//! 写进去的是包根上的 `strategy.json`，引擎在 AUTOPLAY 下按它出分（见 `DPS/dps/src/score.rs`）。

use std::collections::HashMap;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};
use dps::{
    fs::{self},
    info::ChartInfo,
    score::{PlannedNote, ScoreStrategy, StrategyOption},
    scene::GameScene,
};
use serde::{Deserialize, Serialize};

/// 谱面信息栏要显示的内容。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ScoreChartInfo {
    pub path: String,
    pub info: ChartInfo,
    pub tap: u32,
    pub hold: u32,
    pub drag: u32,
    pub flick: u32,
    pub total: u32,
}

/// 写谱面时前端回传的候选策略（只带落盘需要的字段）。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StrategyInput {
    pub name: String,
    pub note_count: u32,
    #[serde(default)]
    pub counts: [u32; 4],
    #[serde(default)]
    pub max_combo: u32,
    #[serde(default)]
    pub notes: Vec<PlannedNote>,
}

async fn open(path: &str) -> Result<(ChartInfo, dps::core::Chart)> {
    let path = PathBuf::from(path);
    let mut fs = fs::fs_from_file(&path).with_context(|| format!("读取谱面失败：{}", path.display()))?;
    let info = fs::load_info(&mut *fs).await?;
    let config = dps::config::Config::default();
    let (chart, _) = GameScene::load_chart_no_textures(&mut *fs, &info, &config).await?;
    Ok((info, chart))
}

async fn probe(path: &str) -> Result<ScoreChartInfo> {
    let (info, chart) = open(path).await?;
    let counts = dps::score::note_counts(&chart);
    Ok(ScoreChartInfo {
        path: path.to_string(),
        info,
        tap: counts.tap,
        hold: counts.hold,
        drag: counts.drag,
        flick: counts.flick,
        total: counts.total,
    })
}

/// 把一串可能不 `Send` 的 future 在一个新开的 current-thread 运行时上跑完（阻塞调用方线程）。
pub fn block_on<T>(f: impl std::future::Future<Output = Result<T>>) -> Result<T> {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .context("创建本地运行时失败")?
        .block_on(f)
}

pub fn probe_sync(path: String) -> Result<ScoreChartInfo> {
    block_on(probe(&path))
}

async fn plan(path: &str, score_total: u32, target_score: u32, limit: usize) -> Result<Vec<StrategyOption>> {
    let (info, chart) = open(path).await?;
    let total = if score_total == 0 { info.score_total } else { score_total };
    Ok(dps::score::plan(&chart, info.berry_hold, total, target_score, limit))
}

pub fn plan_sync(path: String, score_total: u32, target_score: u32, limit: usize) -> Result<Vec<StrategyOption>> {
    block_on(plan(&path, score_total, target_score, limit))
}

async fn write_to(source: &str, option: StrategyInput, score_total: u32, target_score: u32, out_dir: &str) -> Result<String> {
    let source = PathBuf::from(source);
    if !source.exists() {
        anyhow::bail!("谱面不存在：{}", source.display());
    }
    let stem = source
        .file_stem()
        .map(|it| it.to_string_lossy().to_string())
        .unwrap_or_else(|| "chart".to_string());
    let dir = PathBuf::from(out_dir);
    std::fs::create_dir_all(&dir)?;
    let [perfect, good, bad, miss] = option.counts;
    let dest = dir.join(format!(
        "{stem}.{target_score}.({perfect}.{good}.{}.{}).pez",
        bad + miss,
        option.max_combo
    ));
    let strategy = ScoreStrategy {
        version: 1,
        name: option.name,
        score_total,
        target_score,
        note_count: option.note_count,
        notes: option.notes,
    };
    let json = serde_json::to_string_pretty(&strategy)?;
    write_package(&source, &json, &dest)?;
    Ok(dest.to_string_lossy().to_string())
}

pub fn write_sync(
    source: String,
    option: StrategyInput,
    score_total: u32,
    target_score: u32,
    out_dir: String,
) -> Result<String> {
    block_on(write_to(&source, option, score_total, target_score, &out_dir))
}

/// 复制一张谱面包，并在包根放上 `strategy.json`。
///
/// `.pez` / `.zip` 用 `dps::fs::update_zip` 改写；摊开的目录先收成条目再用 stored zip 打包。
fn write_package(source: &Path, json: &str, dest: &Path) -> Result<()> {
    if source.is_dir() {
        let mut files: Vec<(String, Vec<u8>)> = Vec::new();
        collect_dir(source, "", &mut files)?;
        files.push((dps::score::STRATEGY_FILE.to_string(), json.as_bytes().to_vec()));
        crate::dpe::jni::write_pez(dest, &files)?;
        return Ok(());
    }
    let bytes = std::fs::read(source)?;
    let mut archive = fs::open_zip(bytes)?;
    let patches = HashMap::from([(dps::score::STRATEGY_FILE.to_string(), json.as_bytes().to_vec())]);
    let out = fs::update_zip(&mut archive, patches)?;
    std::fs::write(dest, out)?;
    Ok(())
}

fn collect_dir(root: &Path, prefix: &str, out: &mut Vec<(String, Vec<u8>)>) -> Result<()> {
    for entry in std::fs::read_dir(root)? {
        let entry = entry?;
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().to_string();
        if path.is_dir() {
            collect_dir(&path, &format!("{prefix}{name}/"), out)?;
        } else if !(prefix.is_empty() && name == dps::score::STRATEGY_FILE) {
            out.push((format!("{prefix}{name}"), std::fs::read(&path)?));
        }
    }
    Ok(())
}
