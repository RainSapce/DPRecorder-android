package com.daogemm.dpr.ui

import android.content.Intent
import android.media.MediaCodecList
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.engine.AppendantStore
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 设置页的分类（对应 DPSSimulator 设置页的侧栏分组，窄屏折叠成顶部标签条）。 */
private enum class SettingCat(val label: String) {
    Play("游玩"),
    General("常规"),
    Packs("资源包"),
    Paths("路径"),
    Debug("调试"),
    About("关于"),
}

/**
 * 设置页：上游 SettingsView 的常规项 + 游玩参数，沿用 DPR / DPSSimulator 的直角深色风格。
 *
 * 版式参考 DPSSimulator `SettingsPage`：分类标签 → 分组卡片（`SURFACE_1`）→ 通用设置行
 * （左边标题 + 说明、右边同款 ✓/× 开关或自绘滑条），不再用 Material 的圆角 Slider。
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onTab: (String) -> Unit) {
    val context = LocalContext.current
    var s by remember { mutableStateOf(GameSettings.load(context)) }
    var confirmReset by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf(SettingCat.Play) }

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
        Triple(
            has("video/avc"),
            has("video/hevc"),
            has("video/mp4v-es"),
        )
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

    DprScaffold(part = Part.Render, activeTab = "设置", onTab = onTab) { _ ->
        Column(Modifier.fillMaxSize().background(Phi.BgPage)) {
            // ── 页头 + 分类标签条 ──
            Column(Modifier.fillMaxWidth().background(Phi.BgPage)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("设置", color = Phi.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Text("DPR · Android", color = Phi.TextCaption, fontSize = 11.sp)
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    SettingCat.entries.forEach { c ->
                        val active = c == category
                        Column(
                            Modifier
                                .height(44.dp)
                                .clickable { category = c }
                                .padding(horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Spacer(Modifier.weight(1f))
                            Text(
                                c.label,
                                color = if (active) Phi.Text else Phi.TextTertiary,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier
                                    .width(28.dp)
                                    .height(2.dp)
                                    .background(if (active) Phi.Accent else Color.Transparent),
                            )
                        }
                    }
                }
                DprHairline(Modifier.background(Phi.Border2))
            }

            // ── 分类内容 ──
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                when (category) {
                    SettingCat.Play -> {
                        DprGroup("游玩") {
                            PrefSlider("音乐音量", s.musicVolume, 0f..1f, "${(s.musicVolume * 100).toInt()}%") { v ->
                                update { cur -> cur.copy(musicVolume = v) }
                            }
                            PrefDivider()
                            PrefSlider("音效音量", s.sfxVolume, 0f..1f, "${(s.sfxVolume * 100).toInt()}%") { v ->
                                update { cur -> cur.copy(sfxVolume = v) }
                            }
                            PrefDivider()
                            PrefSlider("谱面偏移", s.offsetMs, -200f..200f, String.format(Locale.US, "%+.0f ms", s.offsetMs)) { v ->
                                update { cur -> cur.copy(offsetMs = v) }
                            }
                            PrefDivider()
                            PrefSlider("下落速度", s.speed, 0.5f..2f, String.format(Locale.US, "%.2fx", s.speed)) { v ->
                                update { cur -> cur.copy(speed = v) }
                            }
                            PrefDivider()
                            PrefSwitch("显示判定范围", "在判定线周围画出判定区", s.showJudgeRange) {
                                update { cur -> cur.copy(showJudgeRange = it) }
                            }
                            PrefDivider()
                            // 应用恒为 autoplay 自动渲染，手动打谱已移除，故不再提供该开关。
                            PrefSwitch("低分辨率模式", "半分辨率渲染再放大，噪域卡顿时开启", s.lowResolution) {
                                update { cur -> cur.copy(lowResolution = it) }
                            }
                            PrefDivider()
                            PrefSwitch("自动调整偏移", "根据打击偏差自动修正谱面偏移", s.autoTweakOffset) {
                                update { cur -> cur.copy(autoTweakOffset = it) }
                            }
                            PrefDivider()
                            PrefSwitch("双击暂停", "双击屏幕暂停", s.doubleClickToPause) {
                                update { cur -> cur.copy(doubleClickToPause = it) }
                            }
                        }
                        DprHint("改完后重新进入谱面生效。")
                    }

                    SettingCat.General -> {
                        DprGroup("常规") {
                            PrefSwitch("打印错误到日志", "把引擎错误写入 logcat", s.printStderr) {
                                update { cur -> cur.copy(printStderr = it) }
                            }
                            PrefDivider()
                            PrefSwitch("显示帧率", "游玩画面左上角显示 FPS", s.showFps) {
                                update { cur -> cur.copy(showFps = it) }
                            }
                            PrefDivider()
                            PrefSwitch("打印预览统计", "预览时显示时间/连击/分数/判定数", s.printPreviewStats) {
                                update { cur -> cur.copy(printPreviewStats = it) }
                            }
                            PrefDivider()
                            PrefSwitch("列表默认展开", "谱面列表默认展开全部分组", s.listExpand) {
                                update { cur -> cur.copy(listExpand = it) }
                            }
                            PrefDivider()
                            PrefSwitch("预览全屏", "预览时隐藏系统栏（安卓常驻全屏）", s.previewFullscreen) {
                                update { cur -> cur.copy(previewFullscreen = it) }
                            }
                            PrefDivider()
                            PrefSwitch("启用游玩按钮", "渲染页底部显示「游玩」", s.enablePlayButton) {
                                update { cur -> cur.copy(enablePlayButton = it) }
                            }
                            PrefDivider()
                            PrefSlider("任务条宽度", s.stripWidth.toFloat(), 15f..100f, "${s.stripWidth}") { v ->
                                update { cur -> cur.copy(stripWidth = v.toInt()) }
                            }
                        }
                        DprGroup("重置") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("恢复默认设置", color = Phi.Text, fontSize = 14.sp)
                                    Spacer(Modifier.height(2.dp))
                                    Text("渲染面板的参数不会重置", color = Phi.TextCaption, fontSize = 11.sp)
                                }
                                Spacer(Modifier.width(10.dp))
                                DprButton("重置", { confirmReset = true })
                            }
                        }
                    }

                    SettingCat.Packs -> {
                        DprGroup("资源包（appendant）") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    if (packs.isEmpty()) "还没有资源包" else "已安装 ${packs.size} 个",
                                    color = Phi.TextSecondary,
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                DprButton(
                                    "导入 zip",
                                    { packImporter.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                                    accent = true,
                                )
                            }
                            packs.forEach { pack ->
                                PrefDivider()
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                pack.display,
                                                color = Phi.Text,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            Spacer(Modifier.width(6.dp))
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
                                                    fontSize = 10.sp,
                                                )
                                            }
                                            if (!pack.complete) {
                                                Spacer(Modifier.width(6.dp))
                                                Text("缺 ${pack.missing.size} 项", color = Phi.Error, fontSize = 10.sp)
                                            }
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            pack.name + " · " + pack.fileCount + " 项" +
                                                if (pack.complete) "" else " · 缺 " + pack.missing.joinToString("、"),
                                            color = Phi.TextCaption,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    DprTextButton("删除", { pendingDelete = pack }, color = Phi.Error)
                                }
                            }
                        }
                        DprHint("支持 appendant.official / old / retri / rr（皮肤包）与 lava / water / spas / qzk / cp / message（演出包）。导入后皮肤在「渲染 → 资源包 → 资源包路径」里选，演出包按谱面自动取用；演出贴图是启动时缓存的，换包后重启应用生效。")
                        DprHint("也可以直接把 zip 拷到 $dataRoot/appendant，文件名必须是 appendant.<名字>.zip。")
                    }

                    SettingCat.Paths -> {
                        DprGroup("DPR · 路径") {
                            PathRow("输出目录", "Movies/DPRecorder（系统相册）", "打开相册", {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW).apply {
                                            type = "video/*"
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                            })
                            PrefDivider()
                            PathRow("临时目录", "$dataRoot/cache（应用缓存）", null, {})
                            PrefDivider()
                            PathRow("预设目录", "$dataRoot/configs", null, {})
                            PrefDivider()
                            PathRow("资源包目录", "$dataRoot/appendant（${packs.size} 个）", "刷新", { packRefresh++ })
                            PrefDivider()
                            PathRow("日志目录", dataRoot, null, {})
                            PrefDivider()
                            PathRow("FFmpeg", "系统内置 MediaCodec（无需 FFmpeg）", null, {})
                        }
                        DprGroup("编码器") {
                            InfoRow("AVC/H.264 编码器", if (encoders.first) "可用" else "不可用")
                            InfoRow("HEVC/H.265 编码器", if (encoders.second) "可用" else "不可用")
                            InfoRow("MPEG-4 编码器", if (encoders.third) "可用" else "不可用")
                        }
                        DprGroup("DPE") {
                            PathRow("DPE 输出目录", "Movies/DPRecorder（与 DPR 共用）", null, {})
                        }
                        DprHint("安卓端用 MediaCodec 直接编码，替代桌面版的 ffmpeg 外部程序；编码器选择在「渲染 → 参数 → 编码器」。")
                    }

                    SettingCat.Debug -> {
                        DprGroup("调试") {
                            PrefSwitch("显示调试项", "打开高级调试开关", s.debugEnabled) {
                                update { cur -> cur.copy(debugEnabled = it) }
                            }
                            if (s.debugEnabled) {
                                PrefDivider()
                                PrefTextField("AVC 编码器名称", s.encoderAvc) { v -> update { cur -> cur.copy(encoderAvc = v) } }
                                PrefDivider()
                                PrefTextField("HEVC 编码器名称", s.encoderHevc) { v -> update { cur -> cur.copy(encoderHevc = v) } }
                                DprHint("留空自动选择系统编码器。")
                            }
                        }
                    }

                    SettingCat.About -> {
                        DprGroup("关于") {
                            InfoRow("项目", "DPRecorder Android 移植 (v1.4.0)")
                            InfoRow("作者", "DaogeMM")
                            InfoRow("上游", "github.com/DaogeMM/DPRecorder")
                            PrefDivider()
                            LinkRow("查看仓库") { openUrl("https://github.com/DaogeMM/DPRecorder") }
                            PrefDivider()
                            LinkRow("Phira-Pro") { openUrl("https://github.com/Phira-Pro/Phira-Pro") }
                            PrefDivider()
                            LinkRow("开源许可证") { openUrl("https://github.com/DaogeMM/DPRecorder/blob/master/LICENSE") }
                        }
                        DprHint("本项目为非官方移植，资源与谱面版权归各自作者所有。")
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}

// ───────────────────────── 设置页小部件（DPSSimulator 设置行） ─────────────────────────

@Composable
private fun PrefDivider() {
    DprHairline(Modifier.background(Phi.Border1))
}

@Composable
private fun PrefSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Phi.TextSecondary, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(display, color = Phi.Accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(2.dp))
        PhiSlider(value = value, onValueChange = onChange, range = range)
    }
}

@Composable
private fun PrefSwitch(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Phi.Text, fontSize = 14.sp)
            if (desc.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(desc, color = Phi.TextCaption, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        Spacer(Modifier.width(10.dp))
        TogglePair(checked, onChange = onChange)
    }
}

@Composable
private fun PrefTextField(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp)) {
        Text(label, color = Phi.TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        DprTextField(value = value, onValueChange = onChange, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PathRow(label: String, value: String, action: String?, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Phi.TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(2.dp))
            Text(value, color = Phi.TextCaption, fontSize = 11.sp)
        }
        if (action != null) {
            Spacer(Modifier.width(8.dp))
            DprTextButton(action, onAction, color = Phi.Accent)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Phi.TextTertiary, fontSize = 12.sp, modifier = Modifier.width(126.dp))
        Text(value, color = Phi.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun LinkRow(label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Phi.Accent, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text("›", color = Phi.TextTertiary, fontSize = 16.sp)
    }
}
