package com.daogemm.dpr.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.daogemm.dpr.engine.NativeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * DPE「噪域播放器」页（桌面端 `VideoNoiseView.vue`）。
 *
 * 功能是把一段视频逐格取色，写成一张**全程只有噪域**的谱面：抽帧、按噪域网格量化、
 * 拼 `chart.json` 与音频，最后打成一个 `.pez`。
 *
 * **当前状态**：参数界面已按桌面端复刻，但抽帧管线还没接上 —— 桌面端那条路靠外挂
 * `ffmpeg` 子进程取帧（`dpe/noise_player.rs`），Android 上没有 ffmpeg，必须改用
 * `MediaCodec` 重写解码与取帧这一段。在它接好之前，点「生成谱面」会明确提示这一步尚未完成，
 * 不会产出一个空包假装成功。
 */
@Composable
fun NoisePlayerScreen(onTab: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 参数与桌面端 `DEFAULTS` 同义、同默认值
    var density by remember { mutableStateOf("50") }
    var rate by remember { mutableStateOf("8") }
    var tolerance by remember { mutableStateOf("6") }
    var aspect by remember { mutableStateOf("跟视频") }
    var start by remember { mutableStateOf("0") }
    var end by remember { mutableStateOf("0") }
    var keepAudio by remember { mutableStateOf(true) }
    var name by remember { mutableStateOf("") }
    var videoPath by remember { mutableStateOf<String?>(null) }
    var meta by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var outputs by remember { mutableStateOf<List<java.io.File>>(emptyList()) }

    val outputDir = remember {
        java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "dpe/noise")
    }

    suspend fun refreshOutputs() {
        outputs = withContext(Dispatchers.IO) {
            outputDir.listFiles()?.filter { it.name.endsWith(".pez", true) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }

    LaunchedEffect(Unit) { refreshOutputs() }

    // 选视频：SAF 拿到的是 content://，Rust 只认绝对路径，先复制到缓存。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyVideoToCache(context, uri) }
            if (copied == null) {
                message = "读不到选中的视频"
                return@launch
            }
            // ffmpeg 只在第一次用到时从 APK 解出来（7MB），之后直接用
            val ffmpegPath = withContext(Dispatchers.IO) {
                com.daogemm.dpr.engine.Ffmpeg.ensure(context)
            }
            if (ffmpegPath == null) {
                message = "这台机器的 ABI 不在支持范围（只带了 arm64-v8a / armeabi-v7a）"
                return@launch
            }
            videoPath = copied.absolutePath
            meta = withContext(Dispatchers.IO) {
                runCatching { NativeEngine.probeVideo(copied.absolutePath, ffmpegPath) }.getOrNull()
            }
            message = null
        }
    }

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        DprTopBarTabs(Part.Editor, onTab)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            EditorRail("噪域播放器", onTab)

            Column(
                Modifier.weight(1f).fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // ── 视频 ──
                Box(
                    Modifier.fillMaxWidth().height(78.dp)
                        .background(Phi.BgLayer1)
                        .border(1.dp, Phi.Border3, RectangleShape)
                        .clickable { if (!busy) picker.launch(arrayOf("video/*")) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            videoPath?.substringAfterLast('/') ?: "（点此选择视频）",
                            color = if (videoPath == null) Phi.TextDimmed else Phi.Text,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        meta?.let {
                            val o = runCatching { org.json.JSONObject(it) }.getOrNull()
                            if (o != null && !o.has("error")) {
                                Text(
                                    "${o.optInt("width")}×${o.optInt("height")}  ·  %.1fs  ·  %.0f fps".format(
                                        o.optDouble("duration"), o.optDouble("fps"),
                                    ),
                                    color = Phi.TextCaption, fontSize = 9.sp,
                                )
                            }
                        }
                    }
                }

                // ── 噪域网格 ──
                SectionBar("噪域网格")
                Column(
                    Modifier.fillMaxWidth().background(Phi.BgLayer1)
                        .border(1.dp, Phi.Border3, RectangleShape).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(Modifier.fillMaxWidth()) {
                        LabeledField("采样密度（%）", density, Modifier.weight(1f)) { density = it }
                        LabeledField("噪域频率", rate, Modifier.weight(1f)) { rate = it }
                        LabeledField("颜色容量", tolerance, Modifier.weight(1f)) { tolerance = it }
                    }
                }

                // ── 输出配置 ──
                SectionBar("输出配置")
                Column(
                    Modifier.fillMaxWidth().background(Phi.BgLayer1)
                        .border(1.dp, Phi.Border3, RectangleShape).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.weight(1f).height(26.dp).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("视频比例", color = Phi.TextTertiary, fontSize = 9.sp, modifier = Modifier.width(72.dp))
                            OptionBox(aspect, listOf("跟视频", "16:9", "9:16", "1:1", "4:3"), Modifier.weight(1f)) { aspect = it }
                        }
                        LabeledField("起点（秒）", start, Modifier.weight(1f)) { start = it }
                        LabeledField("终点（秒）", end, Modifier.weight(1f)) { end = it }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        LabeledField("谱面名称", name, Modifier.weight(1f), numeric = false) { name = it }
                        Row(
                            Modifier.height(26.dp).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("保留原声", color = Phi.TextTertiary, fontSize = 9.sp, modifier = Modifier.width(60.dp))
                            TogglePair(keepAudio, onChange = { keepAudio = it })
                        }
                    }
                }

                // ── 输出 ──
                SectionBar("输出")
                if (outputs.isEmpty()) {
                    Text("生成过的噪域谱面会出现在这里", color = Phi.TextDimmed, fontSize = 10.sp)
                } else {
                    outputs.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth().height(32.dp).background(Phi.BgLayer1)
                                .border(1.dp, Phi.Border3, RectangleShape).padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(f.name, color = Phi.Text, fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "删除", color = Color(0xFFE07076), fontSize = 10.sp,
                                modifier = Modifier.clickable {
                                    f.delete()
                                    scope.launch { refreshOutputs() }
                                }.padding(6.dp),
                            )
                        }
                    }
                }

                message?.let { Text(it, color = Phi.Accent, fontSize = 10.sp) }
                progress?.let { Text(it, color = Phi.TextTertiary, fontSize = 9.sp) }
                Spacer(Modifier.height(10.dp))
            }
        }

        Row(
            Modifier.fillMaxWidth().height(40.dp).background(Phi.NavFill).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            DprButton("生成谱面", {
                val path = videoPath
                if (path == null) {
                    message = "先选一段视频"
                    return@DprButton
                }
                if (busy) return@DprButton
                busy = true
                message = null
                progress = "正在抽帧…"
                scope.launch {
                    // 采样密度 → 横向格数：与桌面端 `densityPct` 同义（相对最细可取的网格的百分比）
                    val metaObj = meta?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
                    val srcW = metaObj?.optInt("width")?.takeIf { it > 0 } ?: 640
                    val densityPct = density.toFloatOrNull()?.coerceIn(1f, 100f) ?: 50f

                    // 轮询进度：抽帧是长任务，界面得看见动
                    val poller = launch {
                        while (true) {
                            val p = runCatching { NativeEngine.noiseProgress() }.getOrNull()
                            val o = p?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
                            if (o != null) {
                                progress = "阶段 ${o.optString("stage")}  ${o.optLong("frame")}/${o.optLong("frames")}"
                            }
                            kotlinx.coroutines.delay(400)
                        }
                    }

                    val result = withContext(Dispatchers.IO) {
                        val ffmpegPath = com.daogemm.dpr.engine.Ffmpeg.ensure(context)
                        if (ffmpegPath == null) return@withContext null
                        runCatching {
                            NativeEngine.convertVideoNoise(
                                video = path,
                                outputDir = outputDir.absolutePath,
                                cols = (srcW * densityPct / 100f).toInt().coerceIn(2, 256),
                                rows = 0,
                                rate = rate.toFloatOrNull() ?: 8f,
                                start = start.toFloatOrNull() ?: 0f,
                                end = end.toFloatOrNull() ?: 0f,
                                tolerance = tolerance.toIntOrNull() ?: 6,
                                keepAudio = keepAudio,
                                aspect = aspectToRatio(aspect),
                                name = name.ifBlank { "" },
                                ffmpeg = ffmpegPath,
                            )
                        }.getOrNull()
                    }
                    poller.cancel()
                    busy = false
                    progress = null
                    val o = result?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
                    message = when {
                        o == null -> "生成失败"
                        o.has("error") -> "生成失败：${o.optString("error").take(140)}"
                        else -> "已生成 ${o.optString("file").substringAfterLast('/')}（${o.optInt("entries")} 条目 / ${o.optInt("frames")} 帧）"
                    }
                    refreshOutputs()
                }
            }, accent = true, enabled = !busy)
        }
    }
}

