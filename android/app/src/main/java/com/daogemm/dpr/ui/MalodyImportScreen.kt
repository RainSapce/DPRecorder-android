package com.daogemm.dpr.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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

/**
 * DPE「Malody 导入」页（桌面端 `MalodyImportView.vue`）。
 *
 * 转换本身在 Rust 侧（`dps-android/src/dpe/malody.rs`，与桌面端是同一份实现），这一页只负责
 * 三件事：挑输入、选要转的那张谱面、给四个排版参数。产物统一落到 `/sdcard/DPRecorder/out/`。
 *
 * 输入只有两条路：本页的「选择 .mc / .mcz」，或者在别的应用里**用 DPR 打开**这两种文件
 * （[initialUri] 就是那条路进来的）。手机上没有拖放，也没有可以浏览的谱面库。
 */
@Composable
fun MalodyImportScreen(
    onTab: (String) -> Unit,
    initialUri: android.net.Uri? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 四个排版参数：含义与 DPR「定轨谱面」的同名参数一致，默认取一组常用的定轨排布。
    var lineY by remember { mutableStateOf("0.12") }
    var gap by remember { mutableStateOf("0.18") }
    var speed by remember { mutableStateOf("2.7") }
    var width by remember { mutableStateOf("1") }

    var inputPath by remember { mutableStateOf<String?>(null) }
    var probe by remember { mutableStateOf<MalodyProbe?>(null) }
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
        probe = null
        message = null
        scope.launch {
            val p = withContext(Dispatchers.IO) { runCatching { NativeEngine.probeMalody(path) }.getOrNull() }
            if (p == null) {
                message = "读不出这份 Malody 谱面"
                return@launch
            }
            val o = runCatching { JSONObject(p) }.getOrNull()
            if (o == null || o.has("error")) {
                message = o?.optString("error") ?: "解析失败"
                return@launch
            }
            probe = MalodyProbe.parse(o)
            selectedIndex = 0
        }
    }

    // SAF 选文件：`.mc` 与 `.mcz` 都是「文件」，谱面文件夹走下面的目录选择。
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyToCache(context, uri) }
            if (copied == null) message = "读不到选中的文件"
            else open(copied.absolutePath)
        }
    }

    // 从别的应用「打开 / 分享」进来的谱面：先把 uri 拷进缓存，再走同一条解析流程
    LaunchedEffect(initialUri) {
        val uri = initialUri ?: return@LaunchedEffect
        val copied = withContext(Dispatchers.IO) { copyToCache(context, uri) }
        if (copied == null) message = "读不到分享进来的文件"
        else open(copied.absolutePath)
    }

    DprScaffold(part = Part.Editor, activeTab = "Malody 导入", onTab = onTab) { compact ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
                // ── 输入 ──
                SectionBar("输入")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DprButton("选择 .mc / .mcz", {
                        filePicker.launch(arrayOf("*/*"))
                    }, accent = inputPath == null)
                }
                inputPath?.let {
                    Text(
                        it.substringAfterLast('/'),
                        color = Phi.TextSecondary, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                message?.let {
                    Text(it, color = Phi.Accent, fontSize = 12.sp)
                }

                // ── 包内的谱面 ──
                probe?.let { p ->
                    Spacer(Modifier.height(4.dp))
                    SectionBar("谱面（${p.charts.size} 张）")
                    p.charts.forEachIndexed { i, entry ->
                        val active = i == selectedIndex
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 58.dp)
                                .background(if (active) Phi.BgRaised else Phi.BgSurface)
                                .border(1.dp, if (active) Phi.Accent else Phi.Border2, RectangleShape)
                                .clickable { selectedIndex = i }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${entry.title}  [${entry.version}]",
                                    color = Phi.Text, fontSize = 14.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${entry.modeName}${if (entry.column > 0) " ${entry.column}K" else ""}" +
                                        "  ·  ${entry.notes} 键  ·  ${"%.0f".format(entry.duration)}s  ·  BPM ${"%.0f".format(entry.bpm)}",
                                    color = Phi.TextCaption, fontSize = 11.sp,
                                )
                            }
                            if (entry.mode != 0 && entry.mode != 7) {
                                Text("不支持", color = Phi.Error, fontSize = 11.sp)
                            }
                        }
                    }

                    // ── 参数 ──
                    Spacer(Modifier.height(4.dp))
                    SectionBar("排版参数")
                    ParamGrid(
                        listOf(
                            "判定线高度" to (lineY to { v: String -> lineY = v }),
                            "轨道间距" to (gap to { v: String -> gap = v }),
                            "按键流速" to (speed to { v: String -> speed = v }),
                            "按键宽度" to (width to { v: String -> width = v }),
                        )
                    )

                    Spacer(Modifier.height(6.dp))
                    val target = p.charts.getOrNull(selectedIndex)
                    DprButton(
                        "转换并生成 .pez",
                        onClick = {
                            if (target == null || inputPath == null) return@DprButton
                            busy = true
                            message = null
                            scope.launch {
                                storage.run { dir ->
                                    busy = true
                                    message = null
                                    val result = runCatching {
                                        NativeEngine.convertMalody(
                                            inputPath!!,
                                            selectedIndex,
                                            dir.absolutePath,
                                            lineY.toFloatOrNull() ?: 0.12f,
                                            gap.toFloatOrNull() ?: 0.18f,
                                            speed.toFloatOrNull() ?: 2.7f,
                                            width.toFloatOrNull() ?: 1f,
                                        )
                                    }.getOrNull()
                                    busy = false
                                    val o = result?.let { runCatching { JSONObject(it) }.getOrNull() }
                                    message = when {
                                        o == null -> "转换失败（native 调用异常）"
                                        o.has("error") -> "转换失败：${o.optString("error").take(160)}"
                                        else -> "已生成 ${o.optString("name")}.pez（${o.optInt("notes")} 键）→ ${DprPaths.DISPLAY_OUT}"
                                    }
                                }
                                refreshOutputs()
                            }
                        },
                        accent = true,
                        enabled = !busy && target != null && (target.mode == 0 || target.mode == 7),
                    )
                }

                // ── 输出 ──
                Spacer(Modifier.height(6.dp))
                SectionBar("输出 · ${DprPaths.DISPLAY_OUT}")
                if (outputs.isEmpty()) {
                    Text("转换过的谱面会出现在 ${DprPaths.DISPLAY_OUT}", color = Phi.TextTertiary, fontSize = 13.sp)
                } else {
                    outputs.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth().height(50.dp).background(Phi.BgSurface)
                                .border(1.dp, Phi.Border2, RectangleShape).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(f.name, color = Phi.Text, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "删除", color = Phi.Error, fontSize = 12.sp,
                                modifier = Modifier.clickable {
                                    f.delete()
                                    scope.launch { refreshOutputs() }
                                }.padding(6.dp),
                            )
                        }
                    }
                }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** `probeMalody` 的返回结构（字段名与 Rust 侧 `Probe` / `Entry` 一一对应）。 */
