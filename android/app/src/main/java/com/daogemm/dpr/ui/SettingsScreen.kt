package com.daogemm.dpr.ui

import android.content.Intent
import android.media.MediaCodecList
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
import com.daogemm.dpr.engine.AppendantStore
import com.daogemm.dpr.settings.GameSettings
import com.daogemm.dpr.storage.DprPaths
import com.daogemm.dpr.storage.rememberStorageGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 设置页 —— 桌面端 `SettingsView.vue` 的复刻：
 *
 *  - 内容区 24 dp 内边距，底色 `#151517`；
 *  - 每个分组都是 `PhiGroup plain`：左侧 5 dp 强调色竖条 + 24 sp 加粗标题、无浅底、不折叠；
 *  - 组内是 `.cfg-grid`（3 栏，窄屏自适应降到 2/1 栏）：条目标签定宽 160 dp 纯白 1 rem、
 *    控件在右、栏目之间 1 px 竖线；开关是 96×42 方形 ✓/× 开关，滑条是方角细轨；
 *  - 分组顺序：设置（通用）→ DPR → DPE → 资源包 → 调试 → 关于。
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onTab: (String) -> Unit) {
    val context = LocalContext.current
    var s by remember { mutableStateOf(GameSettings.load(context)) }
    var confirmReset by remember { mutableStateOf(false) }

    fun update(block: (GameSettings) -> GameSettings) {
        s = block(s)
        GameSettings.save(context, s)
        (context as? com.daogemm.dpr.MainActivity)?.applyPreviewFullscreen()
    }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    val dataRoot = remember {
        context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
    }
    val storage = rememberStorageGate()
    var storageGranted by remember { mutableStateOf(storage.hasAccess()) }

    // ── 资源包（appendant）列表 ──
    val scope = rememberCoroutineScope()
    var packRefresh by remember { mutableStateOf(0) }
    var packs by remember { mutableStateOf<List<AppendantStore.Pack>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<AppendantStore.Pack?>(null) }
    val packImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                withContext(Dispatchers.IO) { AppendantStore.import(context, uris) }
                packRefresh++
            }
        }
    }
    LaunchedEffect(packRefresh) {
        packs = withContext(Dispatchers.IO) { AppendantStore.list(context) }
    }

    pendingDelete?.let { pack ->
        PhiDialog(
            title = "删除资源包",
            onDismissRequest = { pendingDelete = null },
            actions = {
                PhiDialogButton("取消", { pendingDelete = null })
                PhiDialogButton("删除", {
                    AppendantStore.remove(context, pack)
                    pendingDelete = null
                    packRefresh++
                }, primary = true)
            },
        ) {
            PhiDialogLine(
                "从 appendant/ 里删除 ${pack.name}.zip？原文件不在别处，删掉就得重新导入。",
                dim = false,
            )
        }
    }
    val encoders = remember {
        val list = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { it.isEncoder }
        fun has(mime: String) = list.any { info ->
            info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        Triple(has("video/avc"), has("video/hevc"), has("video/mp4v-es"))
    }

    if (confirmReset) {
        PhiDialog(
            title = "重置设置",
            onDismissRequest = { confirmReset = false },
            actions = {
                PhiDialogButton("取消", { confirmReset = false })
                PhiDialogButton("重置", {
                    GameSettings.reset(context)
                    s = GameSettings.load(context)
                    (context as? com.daogemm.dpr.MainActivity)?.applyPreviewFullscreen()
                    confirmReset = false
                }, primary = true)
            },
        ) {
            PhiDialogLine("恢复全部默认值？渲染面板的参数不会重置。", dim = false)
        }
    }

    val labelW = 160.dp

    fun sw(label: String, on: Boolean, onChange: (Boolean) -> Unit) = CfgCell(
        label = label,
        labelWidth = labelW,
        control = { TogglePair(on, onChange = onChange) },
    )

    fun slider(
        label: String,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        display: String,
        onChange: (Float) -> Unit,
    ) = CfgCell(
        label = label,
        full = true,
        control = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PhiSlider(value = value, onValueChange = onChange, range = range, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Text(
                    display,
                    color = Phi.Text,
                    fontSize = 13.sp,
                    modifier = Modifier.width(68.dp),
                )
            }
        },
    )

    fun textCell(
        label: String,
        value: String,
        readOnly: Boolean = true,
        numeric: Boolean = false,
        onChange: (String) -> Unit = {},
    ) = CfgCell(
        label = label,
        labelWidth = labelW,
        control = {
            DprTextField(
                value = value,
                onValueChange = onChange,
                numeric = numeric,
                enabled = !readOnly,
                readOnly = readOnly,
                fontSize = 14.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )

    fun fullCell(label: String, content: @Composable () -> Unit) = CfgCell(
        label = label,
        full = true,
        labelWidth = labelW,
        control = { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { content() } },
    )

    DprScaffold(part = Part.Render, activeTab = "设置", onTab = onTab) { _ ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            // ── 一、设置（通用）──
            DprPlainGroup(
                title = "设置",
                action = { DprTextButton("重置", { confirmReset = true }, color = Phi.TextSecondary) },
            ) {
                DprConfigGrid(
                    cells = listOf(
                        sw("输出日志到控制台", s.printStderr) { v -> update { it.copy(printStderr = v) } },
                        sw("输出预览性能到控制台", s.printPreviewStats) { v -> update { it.copy(printPreviewStats = v) } },
                        sw("列表默认展开", s.listExpand) { v -> update { it.copy(listExpand = v) } },
                        sw("预览全屏", s.previewFullscreen) { v -> update { it.copy(previewFullscreen = v) } },
                        sw("启用游玩按钮", s.enablePlayButton) { v -> update { it.copy(enablePlayButton = v) } },
                        sw("显示帧率", s.showFps) { v -> update { it.copy(showFps = v) } },
                        sw("低分辨率模式", s.lowResolution) { v -> update { it.copy(lowResolution = v) } },
                        sw("显示判定范围", s.showJudgeRange) { v -> update { it.copy(showJudgeRange = v) } },
                        sw("自动调整偏移", s.autoTweakOffset) { v -> update { it.copy(autoTweakOffset = v) } },
                        sw("双击暂停", s.doubleClickToPause) { v -> update { it.copy(doubleClickToPause = v) } },
                        slider("音乐音量", s.musicVolume, 0f..1f, "${(s.musicVolume * 100).toInt()}%") { v ->
                            update { it.copy(musicVolume = v) }
                        },
                        slider("音效音量", s.sfxVolume, 0f..1f, "${(s.sfxVolume * 100).toInt()}%") { v ->
                            update { it.copy(sfxVolume = v) }
                        },
                        slider(
                            "谱面偏移", s.offsetMs, -200f..200f,
                            String.format(Locale.US, "%+.0f ms", s.offsetMs),
                        ) { v -> update { it.copy(offsetMs = v) } },
                        slider(
                            "下落速度", s.speed, 0.5f..2f,
                            String.format(Locale.US, "%.2fx", s.speed),
                        ) { v -> update { it.copy(speed = v) } },
                        slider("任务条宽度", s.stripWidth.toFloat(), 15f..100f, "${s.stripWidth}%") { v ->
                            update { it.copy(stripWidth = v.toInt()) }
                        },
                    ),
                    fillControl = true,
                )
            }

            // ── 判定机制（上游 2026-12：DPS 设置页同款，只作用于手动游玩）──
            val presetNames = listOf("宽判", "严判（课题模式）", "自定义")
            val modeNames = listOf("常规判定", "全屏判定", "扫键允许")
            val windowLabels = listOf(
                "TAP 提前 BAD", "TAP 提前 GOOD", "TAP 提前 PERFECT", "TAP 延后 PERFECT", "TAP 延后 GOOD", "TAP 延后 BAD",
                "HOLD 提前 BAD", "HOLD 提前 GOOD", "HOLD 提前 PERFECT", "HOLD 延后 PERFECT", "HOLD 延后 GOOD", "HOLD 延后 BAD",
                "FLICK 提前 PERFECT", "FLICK 延后 PERFECT",
                "DRAG 提前 PERFECT", "DRAG 延后 PERFECT",
            )
            fun setWindow(index: Int, raw: String) {
                val cur = s.judgeWindowValues()
                val v = raw.trim().toFloatOrNull() ?: return
                cur[index] = v
                update { it.copy(judgeWindows = cur.joinToString(",") { n -> if (n == n.toInt().toFloat()) n.toInt().toString() else n.toString() }) }
            }
            DprPlainGroup(title = "判定机制") {
                DprConfigGrid(
                    cells = buildList {
                        add(
                            CfgCell(
                                label = "判定宽度",
                                labelWidth = labelW,
                                control = {
                                    DprDropdown(
                                        current = presetNames.getOrElse(s.judgePreset) { presetNames[0] },
                                        options = presetNames,
                                        onPick = { picked ->
                                            val idx = presetNames.indexOf(picked).coerceAtLeast(0)
                                            update { it.copy(judgePreset = idx) }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                },
                            )
                        )
                        add(
                            CfgCell(
                                label = "判定模式",
                                labelWidth = labelW,
                                control = {
                                    DprDropdown(
                                        current = modeNames.getOrElse(s.judgeMode) { modeNames[0] },
                                        options = modeNames,
                                        onPick = { picked ->
                                            val idx = modeNames.indexOf(picked).coerceAtLeast(0)
                                            update { it.copy(judgeMode = idx) }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                },
                            )
                        )
                        if (s.judgePreset == 2) {
                            val values = s.judgeWindowValues()
                            windowLabels.forEachIndexed { index, label ->
                                add(
                                    CfgCell(
                                        label = label,
                                        labelWidth = labelW,
                                        control = {
                                            DprTextField(
                                                value = values[index].let { if (it == it.toInt().toFloat()) it.toInt().toString() else it.toString() },
                                                onValueChange = { raw -> setWindow(index, raw) },
                                                numeric = true,
                                                fontSize = 14.sp,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        },
                                    )
                                )
                            }
                        }
                    },
                    fillControl = true,
                )
                DprHint("判定宽度与判定模式只作用于手动游玩（预览与渲染照旧宽判）。自定义边界单位毫秒：提前为负、延后为正；TAP / HOLD 依次是 BAD-、GOOD-、PERFECT-、PERFECT+、GOOD+、BAD+，FLICK / DRAG 只有 PERFECT 两侧。")
            }

            // ── 二、DPR ──
            DprPlainGroup(title = "DPR") {
                DprConfigGrid(
                    cells = listOf(
                        textCell("FFmpeg 路径", "系统内置 MediaCodec（无需 FFmpeg）"),
                        textCell("AVC 编码器", if (encoders.first) "系统 MediaCodec（可用）" else "不可用"),
                        textCell("HEVC 编码器", if (encoders.second) "系统 MediaCodec（可用）" else "不可用"),
                        textCell("MPEG-4 编码器", if (encoders.third) "系统 MediaCodec（可用）" else "不可用"),
                    ),
                    fillControl = true,
                )
            }

            // ── 资源包（appendant）──
            DprPlainGroup(title = "资源包") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (packs.isEmpty()) "还没有资源包" else "已安装 ${packs.size} 个",
                        color = Phi.Text,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    DprButton(
                        "导入 zip",
                        { packImporter.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                        accent = true,
                    )
                }
                packs.forEach { pack ->
                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(0.5.dp).background(Phi.Border1))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    pack.display,
                                    color = Phi.Text,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    Modifier
                                        .border(
                                            1.dp,
                                            if (pack.kind == AppendantStore.Kind.Skin) Phi.Accent else Phi.Border3,
                                            RectangleShape,
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        pack.kind.label,
                                        color = if (pack.kind == AppendantStore.Kind.Skin) Phi.Accent else Phi.TextTertiary,
                                        fontSize = 11.sp,
                                    )
                                }
                                if (!pack.complete) {
                                    Spacer(Modifier.width(6.dp))
                                    Text("缺 ${pack.missing.size} 项", color = Phi.Error, fontSize = 11.sp)
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                pack.name + " · " + pack.fileCount + " 项" +
                                    if (pack.complete) "" else " · 缺 " + pack.missing.joinToString("、"),
                                color = Phi.TextCaption,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        DprTextButton("删除", { pendingDelete = pack }, color = Phi.Error)
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    DprHint("支持 appendant.outline / official / old / retri / rr / milthm（皮肤包）与 lava / spas / qzk / cp / message（演出包）。导入后皮肤在「渲染 → 资源包 → 资源包路径」里选，演出包按谱面自动取用；演出贴图是启动时缓存的，换包后重启应用生效。")
                    DprHint("也可以直接把 zip 拷到 $dataRoot/appendant，文件名必须是 appendant.<名字>.zip。")
                }
            }

            // ── 输出目录与存储权限 ──
            DprPlainGroup(title = "输出与存储权限") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "所有转谱 / 分数计算器 / 谱面修改 / 导出视频的统一输出目录：",
                            color = Phi.Text, fontSize = 13.sp,
                        )
                        Text(
                            DprPaths.DISPLAY_OUT,
                            color = Phi.Accent, fontSize = 13.sp,
                        )
                        Text(
                            if (storageGranted) "所有文件访问权限：已授予" else "所有文件访问权限：未授予（写入前会自动申请）",
                            color = if (storageGranted) Phi.TextSecondary else Phi.Error, fontSize = 12.sp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    DprButton(if (storageGranted) "重新授权" else "授予权限", {
                        storage.run { storageGranted = true }
                    })
                }
            }

            // ── 调试 ──
            DprPlainGroup(title = "调试") {
                DprConfigGrid(
                    cells = buildList {
                        add(sw("显示调试项", s.debugEnabled) { v -> update { it.copy(debugEnabled = v) } })
                        if (s.debugEnabled) {
                            add(
                                CfgCell(
                                    label = "AVC 编码器名称",
                                    labelWidth = labelW,
                                    control = {
                                        DprTextField(
                                            value = s.encoderAvc,
                                            onValueChange = { v -> update { it.copy(encoderAvc = v) } },
                                            fontSize = 14.sp,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    },
                                )
                            )
                            add(
                                CfgCell(
                                    label = "HEVC 编码器名称",
                                    labelWidth = labelW,
                                    control = {
                                        DprTextField(
                                            value = s.encoderHevc,
                                            onValueChange = { v -> update { it.copy(encoderHevc = v) } },
                                            fontSize = 14.sp,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    },
                                )
                            )
                        }
                    },
                    fillControl = true,
                )
                DprHint("留空自动选择系统编码器。")
            }

            // ── 关于 ──
            DprPlainGroup(title = "关于") {
                fun valueCell(label: String, value: String) = fullCell(label) {
                    Text(value, color = Phi.TextSecondary, fontSize = 15.2.sp, lineHeight = 26.sp)
                }
                fun linkCell(label: String, text: String, onClick: () -> Unit) = fullCell(label) {
                    Text(
                        text,
                        color = Phi.Accent,
                        fontSize = 15.2.sp,
                        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 4.dp),
                    )
                }
                DprConfigGrid(
                    cells = listOf(
                        valueCell("项目", "DPRecorder Android 移植 (v1.4.0 + 上游 2026-12)"),
                        valueCell("作者", "DaogeMM"),
                        valueCell("上游", "github.com/DaogeMM/DPRecorder"),
                        linkCell("仓库", "查看仓库 ›") { openUrl("https://github.com/DaogeMM/DPRecorder") },
                        linkCell("上游项目", "Phira-Pro ›") { openUrl("https://github.com/Phira-Pro/Phira-Pro") },
                        linkCell("许可证", "GPL-3.0 开源许可证 ›") {
                            openUrl("https://github.com/DaogeMM/DPRecorder/blob/master/LICENSE")
                        },
                        valueCell("声明", "本项目为非官方移植，资源与谱面版权归各自作者所有。"),
                    ),
                    preferColumns = 1,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