/** 「视频比例」下拉值 → 宽高比；`跟视频` 返回 0（交给 Rust 用视频自己的比例）。 */
private fun aspectToRatio(label: String): Float = when (label) {
    "16:9" -> 16f / 9f
    "9:16" -> 9f / 16f
    "1:1" -> 1f
    "4:3" -> 4f / 3f
    else -> 0f
}

/** 把 SAF 选中的视频复制到缓存（Rust 只认绝对路径）。 */
private fun copyVideoToCache(context: android.content.Context, uri: android.net.Uri): java.io.File? = runCatching {
    val name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "input.mp4"
    val target = java.io.File(context.cacheDir, "noise_in/$name")
    target.parentFile?.mkdirs()
    context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { input.copyTo(it) }
    } ?: return null
    target
}.getOrNull()

@Composable
private fun SectionBar(title: String) {
    Row(
        Modifier.fillMaxWidth().height(30.dp).background(Phi.BgLayer2)
            .border(1.dp, Phi.Border3, RectangleShape).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = Phi.Text, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun LabeledField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = true,
    onChange: (String) -> Unit,
) {
    Row(
        modifier.height(26.dp).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Phi.TextTertiary, fontSize = 9.sp, modifier = Modifier.width(72.dp), maxLines = 1)
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.sp, color = Phi.Text),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Phi.Accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().height(24.dp).background(Phi.BgLayer3)
                        .border(1.dp, Phi.Border1, RectangleShape)
                        .padding(horizontal = 7.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { inner() }
            },
        )
    }
}

@Composable
private fun OptionBox(current: String, options: List<String>, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().height(24.dp).background(Phi.BgLayer3)
                .border(1.dp, Phi.Border1, RectangleShape)
                .clickable { expanded = true }
                .padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(current, Modifier.weight(1f), color = Phi.Text, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("▾", color = Phi.TextDimmed, fontSize = 8.sp)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(Phi.BgLayer2).border(1.dp, Phi.Border2, RectangleShape),
        ) {
            options.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item, color = Phi.Text, fontSize = 11.sp) },
                    onClick = { onPick(item); expanded = false },
                )
            }
        }
    }
}