private data class MalodyProbe(val charts: List<MalodyEntry>) {
    companion object {
        fun parse(o: JSONObject): MalodyProbe {
            val arr = o.optJSONArray("charts")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { e ->
                    MalodyEntry(
                        index = e.optInt("index"),
                        file = e.optString("file"),
                        title = e.optString("title").ifBlank { e.optString("file") },
                        version = e.optString("version"),
                        mode = e.optInt("mode"),
                        modeName = e.optString("mode_name"),
                        column = e.optInt("column"),
                        notes = e.optInt("notes"),
                        duration = e.optDouble("duration"),
                        bpm = e.optDouble("bpm"),
                    )
                }
            }
            return MalodyProbe(list)
        }
    }
}

private data class MalodyEntry(
    val index: Int,
    val file: String,
    val title: String,
    val version: String,
    val mode: Int,
    val modeName: String,
    val column: Int,
    val notes: Int,
    val duration: Double,
    val bpm: Double,
)

@Composable
private fun SectionBar(title: String) {
    Row(
        Modifier.fillMaxWidth().height(38.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).height(16.dp).background(Phi.Accent))
        Spacer(Modifier.width(9.dp))
        Text(title, color = Phi.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ParamGrid(items: List<Pair<String, Pair<String, (String) -> Unit>>>) {
    Column(
        Modifier.fillMaxWidth().background(Phi.BgSurface, RectangleShape)
            .border(1.dp, Phi.Border2, RectangleShape).padding(vertical = 2.dp),
    ) {
        items.forEachIndexed { index, (label, pair) ->
            if (index > 0) DprHairline(Modifier.background(Phi.Border1))
            DprFieldRow(label) {
                var text by remember(pair.first) { mutableStateOf(pair.first) }
                DprTextField(
                    value = text,
                    onValueChange = { text = it; pair.second(it) },
                    numeric = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 把 SAF 选中的文件复制到缓存里：Rust 只认绝对路径，content:// 用不了。 */
private fun copyToCache(context: android.content.Context, uri: android.net.Uri): File? = runCatching {
    // 分享进来的 `content://` 经常连文件名都没有（微信是 `.../1234567`）。原生那边靠扩展名
    // 分岔（`.mc` 单独一张、其余按包打开），所以名字缺了就按内容补一个，别让它落成无名文件。
    val name = IncomingFile.malodyName(context, uri).replace('/', '_').replace('\\', '_')
    val target = File(context.cacheDir, "malody_in/$name")
    target.parentFile?.mkdirs()
    context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { input.copyTo(it) }
    } ?: return null
    target
}.getOrNull()
