package com.daogemm.dpr.ui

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
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.storage.DprPaths
import com.daogemm.dpr.storage.rememberStorageGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DPE「噪域播放器」页（桌面端 `VideoNoiseView.vue`）。
 *
 * 功能是把一段视频逐格取色，写成一张**全程只有噪域**的谱面：抽帧、按噪域网格量化、
 * 拼 `chart.json` 与音频，最后打成一个 `.pez`。参数与桌面端 `DEFAULTS` 同义同默认值。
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

    val storage = rememberStorageGate()
    storage.onDenied = { message = it }

    suspend fun refreshOutputs() {
        outputs = withContext(Dispatchers.IO) {
            DprPaths.outDir.listFiles()?.filter { it.isFile && it.name.endsWith(".pez", true) }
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

    fun start() {
        val path = videoPath
        if (path == null) {
            message = "先选一段视频"
            return
        }
        if (busy) return
        storage.run { dir ->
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
                            outputDir = dir.absolutePath,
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
                    o == null -> "生成失败（native 调用异常）"
                    o.has("error") -> "生成失败：${o.optString("error").take(140)}"
                    else -> "已生成 ${o.optString("file").substringAfterLast('/')}（${o.optInt("entries")} 条目 / ${o.optInt("frames")} 帧）→ ${DprPaths.DISPLAY_OUT}"
                }
                refreshOutputs()
            }
        }
    }

    DprScaffold(
        part = Part.Editor,
        activeTab = "噪域播放器",
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgPage)) {
                DprHairline(Modifier.background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        progress ?: if (videoPath == null) "先选择一段视频" else "抽帧后生成 .pez",
                        color = Phi.TextCaption,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    DprButton("生成谱面", { start() }, accent = true, enabled = !busy)
                }
            }
        },
    ) { compact ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = 12.dp),
        ) {
            Text("噪域播放器", color = Phi.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(3.dp))
            Text("把视频逐格取色，写成一张只有噪域的谱面", color = Phi.TextCaption, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            // ── 视频 ──
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .background(Phi.BgSurface, RectangleShape)
                    .border(1.dp, Phi.Border2, RectangleShape)
                    .clickable(enabled = !busy) { picker.launch(arrayOf("video/*")) },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        videoPath?.substringAfterLast('/') ?: "（点此选择视频）",
                        color = if (videoPath == null) Phi.TextTertiary else Phi.Text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    meta?.let {
                        val o = runCatching { org.json.JSONObject(it) }.getOrNull()
                        if (o != null && !o.has("error")) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "${o.optInt("width")}×${o.optInt("height")}  ·  %.1fs  ·  %.0f fps".format(
                                    o.optDouble("duration"), o.optDouble("fps"),
                                ),
                                color = Phi.TextCaption, fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            // ── 噪域网格 ──
            DprGroup("噪域网格") {
                DprFieldRow("采样密度（%）") {
                    DprTextField(density, { density = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                }
                DprHairline(Modifier.background(Phi.Border1))
                DprFieldRow("噪域频率") {
                    DprTextField(rate, { rate = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                }
                DprHairline(Modifier.background(Phi.Border1))
                DprFieldRow("颜色容量") {
                    DprTextField(tolerance, { tolerance = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                }
            }

            // ── 输出配置 ──
            DprGroup("输出配置") {
                DprFieldRow("视频比例") {
                    DprDropdown(aspect, listOf("跟视频", "16:9", "9:16", "1:1", "4:3"), { aspect = it }, Modifier.fillMaxWidth())
                }
                DprHairline(Modifier.background(Phi.Border1))
                DprFieldRow("起点（秒）") {
                    DprTextField(start, { start = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                }
                DprHairline(Modifier.background(Phi.Border1))
                DprFieldRow("终点（秒）") {
                    DprTextField(end, { end = it }, numeric = true, modifier = Modifier.fillMaxWidth())
                }
                DprHairline(Modifier.background(Phi.Border1))
                DprFieldRow("谱面名称") {
                    DprTextField(name, { name = it }, modifier = Modifier.fillMaxWidth())
                }
                DprHairline(Modifier.background(Phi.Border1))
                DprFieldRow("保留原声") {
                    TogglePair(keepAudio, onChange = { keepAudio = it })
                }
            }

            // ── 输出 ──
            DprGroup("输出 · ${DprPaths.DISPLAY_OUT}") {
                if (outputs.isEmpty()) {
                    Text(
                        "生成过的噪域谱面会出现在 ${DprPaths.DISPLAY_OUT}",
                        color = Phi.TextTertiary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
                    )
                } else {
                    outputs.forEachIndexed { index, f ->
                        if (index > 0) DprHairline(Modifier.background(Phi.Border1))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .padding(horizontal = 6.dp),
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

            message?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = Phi.Accent, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
            }
            Spacer(Modifier.height(20.dp))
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
