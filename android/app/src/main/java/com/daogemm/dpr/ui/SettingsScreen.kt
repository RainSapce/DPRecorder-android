package com.daogemm.dpr.ui

import android.content.Intent
import android.media.MediaCodecList
import android.net.Uri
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.engine.AppendantStore
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 设置页：上游 SettingsView 的常规项 + 游玩参数，DPR 直角深色风格。 */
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

    // ── 资源包（appendant）列表 ──
    // 目录里的 zip 由引擎按固定包名找（`dps::core::appendant`），这里只负责把用户下载的包
    // 拷进去并点名缺哪个文件 —— 皮肤包缺一个文件 `ResourcePack::load` 就整包失败。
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

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        DprTopBarTabs(Part.of("设置"), onTab)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("设置", color = Phi.Text, fontSize = 19.sp)

            DprGroup("游玩") {
                SliderRow("音乐音量", s.musicVolume, 0f..1f, "${(s.musicVolume * 100).toInt()}%") { v ->
                    update { cur -> cur.copy(musicVolume = v) }
                }
                SliderRow("音效音量", s.sfxVolume, 0f..1f, "${(s.sfxVolume * 100).toInt()}%") { v ->
                    update { cur -> cur.copy(sfxVolume = v) }
                }
                SliderRow("谱面偏移", s.offsetMs, -200f..200f, String.format(Locale.US, "%+.0f ms", s.offsetMs)) { v ->
                    update { cur -> cur.copy(offsetMs = v) }
                }
                SliderRow("下落速度", s.speed, 0.5f..2f, String.format(Locale.US, "%.2fx", s.speed)) { v ->
                    update { cur -> cur.copy(speed = v) }
                }
                SwitchRow("显示判定范围", "在判定线周围画出判定区", s.showJudgeRange) {
                    update { cur -> cur.copy(showJudgeRange = it) }
                }
                // 应用恒为 autoplay 自动渲染，手动打谱已移除，故不再提供该开关。
                SwitchRow("低分辨率模式", "半分辨率渲染再放大，噪域卡顿时开启", s.lowResolution) {
                    update { cur -> cur.copy(lowResolution = it) }
                }
                SwitchRow("自动调整偏移", "根据打击偏差自动修正谱面偏移", s.autoTweakOffset) {
                    update { cur -> cur.copy(autoTweakOffset = it) }
                }
                SwitchRow("双击暂停", "双击屏幕暂停", s.doubleClickToPause) {
                    update { cur -> cur.copy(doubleClickToPause = it) }
                }
                Hint("改完后重新进入谱面生效。")
            }

            DprGroup("常规") {
                SwitchRow("打印错误到日志", "把引擎错误写入 logcat", s.printStderr) {
                    update { cur -> cur.copy(printStderr = it) }
                }
                SwitchRow("显示帧率", "游玩画面左上角显示 FPS", s.showFps) {
                    update { cur -> cur.copy(showFps = it) }
                }
                SwitchRow("打印预览统计", "预览时显示时间/连击/分数/判定数", s.printPreviewStats) {
                    update { cur -> cur.copy(printPreviewStats = it) }
                }
                SwitchRow("列表默认展开", "谱面列表默认展开全部分组", s.listExpand) {
                    update { cur -> cur.copy(listExpand = it) }
                }
                SwitchRow("预览全屏", "预览时隐藏系统栏（安卓常驻全屏）", s.previewFullscreen) {
                    update { cur -> cur.copy(previewFullscreen = it) }
                }
                SwitchRow("启用游玩按钮", "渲染页底部显示「游玩」", s.enablePlayButton) {
                    update { cur -> cur.copy(enablePlayButton = it) }
                }
                SliderRow("任务条宽度", s.stripWidth.toFloat(), 15f..100f, "${s.stripWidth}") { v ->
                    update { cur -> cur.copy(stripWidth = v.toInt()) }
                }
                DprButton("重置全部设置", { confirmReset = true })
            }

            DprGroup("资源包（appendant）") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (packs.isEmpty()) "还没有资源包" else "已安装 ${packs.size} 个",
                        color = Phi.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    DprButton("导入 zip", { packImporter.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) })
                }
                packs.forEach { pack ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(pack.display, color = Phi.Text, fontSize = 11.sp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    pack.kind.label,
                                    color = if (pack.kind == AppendantStore.Kind.Skin) Phi.Accent else Phi.TextDimmed,
                                    fontSize = 9.sp,
                                    modifier = Modifier
                                        .border(1.dp, Phi.Border3, RectangleShape)
                                        .padding(horizontal = 4.dp),
                                )
                                if (!pack.complete) {
                                    Spacer(Modifier.width(6.dp))
                                    Text("缺 ${pack.missing.size} 项", color = Color(0xFFE07076), fontSize = 9.sp)
                                }
                            }
                            Text(
                                pack.name + " · " + pack.fileCount + " 项" +
                                    if (pack.complete) "" else " · 缺 " + pack.missing.joinToString("、"),
                                color = Phi.TextCaption,
                                fontSize = 9.sp,
                                maxLines = 1,
                            )
                        }
                        Text(
                            "删除",
                            color = Phi.TextDimmed,
                            fontSize = 10.sp,
                            modifier = Modifier.clickable { pendingDelete = pack }.padding(horizontal = 6.dp),
                        )
                    }
                }
                Hint("支持 appendant.official / old / retri / rr（皮肤包）与 lava / water / spas / qzk / cp / message（演出包）。导入后皮肤在「渲染 → 资源包 → 资源包路径」里选，演出包按谱面自动取用；演出贴图是启动时缓存的，换包后重启应用生效。")
                Hint("也可以直接把 zip 拷到 $dataRoot/appendant，文件名必须是 appendant.<名字>.zip。")
            }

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
                PathRow("临时目录", "$dataRoot/cache（应用缓存）", null, {})
                PathRow("预设目录", "$dataRoot/configs", null, {})
                PathRow("资源包目录", "$dataRoot/appendant（${packs.size} 个）", "刷新", { packRefresh++ })
                PathRow("日志目录", dataRoot, null, {})
                PathRow("FFmpeg", "系统内置 MediaCodec（无需 FFmpeg）", null, {})
                InfoRow("AVC/H.264 编码器", if (encoders.first) "可用" else "不可用")
                InfoRow("HEVC/H.265 编码器", if (encoders.second) "可用" else "不可用")
                InfoRow("MPEG-4 编码器", if (encoders.third) "可用" else "不可用")
                Hint("安卓端用 MediaCodec 直接编码，替代桌面版的 ffmpeg 外部程序；编码器选择在「渲染 → 参数 → 编码器」。")
            }

            DprGroup("DPE") {
                PathRow("DPE 输出目录", "Movies/DPRecorder（与 DPR 共用）", null, {})
            }

            DprGroup("调试") {
                SwitchRow("显示调试项", "打开高级调试开关", s.debugEnabled) {
                    update { cur -> cur.copy(debugEnabled = it) }
                }
                if (s.debugEnabled) {
                    TextRow("AVC 编码器名称", s.encoderAvc) { v -> update { cur -> cur.copy(encoderAvc = v) } }
                    TextRow("HEVC 编码器名称", s.encoderHevc) { v -> update { cur -> cur.copy(encoderHevc = v) } }
                    Hint("留空自动选择系统编码器。")
                }
            }

            DprGroup("关于") {
                InfoRow("项目", "DPRecorder Android 移植 (v1.2.8)")
                InfoRow("作者", "DaogeMM")
                InfoRow("上游", "github.com/DaogeMM/DPRecorder")
                LinkRow("查看仓库") { openUrl("https://github.com/DaogeMM/DPRecorder") }
                LinkRow("Phira-Pro") { openUrl("https://github.com/Phira-Pro/Phira-Pro") }
                LinkRow("开源许可证") { openUrl("https://github.com/DaogeMM/DPRecorder/blob/master/LICENSE") }
                Hint("本项目为非官方移植，资源与谱面版权归各自作者所有。")
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Phi.TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(display, color = Phi.Accent, fontSize = 12.sp)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun SwitchRow(label: String, tip: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Phi.TextSecondary, fontSize = 12.sp)
            Text(tip, color = Phi.TextCaption, fontSize = 10.sp)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .width(38.dp)
                .height(22.dp)
                .background(if (checked) Phi.Accent else Phi.Input)
                .border(1.dp, Phi.Border3, RectangleShape)
                .clickable { onChange(!checked) },
            contentAlignment = Alignment.Center,
        ) {
            Text(if (checked) "开" else "关", color = if (checked) Phi.OnPrimary else Phi.TextCaption, fontSize = 10.sp)
        }
    }
}

@Composable
private fun PathRow(label: String, value: String, action: String?, onAction: () -> Unit) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Text(label, color = Phi.TextSecondary, fontSize = 11.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, color = Phi.TextCaption, fontSize = 10.sp, modifier = Modifier.weight(1f))
            if (action != null) {
                Text(action, color = Phi.Accent, fontSize = 11.sp, modifier = Modifier.clickable { onAction() })
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = Phi.TextTertiary, fontSize = 11.sp, modifier = Modifier.width(110.dp))
        Text(value, color = Phi.Text, fontSize = 11.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TextRow(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, color = Phi.TextSecondary, fontSize = 11.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = Phi.Text),
            cursorBrush = SolidColor(Phi.Accent),
            modifier = Modifier
                .fillMaxWidth()
                .background(Phi.Input)
                .border(1.dp, Phi.Border3, RectangleShape)
                .padding(8.dp),
        )
    }
}

@Composable
private fun LinkRow(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Phi.Accent,
        fontSize = 11.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable { onClick() },
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Phi.TextCaption, fontSize = 10.sp, modifier = Modifier.padding(vertical = 6.dp))
}
