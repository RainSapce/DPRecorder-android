package com.daogemm.dpr.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.daogemm.dpr.engine.NativeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 「Riztime 合并」页（桌面端 `RiztimeMergeView.vue`，上游 2026-12 新增）：
 * 把一张 Rizline 谱面的 Riztime（挑战时段与主题色）写进一张 Phigros 谱面。
 *
 * 解析与合并都在 Rust 侧（`dps-android/src/dpe/riztime_merge.rs`，与桌面端同一套规则），
 * 这里只负责选文件、调参数、列产物。产物写到公共 Downloads/DPRecorder/Riztime合并。
 */
@Composable
fun RiztimeMergeScreen(onTab: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("riztime_merge", Context.MODE_PRIVATE) }

    var rizlinePath by remember { mutableStateOf<String?>(null) }
    var phigrosPath by remember { mutableStateOf<String?>(null) }
    var rizlineProbe by remember { mutableStateOf<JSONObject?>(null) }
    var phigrosProbe by remember { mutableStateOf<JSONObject?>(null) }

    var offset by remember { mutableStateOf(prefs.getString("offset", "0") ?: "0") }
    var nonRiztimeBg by remember { mutableStateOf(prefs.getBoolean("nonRiztimeBg", true)) }
    var noteOutline by remember { mutableStateOf(prefs.getBoolean("noteOutline", true)) }

    var busy by remember { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var outputs by remember { mutableStateOf<List<File>>(emptyList()) }

    val outputDir = remember {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DPRecorder/Riztime合并")
    }

    suspend fun refreshOutputs() {
        outputs = withContext(Dispatchers.IO) {
            outputDir.listFiles()?.filter { it.isFile && it.name.endsWith(".pez", ignoreCase = true) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }
    LaunchedEffect(Unit) { refreshOutputs() }

    fun saveOptions() {
        prefs.edit()
            .putString("offset", offset)
            .putBoolean("nonRiztimeBg", nonRiztimeBg)
            .putBoolean("noteOutline", noteOutline)
            .apply()
    }

    /** 探测一份文件并按内容自动放进 Rizline / Phigros 对应的位置（桌面端拖入同款）。 */
    fun probeFile(uri: Uri) {
        message = null
        probing = true
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyInputToCache(context, uri) }
            if (copied == null) {
                probing = false
                message = "读不到选中的文件"
                return@launch
            }
            val raw = withContext(Dispatchers.IO) {
                runCatching { NativeEngine.riztimeProbe(copied.absolutePath) }.getOrNull()
            }
            probing = false
            val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (o == null || o.has("error")) {
                message = "无法识别为 Rizline 或 Phigros 谱面：请检查文件格式"
                return@launch
            }
            when (o.optString("kind")) {
                "rizline" -> {
                    rizlinePath = copied.absolutePath
                    rizlineProbe = o.optJSONObject("rizline")
                }
                "phigros" -> {
                    phigrosPath = copied.absolutePath
                    phigrosProbe = o.optJSONObject("phigros")
                }
                else -> message = "无法识别为 Rizline 或 Phigros 谱面：请检查文件格式"
            }
        }
    }

    val rizlinePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) probeFile(uri)
    }
    val phigrosPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) probeFile(uri)
    }

    fun doMerge() {
        val rz = rizlinePath
        val pg = phigrosPath
        if (rz == null || pg == null) {
            message = "需要同时导入一张 Rizline 谱面和一张 Phigros 谱面"
            return
        }
        if (busy) return
        saveOptions()
        busy = true
        message = null
        scope.launch {
            val off = offset.trim().toDoubleOrNull() ?: 0.0
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    NativeEngine.riztimeMerge(
                        rizlinePath = rz,
                        phigrosPath = pg,
                        offset = off.toFloat(),
                        nonRiztimeBg = nonRiztimeBg,
                        noteOutline = noteOutline,
                        outputDir = outputDir.absolutePath,
                    )
                }.getOrNull()
            }
            busy = false
            val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (raw == null) {
                message = "合并失败"
                return@launch
            }
            if (o?.has("error") == true) {
                message = "合并失败：${o.optString("error").take(160)}"
                return@launch
            }
            val notes = o?.optInt("notes", 0) ?: 0
            val path = o?.optString("path").orEmpty()
            message = "已生成谱面包（$notes 个音符）：${path.substringAfterLast('/')}"
            refreshOutputs()
        }
    }

    val writePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) doMerge() else message = "需要存储权限才能把谱面写到 Downloads"
    }

    fun merge() {
        if (rizlinePath == null || phigrosPath == null) {
            message = "需要同时导入一张 Rizline 谱面和一张 Phigros 谱面"
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) doMerge() else writePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    fun probeTitle(probe: JSONObject?, fallback: String): String {
        if (probe == null) return fallback
        val name = probe.optString("name").ifBlank { fallback }
        val diff = probe.optString("diff").ifBlank { probe.optString("difficulty") }
        val lvl = probe.optDouble("lvl", 0.0)
        return if (diff.isNotBlank()) {
            if (lvl > 0) "$name  ·  $diff ${if (lvl == lvl.toInt().toDouble()) lvl.toInt() else lvl}" else "$name  ·  $diff"
        } else name
    }

    fun probeDetail(probe: JSONObject?, rizline: Boolean): String {
        if (probe == null) return ""
        return if (rizline) {
            val notes = probe.optInt("notes", 0)
            val challenges = probe.optInt("challenges", 0)
            val themes = probe.optInt("themes", 0)
            "$notes 个音符 · $challenges 个挑战时段 · $themes 套主题色"
        } else {
            val notes = probe.optInt("notes", 0)
            val has = probe.optBoolean("hasRiztime", false)
            "$notes 个音符" + if (has) " · 已含 Riztime（将被覆盖）" else ""
        }
    }

    DprScaffold(
        part = Part.Editor,
        activeTab = "Riztime 合并",
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgBase)) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            probing -> "读取谱面…"
                            busy -> "合并中…"
                            message != null -> message!!
                            else -> "导入两张谱面后输出"
                        },
                        color = if (message != null && message!!.contains("失败") || message?.startsWith("无法识别") == true || message?.startsWith("需要") == true) Phi.Error else Phi.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    DprButton(
                        "输出谱面",
                        { merge() },
                        accent = true,
                        enabled = rizlinePath != null && phigrosPath != null && !busy && !probing,
                    )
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
            Text("Riztime 合并", color = Phi.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            DprHint("把一张 Rizline 谱面的 Riztime（挑战时段与主题色）写进一张 Phigros 谱面。选择文件后按内容自动分辨格式，放进对应的位置。")

            DprGroup("Rizline 谱面") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DprButton("选择 Rizline 谱面", { rizlinePicker.launch(arrayOf("*/*")) }, accent = rizlinePath == null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            probeTitle(rizlineProbe, if (rizlinePath == null) "未选择（Rizline 谱面包 / chart.json）" else rizlinePath!!.substringAfterLast('/')),
                            color = if (rizlinePath == null) Phi.TextCaption else Phi.Text,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rizlineProbe != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(probeDetail(rizlineProbe, true), color = Phi.TextCaption, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            DprGroup("Phigros 谱面") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DprButton("选择 Phigros 谱面", { phigrosPicker.launch(arrayOf("*/*")) }, accent = phigrosPath == null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            probeTitle(phigrosProbe, if (phigrosPath == null) "未选择（.pez / .zip 谱面包）" else phigrosPath!!.substringAfterLast('/')),
                            color = if (phigrosPath == null) Phi.TextCaption else Phi.Text,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (phigrosProbe != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(probeDetail(phigrosProbe, false), color = Phi.TextCaption, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            DprGroup("Riztime") {
                DprConfigGrid(
                    cells = listOf(
                        CfgCell("Riztime 偏移（秒）") {
                            DprTextField(
                                value = offset,
                                onValueChange = { offset = it; saveOptions() },
                                numeric = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        },
                        CfgCell("非 Riztime 背景色") {
                            TogglePair(nonRiztimeBg, onChange = { nonRiztimeBg = it; saveOptions() })
                        },
                        CfgCell("按键描边") {
                            TogglePair(noteOutline, onChange = { noteOutline = it; saveOptions() })
                        },
                    ),
                    preferColumns = 3,
                )
                DprHint("偏移正值让挑战整体后移，负值相反。非 Riztime 背景色：关闭时非 Riztime 时段退回谱面原背景（虚化曲绘）。按键描边：输出谱面包自带按键描边设置，关闭则不写入。")
            }

            DprGroup("输出文件") {
                if (outputs.isEmpty()) {
                    Text(
                        "合并后的谱面包（.Riztime.pez）会出现在这里",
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
                            Column(Modifier.weight(1f)) {
                                Text(
                                    f.name,
                                    color = Phi.Text,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "Downloads/DPRecorder/Riztime合并",
                                    color = Phi.TextCaption,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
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
