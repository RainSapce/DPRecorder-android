package com.daogemm.dpr.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.storage.DprPaths
import com.daogemm.dpr.storage.rememberStorageGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/**
 * 分数计算器（桌面端 1.4.0 `ScoreCalcView.vue`）：
 * 导入一张谱面，按「指定分数」反推一套判定策略（漏几颗 / 几颗 Good / 断在哪一段），
 * 选一条写进新的谱面包（包根 `strategy.json`，只有 AUTOPLAY 读它）。
 *
 * 计算在引擎侧 `dps::score`（经 `NativeEngine.scoreCalc*` 暴露）。
 */
@Composable
fun ScoreCalcScreen(onTab: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = rememberStorageGate()

    var inputPath by remember { mutableStateOf<String?>(null) }
    var infoName by remember { mutableStateOf("") }
    var infoDifficulty by remember { mutableStateOf("") }
    var counts by remember { mutableStateOf(intArrayOf(0, 0, 0, 0)) }
    var totalNotes by remember { mutableStateOf(0) }

    var totalScore by remember { mutableStateOf("1000000") }
    var targetScore by remember { mutableStateOf("900000") }
    var limit by remember { mutableStateOf("8") }

    var strategies by remember { mutableStateOf<List<StrategyRow>>(emptyList()) }
    var selected by remember { mutableIntStateOf(-1) }
    var computedTotal by remember { mutableIntStateOf(1000000) }
    var computedTarget by remember { mutableIntStateOf(900000) }

    var probing by remember { mutableStateOf(false) }
    var computing by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var outputs by remember { mutableStateOf<List<File>>(emptyList()) }
    storage.onDenied = { message = it }

    suspend fun refreshOutputs() {
        outputs = withContext(Dispatchers.IO) {
            DprPaths.outDir.listFiles()?.filter { it.isFile && it.name.endsWith(".pez", true) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }
    LaunchedEffect(Unit) { refreshOutputs() }

    fun probe(path: String) {
        inputPath = path
        strategies = emptyList()
        selected = -1
        message = null
        probing = true
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching { NativeEngine.scoreCalcProbe(path) }.getOrNull()
            }
            probing = false
            val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (o == null) {
                message = "读不出这份谱面"
                inputPath = null
                return@launch
            }
            if (o.has("error")) {
                message = "读取失败：${o.optString("error").take(160)}"
                inputPath = null
                return@launch
            }
            val info = o.optJSONObject("info")
            infoName = info?.optString("name")?.ifBlank { path.substringAfterLast('/') } ?: path.substringAfterLast('/')
            infoDifficulty = info?.optString("difficulty")?.ifBlank { null }
                ?: listOf(info?.optString("diff"), info?.optString("level")).filterNotNull().joinToString(" ").trim()
            counts = intArrayOf(o.optInt("tap"), o.optInt("hold"), o.optInt("drag"), o.optInt("flick"))
            totalNotes = o.optInt("total").takeIf { it > 0 } ?: counts.sum()
            val declaredTotal = info?.optInt("scoreTotal", 0)?.takeIf { it > 0 } ?: 1000000
            totalScore = declaredTotal.toString()
            targetScore = (declaredTotal * 0.9).roundToInt().toString()
            computedTotal = declaredTotal
            computedTarget = declaredTotal * 9 / 10
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyInputToCache(context, uri) }
            if (copied == null) message = "读不到选中的文件" else probe(copied.absolutePath)
        }
    }

    fun compute() {
        val path = inputPath ?: return
        if (computing) return
        val total = totalScore.toIntOrNull()?.coerceAtLeast(1) ?: 1000000
        val target = targetScore.toIntOrNull()?.coerceAtLeast(0) ?: 900000
        val lim = (limit.toIntOrNull() ?: 8).coerceIn(1, 24)
        computing = true
        message = null
        selected = -1
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching { NativeEngine.scoreCalcPlan(path, total, target, lim) }.getOrNull()
            }
            computing = false
            computedTotal = total
            computedTarget = target
            if (raw == null) {
                message = "计算失败"
                return@launch
            }
            val arr = runCatching { JSONArray(raw) }.getOrNull()
            if (arr == null) {
                val o = runCatching { JSONObject(raw) }.getOrNull()
                message = o?.optString("error")?.let { "计算失败：${it.take(160)}" } ?: "计算失败"
                return@launch
            }
            val list = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val c = o.optJSONArray("counts")
                StrategyRow(
                    name = o.optString("name"),
                    displayed = o.optInt("displayed"),
                    counts = IntArray(4) { k -> c?.optInt(k) ?: 0 },
                    maxCombo = o.optInt("maxCombo"),
                    noteCount = o.optInt("noteCount"),
                    accuracy = o.optDouble("accuracy", 0.0),
                    notesJson = o.optJSONArray("notes")?.toString() ?: "[]",
                )
            }
            strategies = list
            if (list.isEmpty()) message = "这组目标分算不出候选策略，换个目标分试试" else selected = 0
        }
    }

    fun write() {
        val path = inputPath ?: return
        val s = strategies.getOrNull(selected) ?: return
        if (writing) return
        storage.run { dir ->
            writing = true
            message = null
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        NativeEngine.scoreCalcWrite(
                            source = path,
                            name = s.name,
                            noteCount = s.noteCount,
                            perfect = s.counts[0],
                            good = s.counts[1],
                            bad = s.counts[2],
                            miss = s.counts[3],
                            maxCombo = s.maxCombo,
                            notesJson = s.notesJson,
                            scoreTotal = computedTotal,
                            targetScore = computedTarget,
                            outputDir = dir.absolutePath,
                        )
                    }.getOrNull()
                }
                writing = false
                val parsed = raw?.let { decodeJsonString(it) }
                val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                message = when {
                    raw == null -> "写入失败（native 调用异常）"
                    raw.trim().startsWith("{") && o?.has("error") == true -> "写入失败：${o.optString("error").take(160)}"
                    else -> "已写入 ${parsed?.substringAfterLast('/') ?: raw.take(120)} → ${DprPaths.DISPLAY_OUT}"
                }
                refreshOutputs()
            }
        }
    }

    DprScaffold(
        part = Part.Editor,
        activeTab = "分数计算器",
        onTab = onTab,
        bottomBar = {
            val current = strategies.getOrNull(selected)
            Column(Modifier.fillMaxWidth().background(Phi.BgBase)) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            probing -> "读取谱面中…"
                            computing -> "计算中…"
                            writing -> "写入中…"
                            message != null -> message!!
                            current != null -> "判定分 ${judgePoints(current, computedTotal)} + 连击分 ${comboPoints(current, computedTotal)}"
                            else -> "导入谱面后计算候选"
                        },
                        color = if (message != null && (message!!.contains("失败") || message!!.contains("读不出"))) Phi.Error else Phi.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    DprButton("计算候选", { compute() }, enabled = inputPath != null && !computing && !probing)
                    Spacer(Modifier.width(8.dp))
                    DprButton("写入谱面", { write() }, accent = true, enabled = current != null && !writing)
                }
            }
        },
    ) { _ ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 20.dp),
        ) {
            Text("分数计算器", color = Phi.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            DprHint("导入一张谱面，按指定分数反推判定策略（漏几颗 / 几颗 Good / 断在哪一段），写进新的谱面包。")

            DprGroup("谱面") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DprButton("选择谱面", { picker.launch(arrayOf("*/*")) }, accent = inputPath == null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            inputPath?.let { infoName.ifBlank { it.substringAfterLast('/') } } ?: "未选择（.pez / .zip 谱面包）",
                            color = if (inputPath == null) Phi.TextCaption else Phi.Text,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (inputPath != null && infoDifficulty.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(infoDifficulty, color = Phi.TextCaption, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
                if (inputPath != null) {
                    DprHairline(Modifier.background(Phi.Border1))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(
                            "TAP" to counts[0], "HOLD" to counts[1], "DRAG" to counts[2],
                            "FLICK" to counts[3], "总按键数" to totalNotes,
                        ).forEach { (label, value) ->
                            Column(Modifier.weight(1f)) {
                                Text("$value", color = Phi.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(2.dp))
                                Text(label, color = Phi.TextCaption, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            DprGroup("参数") {
                DprConfigGrid(
                    cells = listOf(
                        CfgCell("总分") {
                            DprTextField(totalScore, { totalScore = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        },
                        CfgCell("目标分数") {
                            DprTextField(targetScore, { targetScore = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        },
                        CfgCell("候选条数") {
                            DprTextField(limit, { limit = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        },
                    ),
                    preferColumns = 3,
                )
            }

            DprGroup("候选策略") {
                if (strategies.isEmpty()) {
                    Text(
                        if (computing) "计算中…" else "还没有候选策略，点底部「计算候选」生成",
                        color = Phi.TextCaption,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                } else {
                    strategies.forEachIndexed { i, opt ->
                        val active = i == selected
                        if (i > 0) DprHairline(Modifier.background(Phi.Border1))
                        val delta = opt.displayed - computedTarget
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(if (active) Phi.Hover else Phi.BgBase.copy(alpha = 0f))
                                .border(if (active) 1.dp else 0.dp, if (active) Phi.Accent else Phi.Border2, RectangleShape)
                                .clickable { selected = i }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${i + 1}",
                                    color = Phi.TextCaption,
                                    fontSize = 12.sp,
                                    modifier = Modifier.width(24.dp),
                                )
                                Text(
                                    "${opt.displayed}",
                                    color = Phi.Text,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    if (delta == 0) "精确命中" else if (delta > 0) "+$delta" else "$delta",
                                    color = if (delta == 0) Phi.Success else Phi.Accent,
                                    fontSize = 12.sp,
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "Perfect ${opt.counts[0]}  Good ${opt.counts[1]}  Bad+Miss ${opt.counts[2] + opt.counts[3]}  ·  Combo ${opt.maxCombo}/${opt.noteCount}",
                                color = Phi.TextCaption,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (opt.name.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(opt.name, color = Phi.TextTertiary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            DprGroup("输出 · ${DprPaths.DISPLAY_OUT}") {
                if (outputs.isEmpty()) {
                    Text(
                        "写好的谱面包会出现在 ${DprPaths.DISPLAY_OUT}",
                        color = Phi.TextCaption,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                } else {
                    outputs.forEachIndexed { i, f ->
                        if (i > 0) DprHairline(Modifier.background(Phi.Border1))
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                f.name,
                                color = Phi.Text,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            DprTextButton("删除", {
                                f.delete()
                                scope.launch { refreshOutputs() }
                            }, color = Phi.Error)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private data class StrategyRow(
    val name: String,
    val displayed: Int,
    val counts: IntArray,
    val maxCombo: Int,
    val noteCount: Int,
    val accuracy: Double,
    val notesJson: String,
)

private fun judgePoints(opt: StrategyRow, total: Int): Int = (0.9 * total * opt.accuracy).roundToInt()

private fun comboPoints(opt: StrategyRow, total: Int): Int =
    if (opt.noteCount > 0) (0.1 * total * opt.maxCombo / opt.noteCount).roundToInt() else 0

/** Rust 返回的是 `serde_json::to_string(&path)`（带引号的 JSON 字符串），解成纯路径。 */
private fun decodeJsonString(raw: String): String? = runCatching {
    JSONArray("[$raw]").getString(0)
}.getOrNull()
