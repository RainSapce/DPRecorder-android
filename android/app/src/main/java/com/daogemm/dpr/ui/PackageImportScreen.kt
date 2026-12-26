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
import com.daogemm.dpr.chart.IncomingFile
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.storage.DprPaths
import com.daogemm.dpr.storage.rememberStorageGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** 1.4.0 新增的两个转谱页（桌面端 `BerryImportView.vue` / `PjskImportView.vue`）。 */
enum class PackageKind(val title: String, val dir: String, val hint: String) {
    BERRY("Berry 导入", "dpe/berry", "把 Berry Melody 的谱面文本 / 谱面包转成 Phira 谱面（chart.pec + info.yml）"),
    PJSK("Pjsk 导入", "dpe/pjsk", "把 Project SEKAI 的谱面包（manifest.json + score.json）转成 Phira 谱面"),
}

@Composable
fun BerryImportScreen(onTab: (String) -> Unit) = PackageImportScreen(PackageKind.BERRY, onTab)

@Composable
fun PjskImportScreen(onTab: (String) -> Unit) = PackageImportScreen(PackageKind.PJSK, onTab)

private data class PackageEntry(
    val index: Int,
    val title: String,
    val artist: String,
    val charter: String,
    val difficulty: String,
    val level: Double,
    val notes: Int,
    val duration: Double,
    val bpm: Double,
)

