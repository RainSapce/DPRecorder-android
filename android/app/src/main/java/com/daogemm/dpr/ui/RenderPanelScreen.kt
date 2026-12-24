package com.daogemm.dpr.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.AppendantStore
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「渲染」页 —— 桌面端 `RenderView.vue` + `ConfigView.vue` 的 1:1 复刻：
 *
 *  顶栏（40 dp：DPRecorder v1.4.0 · [Render|Editor]）
 *   → 左栏（280 dp，可折叠为 56 dp）：一级导航 + 锚点树（谱面信息 / 渲染组 / 谱面组）
 *   → 内容区（`#151517` 底、24 dp 内边距、滚动联动高亮）：
 *       · 谱面信息横幅（ChartHero：168 dp 高、曲绘 300×158、模糊底 0.55 + 两层遮罩）
 *       · 谱面信息表单（曲名/曲师/谱师/画师 2 栏；谱面文件…总分 3 栏；简介/Tip 整行）
 *       · 「渲染」组（预设配置 · 资源包 · 参数 · 音频）
 *       · 「谱面」组（元素 · 界面 · 玩家 · 按键 · 判定线 · 噪域 · 谱面修改 · 更多）
 *   → 贴底操作条（调整延时 … 游玩 / 预览 / 渲染，强调色实心）
 */
@Composable
fun RenderPanelScreen(
    chartEntry: ChartEntry?,
    activeTab: String,
    onTab: (String) -> Unit,
    onPickChart: () -> Unit,
    onPlay: () -> Unit,
    onPreview: () -> Unit,
    onRender: () -> Unit,
    onTweakOffset: () -> Unit,
    showPlayButton: Boolean = true,
    /** 导出进行中：游玩 / 预览 / 渲染按钮禁用（引擎单实例，导出中开谱面会冲突卡死）。 */
    busy: Boolean = false,
    onPart: (Part) -> Unit = {},
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val offsets = remember { mutableStateMapOf<String, Int>() }
    val collapsedSections = remember { mutableStateMapOf<String, Boolean>() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val toast: (String) -> Unit = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    var configRevision by remember { mutableStateOf(0) }
    // 谱面信息横幅（PhiSection hero）可折叠：折叠后只留横幅，隐藏下面的表单。
    var heroOpen by remember { mutableStateOf(true) }
    var presetName by remember { mutableStateOf(RenderPresets.DEFAULT) }
    var presetNames by remember { mutableStateOf(RenderPresets.names(context)) }
    var showSavePreset by remember { mutableStateOf(false) }
    var showImportPreset by remember { mutableStateOf(false) }
    var presetInput by remember { mutableStateOf("") }

    // 锚点定位：元素在根坐标里的 y（随滚动变化）+ 滚动视口顶在根坐标里的 y。
    // 分区嵌在分组里，boundsInParent() 相对的是分组内容而不是滚动内容 —— 以前拿它当
    // 滚动目标，点左栏会滚到错误位置。内容偏移 = 当前 scroll + (元素根 y − 视口顶 y)。
    val rootY = remember { mutableMapOf<String, Float>() }
    val viewportTop = remember { floatArrayOf(0f) }

    fun syncOffsets() {
        val top = viewportTop[0]
        rootY.forEach { (id, y) ->
            val v = (scroll.value + (y - top)).toInt().coerceAtLeast(0)
            if (offsets[id] != v) offsets[id] = v
        }
    }

    fun record(id: String, y: Float) {
        rootY[id] = y
        syncOffsets()
    }

    fun jump(id: String) {
        val y = rootY[id] ?: return
        val target = (scroll.value + (y - viewportTop[0])).toInt() - with(density) { 8.dp.roundToPx() }
        // 缓入缓出的滚动定位（约 0.4s），起步与到位都不生硬。
        scope.launch {
            scroll.animateScrollTo(target.coerceAtLeast(0), tween(420, easing = PhiEaseInOut))
        }
    }

    // 载入谱面时把谱面信息表单同步成它的元数据（桌面端 chartInfo 同义）
    LaunchedEffect(chartEntry?.path) {
        val e = chartEntry ?: return@LaunchedEffect
        RenderConfigData.set("info.name", e.name)
        RenderConfigData.set("info.composer", e.composer)
        RenderConfigData.set("info.charter", e.charter)
        RenderConfigData.set("info.illustrator", e.illustrator)
        RenderConfigData.set("info.chart", e.chartFile)
        RenderConfigData.set("info.music", e.musicFile)
        RenderConfigData.set("info.illustration", e.illustrationFile)
        RenderConfigData.set("diff", e.diff)
        RenderConfigData.set("info.intro", e.intro)
        RenderConfigData.set("info.tip", e.tip)
        // 难度文本：界面显示谱面自带的整串（AT Lv.16）；下发引擎时若未被用户改过，
        // toEngineJson 会按 info.difficulty 原值把它压回空串，避免加载页画出两个 AT。
        RenderConfigData.set("info.difficulty", e.difficulty)
        RenderConfigData.set("difficulty", e.difficulty)
        val lvl = if (e.lvl > 0f) e.lvl.toDouble() else e.level.toDoubleOrNull()
        lvl?.let {
            // 整数定数存 Int，输入框里显示 16 而不是 16.0（与桌面端一致）
            RenderConfigData.set("lvl", if (it == it.toInt().toDouble()) it.toInt() else it)
        }
        // FieldControl 用 remember(field.key) 只在首次组合读一次值；这里刚把谱面元数据
        // set 进去，必须 bump revision 让表单的 key(revision) 重建，否则字段保持空白。
        configRevision++
    }

    val renderSections = remember {
        RenderConfigData.renderSections.filter { it.id in setOf("sec-preset", "sec-respack", "sec-params", "sec-audio") }
    }
    // 上游 2026-12 起 Rizline 谱面也显示同一套谱面分组（Phi 样式固定开启，不再单列分区）。
    val chartSections = remember {
        val byId = RenderConfigData.chartSections.associateBy { it.id }
        buildList {
            byId["sec-render-item"]?.let { add(it) }
            byId["sec-chart-bg"]?.let { add(it) }
            RenderConfigData.renderSections.firstOrNull { it.id == "sec-player" }?.let { add(it) }
            byId["sec-chart-key"]?.let { add(it) }
            byId["sec-chart-line"]?.let { add(it) }
            byId["sec-block-area"]?.let { add(it) }
            byId["sec-chart-mod"]?.let { add(it) }
            byId["sec-more-chart"]?.let { add(it) }
        }
    }

    val hero = remember { DprNavLeaf("谱面信息", "sec-chart-info", sectionIcon("sec-chart-info")) }
    val navGroups = remember(renderSections, chartSections) {
        listOf(
            DprNavGroup(
                "渲染", "grp-render", sectionIcon("grp-render"),
                renderSections.map { DprNavLeaf(it.title, it.id, sectionIcon(it.id)) },
            ),
            DprNavGroup(
                "谱面", "grp-chart", sectionIcon("grp-chart"),
                chartSections.map { DprNavLeaf(it.title, it.id, sectionIcon(it.id)) },
            ),
        )
    }

    // 滚动联动高亮：取「最后一个 top ≤ 滚动位置 + 判定线」的锚点（与桌面端 onAnyScroll 同义）
    val thresholdPx = with(density) { 72.dp.roundToPx() }
    val activeAnchor by remember {
        derivedStateOf {
            val line = scroll.value + thresholdPx
            val hit = offsets.entries.filter { it.value <= line }.maxByOrNull { it.value }
            hit?.key ?: "sec-chart-info"
        }
    }

    DprScaffold(
        part = Part.of(activeTab),
        activeTab = activeTab,
        onTab = onTab,
        onPart = onPart,
        hero = hero,
        groups = navGroups,
        activeAnchor = activeAnchor,
        onAnchor = ::jump,
        bottomBar = {
            RenderActionBar(
                onTweakOffset = onTweakOffset,
                onPlay = onPlay,
                onPreview = onPreview,
                onRender = onRender,
                showPlayButton = showPlayButton,
                busy = busy,
            )
        },
    ) { _ ->
        Column(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned {
                    viewportTop[0] = it.positionInRoot().y
                    syncOffsets()
                }
                .verticalScroll(scroll)
                .padding(start = 24.dp, end = 24.dp, top = 24.dp),
        ) {
            // ── 谱面信息（PhiSection variant=hero）：横幅 + 谱面信息表单 ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { record("sec-chart-info", it.positionInRoot().y) },
            ) {
                Box(Modifier.fillMaxWidth()) {
                    ChartHero(entry = chartEntry, onPick = onPickChart)
                    // 右上角折叠箭头（桌面端 PhiSection hero 头的 chevron）：只折叠下面的表单。
                    if (chartEntry != null) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 10.dp, end = 12.dp)
                                .size(28.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { heroOpen = !heroOpen },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (heroOpen) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                contentDescription = if (heroOpen) "收起" else "展开",
                                tint = Phi.TextSecondary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
                if (chartEntry != null) {
                    AnimatedVisibility(
                        visible = heroOpen,
                        enter = expandVertically(tween(PhiDurMs, easing = PhiEaseOut)),
                        exit = shrinkVertically(tween(PhiDurMs, easing = PhiEaseIn)),
                    ) {
                        // revision 变化时重建表单，让 FieldControl 的 remember 重新读回
                        // LaunchedEffect 刚写入的谱面元数据（否则曲名/曲师等一直是空的）。
                        key(configRevision) { ChartInfoForm() }
                    }
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
            }

            // ── 「渲染」组（hero 后面第一组：桌面端把间距放宽到 32 dp） ──
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().onGloballyPositioned { record("grp-render", it.positionInRoot().y) }) {
            DprGroup("渲染") {
                renderSections.forEachIndexed { index, section ->
                    RenderSection(
                        section = section,
                        collapsed = collapsedSections,
                        offsets = offsets,
                        first = index == 0,
                        revision = configRevision,
                        onPositioned = { id, y -> record(id, y) },
                        presetRow = if (section.id == "sec-preset") {
                            {
                                PresetSection(
                                    presetName = presetName,
                                    presetNames = presetNames,
                                    onPick = { name ->
                                        presetName = name
                                        RenderPresets.apply(context, name)
                                        configRevision++
                                        toast("已应用预设：$name")
                                    },
                                    onSave = {
                                        presetInput = if (presetName == RenderPresets.DEFAULT) "" else presetName
                                        showSavePreset = true
                                    },
                                    onDelete = {
                                        if (RenderPresets.delete(context, presetName)) {
                                            presetName = RenderPresets.DEFAULT
                                            RenderPresets.apply(context, RenderPresets.DEFAULT)
                                            configRevision++
                                            presetNames = RenderPresets.names(context)
                                            toast("已删除预设")
                                        }
                                    },
                                    onExport = {
                                        clipboard.setText(AnnotatedString(RenderPresets.exportJson(context)))
                                        toast("已复制预设到剪贴板")
                                    },
                                    onImport = {
                                        presetInput = ""
                                        showImportPreset = true
                                    },
                                )
                            }
                        } else null,
                    )
                }
            }
            }
            Box(Modifier.fillMaxWidth().onGloballyPositioned { record("grp-chart", it.positionInRoot().y) }) {
            DprGroup("谱面") {
                chartSections.forEachIndexed { index, section ->
                    RenderSection(
                        section = section,
                        collapsed = collapsedSections,
                        offsets = offsets,
                        first = index == 0,
                        revision = configRevision,
                        onPositioned = { id, y -> record(id, y) },
                    )
                }
            }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showSavePreset) {
        PhiDialog(
            title = "保存预设",
            onDismissRequest = { showSavePreset = false },
            actions = {
                PhiDialogButton("取消", { showSavePreset = false })
                PhiDialogButton("保存", {
                    if (RenderPresets.save(context, presetInput)) {
                        presetName = presetInput.trim()
                        presetNames = RenderPresets.names(context)
                        showSavePreset = false
                        toast("已保存预设：$presetName")
                    } else {
                        toast("名字不能为空，也不能叫「默认」")
                    }
                }, primary = true)
            },
        ) {
            PhiDialogLine("把当前渲染参数存为一个命名预设。")
            Spacer(Modifier.height(10.dp))
            DprTextField(
                value = presetInput,
                onValueChange = { presetInput = it },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showImportPreset) {
        PhiDialog(
            title = "从剪贴板导入预设",
            onDismissRequest = { showImportPreset = false },
            actions = {
                PhiDialogButton("取消", { showImportPreset = false })
                PhiDialogButton("读取剪贴板", {
                    presetInput = clipboard.getText()?.text.orEmpty()
                })
                PhiDialogButton("导入", {
                    val count = RenderPresets.importJson(context, presetInput)
                    if (count > 0) {
                        presetNames = RenderPresets.names(context)
                        showImportPreset = false
                        toast("已导入 $count 个预设")
                    } else {
                        toast("剪贴板里没有可导入的预设")
                    }
                }, primary = true)
            },
        ) {
            PhiDialogLine("粘贴桌面端「导出到剪贴板」得到的预设 JSON。")
            Spacer(Modifier.height(10.dp))
            DprTextField(
                value = presetInput,
                onValueChange = { presetInput = it },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 预设配置分区：预设下拉 + 保存 / 删除 / 导出到剪贴板 / 从剪贴板导入（桌面端 1.4.0 同款动作）。 */
@Composable
private fun PresetSection(
    presetName: String,
    presetNames: List<String>,
    onPick: (String) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        DprDropdown(
            current = presetName,
            options = presetNames,
            onPick = onPick,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DprTextButton("保存", onSave, color = Phi.Accent)
            DprTextButton("删除", onDelete, color = Phi.TextSecondary, enabled = presetName != RenderPresets.DEFAULT)
            Spacer(Modifier.weight(1f))
            DprTextButton("导出到剪贴板", onExport, color = Phi.TextSecondary)
            DprTextButton("从剪贴板导入", onImport, color = Phi.TextSecondary)
        }
    }
}

/** 贴底操作条：桌面端 `.render-view__actions`（顶部 0.5 px 线、8/24 内边距、40 dp 按钮、8 dp 间隔）。 */
@Composable
private fun RenderActionBar(
    onTweakOffset: () -> Unit,
    onPlay: () -> Unit,
    onPreview: () -> Unit,
    onRender: () -> Unit,
    showPlayButton: Boolean,
    busy: Boolean = false,
) {
    Column(Modifier.fillMaxWidth().background(Phi.BgBase)) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
        if (busy) {
            Text(
                "正在渲染：可继续点「渲染」排队，游玩 / 预览请等渲染完成",
                color = Phi.TextDimmed,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 3.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DprTextButton("调整延时", onTweakOffset, enabled = !busy)
            Spacer(Modifier.weight(1f))
            if (showPlayButton) {
                DprButton("游玩", onPlay, accent = true, enabled = !busy)
                Spacer(Modifier.width(8.dp))
            }
            DprButton("预览", onPreview, accent = true, enabled = !busy)
            Spacer(Modifier.width(8.dp))
            // 渲染按钮在导出中也保持可点：新任务排进队列，不打断当前渲染。
            DprButton("渲染", onRender, accent = true, enabled = true)
        }
    }
}

// ───────────────────────── 谱面横幅（ChartHero.vue 1:1） ─────────────────────────

/**
 * 谱面横幅 —— 桌面端 `ChartHero.vue`：
 *  - 最小高 168 dp（空态 96 dp），底 `--phi-bg-layer-2`（`#2c2c2e`）；
 *  - 背景曲绘放大模糊：`blur(36px) saturate(1.4) opacity: 0.55`（这里用小图盒式模糊近似）；
 *  - 遮罩两层：横向 base 0% → 42% 处 55% → 100% 透明；纵向底 base → 向上 65% 透明；
 *  - 曲名 1.5 rem / 600；难度徽章 20 dp 高、`#545557` 底、白字 0.72 rem；
 *  - 曲师 / 画师 / 谱师各自独占一行（0.85 rem，键 caption 0.78 rem）；
 *  - 右侧曲绘 300 dp 宽、2048:1080（窄屏 @900 降到 208 dp），0.5 px 描边；下方 0.7 rem 路径。
 */
@Composable
internal fun ChartHero(entry: ChartEntry?, onPick: () -> Unit, fixedHeight: Dp? = null) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 900.dp
        val coverW = if (narrow) 208.dp else 300.dp
        val coverH = coverW * 1080f / 2048f
        val nameSize = if (narrow) 20.sp else 24.sp
        val heroMin = if (entry == null) 96.dp else 168.dp

        Box(
            Modifier
                .fillMaxWidth()
                .then(if (fixedHeight != null) Modifier.height(fixedHeight) else Modifier.heightIn(min = heroMin))
                .background(Phi.BgLayer2)
                .clipToBounds(),
        ) {
            val cover = entry?.illustrationPath
            if (cover != null) {
                // 背景图/遮罩必须用 matchParentSize：fillMaxSize 在无界高度下会退回
                // 按曲绘自身宽高比（2048:1080）撑高整个横幅，把 168dp 的横幅拉成半屏。
                ChartBackdrop(cover, Modifier.matchParentSize())
                // 纵向：底部 base 全不透明，向上 65% 处透明
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(
                            0f to Phi.BgBase.copy(alpha = 0f),
                            0.35f to Phi.BgBase.copy(alpha = 0f),
                            1f to Phi.BgBase,
                        ),
                    ),
                )
                // 横向：base 0% → 42% 处 55% → 100% 透明
                Box(
                    Modifier.matchParentSize().background(
                        Brush.horizontalGradient(
                            0f to Phi.BgBase,
                            0.42f to Phi.BgBase.copy(alpha = 0.55f),
                            1f to Phi.BgBase.copy(alpha = 0f),
                        ),
                    ),
                )
            }

            if (entry == null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onPick,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "点击选择谱面文件（也可以把谱面拖到这里）",
                        color = Phi.TextCaption,
                        fontSize = 15.2.sp,
                    )
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 168.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onPick,
                        )
                        .padding(start = 20.dp, end = 36.dp, top = 20.dp, bottom = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            entry.name.ifBlank { "曲名" },
                            color = Phi.Text,
                            fontSize = nameSize,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = nameSize * 1.25f,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .height(20.dp)
                                    .background(Phi.TrackThumb, RectangleShape)
                                    .padding(horizontal = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    chartLevelText(entry),
                                    color = Color.White,
                                    fontSize = 11.5.sp,
                                    letterSpacing = 0.69.sp,
                                )
                            }
                        }
                        val credits = listOf(
                            "曲师" to entry.composer,
                            "画师" to entry.illustrator,
                            "谱师" to entry.charter,
                        ).filter { it.second.isNotBlank() }
                        credits.forEach { (k, v) ->
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(k, color = Phi.TextCaption, fontSize = 12.5.sp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    v,
                                    color = Phi.TextSecondary,
                                    fontSize = 13.6.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(20.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Box(
                            Modifier
                                .width(coverW)
                                .height(coverH)
                                .background(Phi.BgLayer3, RectangleShape)
                                .border(0.5.dp, Phi.Border3, RectangleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (entry.illustrationPath != null) {
                                ChartJacket(entry.illustrationPath)
                            } else {
                                Icon(
                                    Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = Phi.TextCaption,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            entry.path,
                            color = Phi.TextCaption,
                            fontSize = 11.2.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(coverW),
                        )
                    }
                }
            }
        }
    }
}

/** 横幅背景：曲绘糊成色斑（`opacity: 0.55`，见 ChartHero）。 */
@Composable
private fun ChartBackdrop(path: String, modifier: Modifier = Modifier) {
    var bitmap by remember(path) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { decodeBlurred(path, targetWidth = 128, radius = 6, passes = 3) }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop,
            alpha = 0.55f,
        )
    }
}

@Composable
private fun ChartJacket(path: String) {
    var bitmap by remember(path) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}

// ───────────────────────── 谱面信息表单（RenderView chart-info 插槽） ─────────────────────────

/** 谱面信息表单：曲名/曲师/谱师/画师 2 栏 → 文件/难度/定数/偏移/总分 3 栏 → 简介/Tip 整行。 */
@Composable
private fun ChartInfoForm() {
    val byKey = RenderConfigData.chartInfoFields.associateBy { it.key }
    fun cell(key: String) = CfgCell(
        label = byKey[key]?.label ?: key,
        control = { byKey[key]?.let { FieldControl(it) } },
    )
    // 与桌面端 `RenderView.vue` 的 chart-info 插槽一致：12 个条目同一个两栏网格
    // （曲名│曲师 / 谱师│画师 / 谱面文件│音乐文件 / 曲绘文件│难度标识 / 定数│难度文本 / 偏移│总分），
    // 简介与 Tip 各自独占一行、放在第二个网格（全 full 条目的网格不画栏间竖线）。
    DprConfigGrid(
        cells = listOf(
            "info.name", "info.composer",
            "info.charter", "info.illustrator",
            "info.chart", "info.music",
            "info.illustration", "diff",
            "lvl", "difficulty",
            "offsetMs", "scoreTotal",
        ).map { cell(it) },
        preferColumns = 2,
    )
    DprConfigGrid(
        cells = listOf("info.intro", "info.tip").map { cell(it).copy(full = true, labelWidth = 160.dp) },
        preferColumns = 1,
        topPadding = 0.dp,
    )
}

// ───────────────────────── 二级分区（PhiSection.vue 1:1） ─────────────────────────

/**
 * 二级分区 —— 桌面端 `PhiSection.vue`：
 *  - 顶部 0.5 px 细线（第一条不画）、margin-top 16 dp；
 *  - 标题行 44 dp、左右 8 dp、标题 1 rem 600 纯白、前面一根 3×15 短竖条、右端 chevron；
 *  - 组体左右内边距 8 / 19 dp、上下 4 / 16 dp，左侧 9 dp 处一条 1 px 导引竖线；
 *  - 内容直接铺 `.cfg-grid`（无填充底、无卡片）。
 */
@Composable
private fun RenderSection(
    section: SectionDef,
    collapsed: MutableMap<String, Boolean>,
    offsets: MutableMap<String, Int>,
    first: Boolean,
    revision: Int = 0,
    onPositioned: (String, Float) -> Unit = { _, _ -> },
    presetRow: (@Composable () -> Unit)? = null,
) {
    val open = collapsed[section.id] != true
    Column(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { onPositioned(section.id, it.positionInRoot().y) }
            .padding(top = if (first) 0.dp else 16.dp),
    ) {
        if (!first) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { collapsed[section.id] = open }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).height(15.dp).background(Phi.Border4))
            Spacer(Modifier.width(8.dp))
            Text(
                section.title,
                color = Phi.Text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 21.sp,
            )
            Spacer(Modifier.weight(1f))
            Text(if (open) "▴" else "▾", color = Phi.TextTertiary, fontSize = 12.sp)
        }
        // 桌面端 PhiSection 的 `v-expand-transition`：分区体高度展开/收起 0.2s。
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(PhiDurMs, easing = PhiEaseOut)),
            exit = shrinkVertically(tween(PhiDurMs, easing = PhiEaseIn)),
        ) {
            // 导引竖线：位于 section 左缘 9 dp，贯穿整个 body。用 drawBehind 按实际高度画，
            // 不用 IntrinsicSize —— 里面的 DprConfigGrid 用了 BoxWithConstraints（SubcomposeLayout），
            // 固有测量会抛 "SubcomposeLayout does not support intrinsic measurements"。
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 9.dp)
                    .drawBehind {
                        val x = 0.5.dp.toPx()
                        drawLine(
                            color = Phi.Border2,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    .padding(start = 10.dp, top = 4.dp, end = 8.dp, bottom = 16.dp),
            ) {
                if (presetRow != null) {
                    key(revision) { presetRow() }
                } else {
                    // 套用预设 / 导入后 revision 变化，重置所有输入框的 remember 缓存
                    key(revision) { FieldGrid(section.fields) }
                }
            }
        }
    }
}