@Composable
private fun PackageImportScreen(kind: PackageKind, onTab: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 默认值与桌面端 OPTION_DEFAULTS 一致
    var lineY by remember { mutableStateOf("0.12") }
    var speed by remember { mutableStateOf("2.7") }
    var width by remember { mutableStateOf("1") }
    var dragWidth by remember { mutableStateOf("1") }
    var level by remember { mutableStateOf("0") }
    var delay by remember { mutableStateOf("0") }

    var inputPath by remember { mutableStateOf<String?>(null) }
    var charts by remember { mutableStateOf<List<PackageEntry>>(emptyList()) }
    var selectedIndex by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var outputs by remember { mutableStateOf<List<File>>(emptyList()) }

    val storage = rememberStorageGate()
    storage.onDenied = { message = it }

    suspend fun refreshOutputs() {
        outputs = withContext(Dispatchers.IO) {
            DprPaths.outDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".pez", ignoreCase = true) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }
    LaunchedEffect(Unit) { refreshOutputs() }

    fun open(path: String) {
        inputPath = path
        charts = emptyList()
        message = null
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    if (kind == PackageKind.BERRY) NativeEngine.probeBerry(path) else NativeEngine.probePjsk(path)
                }.getOrNull()
            }
            val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (o == null) {
                message = "读不出这份谱面"
                return@launch
            }
            if (o.has("error")) {
                message = "解析失败：${o.optString("error").take(160)}"
                return@launch
            }
            val arr = o.optJSONArray("charts")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { e ->
                    PackageEntry(
                        index = e.optInt("index", i),
                        title = e.optString("title").ifBlank { e.optString("file") },
                        artist = e.optString("artist"),
                        charter = e.optString("charter"),
                        difficulty = e.optString("difficulty"),
                        level = e.optDouble("level", 0.0),
                        notes = e.optInt("notes"),
                        duration = e.optDouble("duration"),
                        bpm = e.optDouble("bpm"),
                    )
                }
            }
            charts = list
            selectedIndex = 0
            if (list.isEmpty()) message = "这个文件里没有能转换的谱面"
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyInputToCache(context, uri) }
            if (copied == null) message = "读不到选中的文件" else open(copied.absolutePath)
        }
    }

    fun convert() {
        val path = inputPath ?: return
        val target = charts.getOrNull(selectedIndex) ?: return
        if (busy) return
        storage.run { dir ->
            busy = true
            message = null
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        if (kind == PackageKind.BERRY) {
                            NativeEngine.convertBerry(
                                path = path,
                                chart = target.index,
                                outputDir = dir.absolutePath,
                                lineY = lineY.toFloatOrNull() ?: 0.12f,
                                speed = speed.toFloatOrNull() ?: 2.7f,
                                width = width.toFloatOrNull() ?: 1f,
                                level = level.toFloatOrNull() ?: 0f,
                                delay = delay.toFloatOrNull() ?: 0f,
                            )
                        } else {
                            NativeEngine.convertPjsk(
                                path = path,
                                chart = target.index,
                                outputDir = dir.absolutePath,
                                lineY = lineY.toFloatOrNull() ?: 0.12f,
                                speed = speed.toFloatOrNull() ?: 2.7f,
                                width = width.toFloatOrNull() ?: 1f,
                                dragWidth = dragWidth.toFloatOrNull() ?: 1f,
                                level = level.toFloatOrNull() ?: 0f,
                                delay = delay.toFloatOrNull() ?: 0f,
                            )
                        }
                    }.getOrNull()
                }
                busy = false
                val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                message = when {
                    o == null -> "转换失败（native 调用异常）"
                    o.has("error") -> "转换失败：${o.optString("error").take(160)}"
                    else -> "已生成 ${o.optString("name")}.pez（${o.optInt("notes")} 键）→ ${DprPaths.DISPLAY_OUT}"
                }
                refreshOutputs()
            }
        }
    }

    DprScaffold(
        part = Part.Editor,
        activeTab = kind.title,
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgBase)) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        message ?: if (charts.isEmpty()) "先选择谱面文件" else "已选：${charts.getOrNull(selectedIndex)?.title ?: ""}",
                        color = if (message != null && message!!.startsWith("转换") && message!!.contains("失败")) Phi.Error else Phi.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    DprButton("转换并生成 .pez", { convert() }, accent = true, enabled = !busy && charts.isNotEmpty())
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
            Text(kind.title, color = Phi.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            DprHint(kind.hint)

            DprGroup("输入") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DprButton("选择文件", { picker.launch(arrayOf("*/*")) }, accent = inputPath == null)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        inputPath?.substringAfterLast('/') ?: "未选择",
                        color = if (inputPath == null) Phi.TextCaption else Phi.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (charts.isNotEmpty()) {
                DprGroup("谱面（${charts.size} 张）") {
                    charts.forEachIndexed { i, entry ->
                        val active = i == selectedIndex
                        if (i > 0) DprHairline(Modifier.background(Phi.Border1))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 58.dp)
                                .background(if (active) Phi.Hover else Phi.BgBase.copy(alpha = 0f))
                                .border(if (active) 1.dp else 0.dp, if (active) Phi.Accent else Phi.Border2, RectangleShape)
                                .clickable { selectedIndex = i }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${entry.title}  [${entry.difficulty}]",
                                    color = Phi.Text,
                                    fontSize = 14.sp,
                                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "定数 ${"%.1f".format(entry.level)}  ·  ${entry.notes} 键  ·  ${"%.0f".format(entry.duration)}s  ·  BPM ${"%.0f".format(entry.bpm)}" +
                                        if (entry.charter.isNotBlank()) "  ·  ${entry.charter}" else "",
                                    color = Phi.TextCaption,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            if (charts.isNotEmpty()) {
                DprGroup("排版参数") {
                    val cells = buildList {
                        add(CfgCell("判定线高度") {
                            DprTextField(lineY, { lineY = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        })
                        add(CfgCell("按键宽度") {
                            DprTextField(width, { width = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        })
                        if (kind == PackageKind.PJSK) {
                            add(CfgCell("黄键宽度") {
                                DprTextField(dragWidth, { dragWidth = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                            })
                        }
                        add(CfgCell("按键流速") {
                            DprTextField(speed, { speed = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        })
                        add(CfgCell("难度定数") {
                            DprTextField(level, { level = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        })
                        add(CfgCell("延迟（毫秒）") {
                            DprTextField(delay, { delay = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                        })
                    }
                    DprConfigGrid(cells = cells, preferColumns = 3)
                }
            }

            DprGroup("输出 · ${DprPaths.DISPLAY_OUT}") {
                if (outputs.isEmpty()) {
                    Text(
                        "转换过的谱面会出现在 ${DprPaths.DISPLAY_OUT}",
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

/** 把 SAF 选中的文件复制到缓存（Rust 只认绝对路径）。 */
internal fun copyInputToCache(context: android.content.Context, uri: Uri): File? = runCatching {
    // 不能只信 uri.lastPathSegment：不少 provider 给的是数字 id，扩展名丢了原生就认不出格式。
    val name = IncomingFile.displayName(context, uri)
        .ifBlank { "input_${System.currentTimeMillis()}.bin" }
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
    val target = File(context.cacheDir, "dpe_in/$name")
    target.parentFile?.mkdirs()
    context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { input.copyTo(it) }
    } ?: return null
    target
}.getOrNull()