/** 整行的长字段（桌面端 `.cfg-item--full`）：文件名格式 / 资源包 / 水印。 */
private val wideKeys = setOf("fileNameFormat", "resPackPath", "watermark")

/** 字段网格：把 FieldDef 适配成桌面端 `.cfg-grid` 的 CfgCell。 */
@Composable
private fun FieldGrid(fields: List<FieldDef>) {
    val context = LocalContext.current
    // 配置联动（拖影 / 鬼影 / 透明背景 / 罗马模式）改了别的字段时刷新整张表。
    val revision = RenderConfigData.revision
    // 资源包是否齐全决定「按键描边 / 岩浆噪域 / Milthm UI」显不显示；读 zip 放 IO 线程，读一次缓存。
    var packs by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(revision) {
        packs = withContext(Dispatchers.IO) {
            AppendantStore.list(context).associate { it.name to it.complete }
        }
    }
    val cells = fields
        .filter { RenderConfigData.isFieldVisible(packs, it.key) }
        .map { f ->
            key(f.key, revision) {
                CfgCell(
                    label = f.label,
                    full = f.key in wideKeys,
                    control = { FieldCell(f) },
                )
            }
        }
    DprConfigGrid(cells = cells, preferColumns = 3)
}

// ───────────────────────── 字段控件 ─────────────────────────

/** 桌面端 `DebugFieldSettings.vue` 的项（顺序即写回名单的顺序）。 */
private val LINE_DEBUG_FIELDS = listOf(
    "id" to "判定线序号", "parent" to "父判定线", "height" to "判定线高度", "ulp" to "精度警告",
    "z" to "层级", "aui" to "界面归属", "anchor" to "锚点", "kind" to "类型", "rot" to "角度",
)
private val NOTE_DEBUG_FIELDS = listOf(
    "line" to "判定线序号", "time" to "判定时刻", "height" to "判定线高度", "base" to "高度差",
    "angle" to "角度", "speed" to "速度", "above" to "所在侧", "fake" to "假按键",
)

/**
 * 一个字段：普通字段直接画控件；桌面端三级菜单（`PhiSubMenu`）的字段在行尾多一枚齿轮
 * （开关型只有开着才出；`gearAlways` 的输入框常驻），点开是半透明微调弹窗。
 */
@Composable
private fun FieldCell(field: FieldDef) {
    val revision = RenderConfigData.revision
    var textValue by remember(field.key, revision) { mutableStateOf(RenderConfigData.get(field.key).toString()) }
    val debugGear = field.key == "chartDebugNote" || field.key == "chartDebugLine"
    val showGear = when {
        field.children.isNotEmpty() -> field.gearAlways || textValue == "true"
        debugGear -> (textValue.toDoubleOrNull() ?: 0.0) > 0.0
        else -> false
    }
    var dialogOpen by remember { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (showGear) {
            Box(
                Modifier
                    .size(30.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { dialogOpen = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = "微调",
                    tint = Phi.TextTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            FieldControl(field) { textValue = it }
        }
    }

    if (dialogOpen) {
        val screenWidth = LocalConfiguration.current.screenWidthDp.dp
        val dialogMax = (screenWidth * 0.6f).coerceAtLeast(320.dp)
        when (field.key) {
            "chartDebugNote" -> DebugFieldDialog(field, NOTE_DEBUG_FIELDS, dialogMax) { dialogOpen = false }
            "chartDebugLine" -> DebugFieldDialog(field, LINE_DEBUG_FIELDS, dialogMax) { dialogOpen = false }
            else -> SubMenuDialog(field, dialogMax) { dialogOpen = false }
        }
    }
}

/** 齿轮微调弹窗：88% 半透明底、居中标题、条目一行两个（桌面端 `PhiSubMenu` 弹窗同款）。 */
@Composable
private fun SubMenuDialog(field: FieldDef, maxWidth: Dp, onDismiss: () -> Unit) {
    PhiDialog(
        title = field.label,
        onDismissRequest = onDismiss,
        maxWidth = maxWidth,
        actions = {},
    ) {
        val cells = field.children.map { child ->
            CfgCell(
                label = child.label,
                full = child.key in wideKeys,
                control = { FieldCell(child) },
            )
        }
        DprConfigGrid(cells = cells, preferColumns = 2)
    }
}

/** 调试文本弹窗：勾选项拼成逗号名单写回 `chartDebugLineFields` / `chartDebugNoteFields`。 */
@Composable
private fun DebugFieldDialog(
    field: FieldDef,
    items: List<Pair<String, String>>,
    maxWidth: Dp,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    fun tokens(v: String) = v.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    var current by remember(field.key) { mutableStateOf(RenderConfigData.get(field.key).toString()) }
    val on = tokens(current).toSet()
    fun toggle(name: String, checked: Boolean) {
        val set = tokens(current).toMutableSet()
        if (checked) set.add(name) else set.remove(name)
        val next = items.map { it.first }.filter { it in set }.joinToString(",")
        current = next
        RenderConfigData.set(field.key, next)
        RenderConfigData.save(context)
    }
    PhiDialog(
        title = field.label,
        onDismissRequest = onDismiss,
        maxWidth = maxWidth,
        actions = {},
    ) {
        val cells = items.map { (name, label) ->
            CfgCell(label = label, control = { TogglePair(name in on, onChange = { toggle(name, it) }) })
        }
        DprConfigGrid(cells = cells, preferColumns = 2)
    }
}

@Composable
private fun FieldControl(field: FieldDef, onValueChange: (String) -> Unit = {}) {
    val context = LocalContext.current
    val revision = RenderConfigData.revision
    var value by remember(field.key, revision) { mutableStateOf(RenderConfigData.get(field.key).toString()) }
    val enabled = RenderConfigData.isFieldEnabled(field.key)
    fun commit(v: Any) {
        value = v.toString()
        onValueChange(value)
        RenderConfigData.setWithCoupling(field.key, v)
        RenderConfigData.save(context)
        // 与设置页重叠的几项反写过去，避免两页显示不一致。
        if (field.key in setOf("volumeMusic", "volumeSfx", "offsetMs", "speed", "renderJudgeRange")) {
            GameSettings.applyFromRender(context)
        }
    }
    if (field.key == "resPackPath") {
        ResPackField(value) { commit(it) }
        return
    }
    when (field.type) {
        FieldType.Switch -> TogglePair(value == "true", onChange = { commit(it) }, enabled = enabled)
        is FieldType.Options -> DprDropdown(
            current = value,
            options = field.type.items,
            onPick = { commit(it) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        )
        FieldType.Number, FieldType.Time, FieldType.Text, FieldType.Color -> DprTextField(
            value = value,
            onValueChange = { raw ->
                val v = if (field.type == FieldType.Number || field.type == FieldType.Time) {
                    raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: raw
                } else raw
                commit(v)
            },
            numeric = field.type == FieldType.Number || field.type == FieldType.Time,
            enabled = enabled,
            placeholder = if (field.key == "info.tip") "留空则随机选择" else "",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 「资源包路径」下拉：列 `appendant/` 里齐全的皮肤包。 */
@Composable
private fun ResPackField(current: String, onPick: (String) -> Unit) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var packs by remember { mutableStateOf<List<AppendantStore.Pack>>(emptyList()) }

    LaunchedEffect(expanded) {
        if (expanded) {
            packs = withContext(Dispatchers.IO) { AppendantStore.skins(context) }
        }
    }

    val label = if (current.isBlank()) "[默认]" else AppendantStore.displayName(current)

    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(42.dp)
                .background(Phi.Input, RectangleShape)
                .border(1.dp, if (expanded) Phi.Accent else Phi.Border3, RectangleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                modifier = Modifier.weight(1f),
                color = Phi.Text,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("▾", color = Phi.TextTertiary, fontSize = 12.sp)
        }
        DprPopupMenu(expanded = expanded, onDismiss = { expanded = false }, minWidth = 240.dp) {
            DprPopupItem("[默认]  内置皮肤", onClick = { onPick("[默认]"); expanded = false })
            packs.forEach { pack ->
                DprPopupItemCustom(onClick = { onPick(pack.path); expanded = false }) {
                    Text("${pack.display}  ${pack.fileCount} 项", color = Phi.Text, fontSize = 14.sp)
                    Text(pack.name, color = Phi.TextCaption, fontSize = 11.sp)
                }
            }
            if (packs.isEmpty()) {
                DprPopupItem(
                    "appendant/ 里还没有皮肤包，去「设置 → 资源包」导入",
                    onClick = { expanded = false },
                )
            }
        }
    }
}
