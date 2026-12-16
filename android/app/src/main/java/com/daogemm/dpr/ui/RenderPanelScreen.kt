package com.daogemm.dpr.ui

import android.graphics.BitmapFactory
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.AppendantStore
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「渲染」页 —— 版式对齐桌面端 `ConfigView.vue` / `App.vue`，手机窄屏按 DPSSimulator
 * 的设置列表方式排成单列，宽屏恢复桌面端的三列网格。
 *
 *  顶栏（DPRecorder v1.4.0 · Render / Editor）
 *   → 窄屏：底栏导航 + 抽屉里的「渲染 / 批量 / 任务 / 设置」与锚点树
 *     宽屏：左侧常驻栏（同 DPSSimulator 的 rail）+ 右侧内容 + 锚点树
 *   → 谱面信息横幅（曲绘模糊底 + 两层遮罩，原样照 `ChartHero.vue`）
 *   → 「渲染」组（预设配置 · 资源包 · 参数 · 音频 · 玩家 · 更多）
 *   → 「谱面」组（元素 · 界面 · 按键 · 判定线 · 噪域 · 谱面修改 · 更多）
 *   → 贴底操作条（调整延时 / 预览 / 渲染）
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
    onPart: (Part) -> Unit = {},
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val offsets = remember { mutableStateMapOf<String, Int>() }
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }

    fun jump(id: String) {
        scope.launch { scroll.animateScrollTo((offsets[id] ?: 0).coerceAtLeast(0)) }
    }

    val anchors = remember {
        buildList {
            add(DprAnchor("谱面信息", "sec-chart-info"))
            add(DprAnchor("渲染"))
            RenderConfigData.renderSections.forEach { add(DprAnchor(it.title, it.id)) }
            add(DprAnchor("谱面"))
            RenderConfigData.chartSections.forEach { add(DprAnchor(it.title, it.id)) }
        }
    }

    DprScaffold(
        part = Part.of(activeTab),
        activeTab = activeTab,
        onTab = onTab,
        onPart = onPart,
        anchors = anchors,
        onAnchor = ::jump,
        bottomBar = {
            RenderActionBar(
                onTweakOffset = onTweakOffset,
                onPlay = onPlay,
                onPreview = onPreview,
                onRender = onRender,
                showPlayButton = showPlayButton,
            )
        },
    ) { compact ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(
                    horizontal = if (compact) 12.dp else 20.dp,
                    vertical = if (compact) 10.dp else 14.dp,
                ),
        ) {
            ChartHeader(entry = chartEntry, onPick = onPickChart, offsets = offsets, compact = compact)
            Spacer(Modifier.height(if (compact) 12.dp else 16.dp))

            GroupHeader("渲染", "grp-render", collapsed, offsets)
            if (collapsed["grp-render"] != true) {
                RenderConfigData.renderSections.forEach { RenderSection(it, collapsed, offsets, compact) }
            }
            Spacer(Modifier.height(16.dp))

            GroupHeader("谱面", "grp-chart", collapsed, offsets)
            if (collapsed["grp-chart"] != true) {
                RenderConfigData.chartSections.forEach { RenderSection(it, collapsed, offsets, compact) }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** 贴底操作条：桌面端 `.render-view__actions`，一条 0.5 dp 顶线 + 贴页面底色的按钮。 */
@Composable
private fun RenderActionBar(
    onTweakOffset: () -> Unit,
    onPlay: () -> Unit,
    onPreview: () -> Unit,
    onRender: () -> Unit,
    showPlayButton: Boolean,
) {
    Column(Modifier.fillMaxWidth().background(Phi.BgPage)) {
        DprHairline(Modifier.background(Phi.Border3))
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DprTextButton("调整延时", onTweakOffset, color = Phi.TextSecondary)
            Spacer(Modifier.weight(1f))
            if (showPlayButton) {
                DprButton("游玩", onPlay)
                Spacer(Modifier.width(8.dp))
            }
            DprButton("预览", onPreview)
            Spacer(Modifier.width(8.dp))
            DprButton("渲染", onRender, accent = true)
        }
    }
}

// ───────────────────────── 谱面信息横幅 ─────────────────────────

/**
 * 谱面信息横幅：曲绘模糊铺底（桌面端 `ChartHero.vue` 的 banner 背景）+ 两层压暗遮罩 +
 * 大标题/元信息 + 右侧曲绘。整块可点，进系统文件选择器选谱。
 */
@Composable
private fun ChartHeader(
    entry: ChartEntry?,
    onPick: () -> Unit,
    offsets: MutableMap<String, Int>,
    compact: Boolean,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (compact) 166.dp else 178.dp)
            .background(Phi.BgSurface)
            .border(1.dp, Phi.Border2, RectangleShape)
            .onGloballyPositioned { offsets["sec-chart-info"] = it.boundsInParent().top.toInt() }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onPick,
            )
            .clipToBounds(),
    ) {
        // 严格对齐桌面端 ChartHero.vue：
        //   .chart-hero__bg    { opacity: 0.55; filter: blur(36px) saturate(1.4) }
        //   .chart-hero__scrim {
        //     linear-gradient(90deg, base 0%, base 55% 42%, transparent 100%),
        //     linear-gradient(0deg,  base 0%, transparent 65%)
        //   }
        ChartBackdrop(entry?.illustrationPath)
        Box(
            Modifier.fillMaxSize().background(
                // CSS 的 0deg 从下往上：底部 base 全不透明，向上 65% 处透明。
                Brush.verticalGradient(
                    0f to Phi.BgBase.copy(alpha = 0f),
                    0.35f to Phi.BgBase.copy(alpha = 0f),
                    1f to Phi.BgBase,
                ),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to Phi.BgBase,
                    0.42f to Phi.BgBase.copy(alpha = 0.55f),
                    1f to Phi.BgBase.copy(alpha = 0f),
                ),
            ),
        )

        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Text(
                    entry?.name ?: "点击选择谱面",
                    color = if (entry != null) Phi.Text else Phi.TextTertiary,
                    fontSize = if (compact) 22.sp else 26.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .background(Phi.BgRaised, RectangleShape)
                            .border(1.dp, Phi.Border2, RectangleShape)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Text(chartLevelText(entry), color = Phi.TextSecondary, fontSize = 11.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (entry == null) "点击选择谱面文件" else "点击更换谱面",
                        color = if (entry == null) Phi.Accent else Phi.TextCaption,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                MetaRow("曲师", entry?.composer?.takeIf { it.isNotBlank() } ?: "—")
                MetaRow("画师", entry?.illustrator?.takeIf { it.isNotBlank() } ?: "—")
                MetaRow("谱师", entry?.charter?.takeIf { it.isNotBlank() } ?: "—")
            }
            Spacer(Modifier.width(12.dp))
            val jacketW = if (compact) 106.dp else 200.dp
            val jacketH = if (compact) 60.dp else 112.dp
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    Modifier
                        .width(jacketW)
                        .height(jacketH)
                        .background(Phi.BgRaised, RectangleShape)
                        .border(1.dp, Phi.Border2, RectangleShape),
                ) {
                    ChartJacket(entry?.illustrationPath)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    entry?.path?.substringAfterLast('/') ?: "未选择文件",
                    color = Phi.TextTertiary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(jacketW),
                )
            }
        }
    }
}

/** 横幅背景：曲绘糊成色斑（`opacity: 0.55`，见 ChartHeader）。 */
@Composable
private fun ChartBackdrop(path: String?) {
    var bitmap by remember(path) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching { decodeBlurred(path) }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alpha = 0.55f,
        )
    }
}

@Composable
private fun MetaRow(key: String, value: String) {
    Row(Modifier.height(19.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(key, color = Phi.TextDimmed, fontSize = 11.sp, modifier = Modifier.width(36.dp))
        Text(
            value,
            color = Phi.TextSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChartJacket(path: String?) {
    if (path == null) return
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

// ───────────────────────── 分组 / 字段列表 ─────────────────────────

/**
 * 一级分组标题 —— 桌面端 `PhiGroup.vue`：左侧 3 dp 强调色竖条贯穿整条标题带、7% 白填充底。
 */
@Composable
private fun GroupHeader(
    title: String,
    id: String,
    collapsed: MutableMap<String, Boolean>,
    offsets: MutableMap<String, Int>,
) {
    val open = collapsed[id] != true
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .onGloballyPositioned { offsets[id] = it.boundsInParent().top.toInt() }
            .background(Phi.Hover)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { collapsed[id] = open },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(Phi.Accent))
        Spacer(Modifier.width(12.dp))
        Text(title, color = Phi.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(if (open) "▴" else "▾", color = Phi.TextTertiary, fontSize = 12.sp)
        Spacer(Modifier.width(12.dp))
    }
}

/**
 * 二级分区 —— 桌面端 `PhiSection.vue`：无填充底、标题 14 sp 次级字色 + 3×16 短竖条；
 * 展开后内容装在一块 `SURFACE_1` 的直角卡片里（DPSSimulator 的面板观感）。
 */
@Composable
private fun RenderSection(
    section: SectionDef,
    collapsed: MutableMap<String, Boolean>,
    offsets: MutableMap<String, Int>,
    compact: Boolean,
) {
    val open = collapsed[section.id] != true
    Column(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { offsets[section.id] = it.boundsInParent().top.toInt() }
            .padding(bottom = 6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { collapsed[section.id] = open }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).height(16.dp).background(Phi.Border4))
            Spacer(Modifier.width(9.dp))
            Text(
                section.title,
                color = Phi.TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(if (open) "▴" else "▾", color = Phi.TextTertiary, fontSize = 11.sp)
        }
        if (open) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Phi.BgSurface, RectangleShape)
                    .border(1.dp, Phi.Border2, RectangleShape),
            ) {
                FieldGrid(section.fields, compact)
            }
        }
    }
}

/** 长输入框独占一整行（在宽屏多列网格里会打断分块）。 */
private val wideKeys = setOf("fileNameFormat", "resPackPath", "watermark")

/**
 * 字段列表：窄屏单列（DPSSimulator 设置页那种「左标签、右控件」的列表行），
 * 宽屏按内容宽度排 2~3 列（桌面端 `.cfg-grid`），整行的长字段单独占一行。
 */
@Composable
private fun FieldGrid(fields: List<FieldDef>, compact: Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = when {
            compact -> 1
            maxWidth >= 860.dp -> 3
            maxWidth >= 520.dp -> 2
            else -> 1
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            var i = 0
            var first = true
            while (i < fields.size) {
                if (fields[i].key in wideKeys || columns == 1) {
                    if (!first) DprHairline(Modifier.background(Phi.Border1))
                    first = false
                    FieldRow(fields[i], Modifier.fillMaxWidth(), compact)
                    i += 1
                    continue
                }
                // 连续的普通字段按 columns 分块
                val run = ArrayList<FieldDef>()
                while (i < fields.size && fields[i].key !in wideKeys) {
                    run += fields[i]
                    i += 1
                }
                run.chunked(columns).forEach { row ->
                    if (!first) DprHairline(Modifier.background(Phi.Border1))
                    first = false
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { f -> FieldRow(f, Modifier.weight(1f), compact) }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldRow(field: FieldDef, modifier: Modifier, compact: Boolean) {
    Row(
        modifier.heightIn(min = if (compact) 48.dp else 44.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            field.label,
            modifier = Modifier.weight(1f),
            color = Phi.TextSecondary,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.width(if (compact) 152.dp else 164.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            FieldControl(field)
        }
    }
}

@Composable
private fun FieldControl(field: FieldDef) {
    val context = LocalContext.current
    var value by remember(field.key) { mutableStateOf(RenderConfigData.get(field.key).toString()) }
    fun commit(v: Any) {
        value = v.toString()
        RenderConfigData.set(field.key, v)
        RenderConfigData.save(context)
        // 与设置页重叠的几项反写过去，避免两页显示不一致。
        if (field.key in setOf("volumeMusic", "volumeSfx", "offsetMs", "speed", "renderJudgeRange")) {
            GameSettings.applyFromRender(context)
        }
    }
    // 资源包路径不让人手打绝对路径：直接列 `appendant/` 里能用的皮肤包。
    if (field.key == "resPackPath") {
        ResPackField(value) { commit(it) }
        return
    }
    when (field.type) {
        FieldType.Switch -> TogglePair(value == "true", onChange = { commit(it) })
        is FieldType.Options -> DprDropdown(
            current = value,
            options = field.type.items,
            onPick = { commit(it) },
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
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 「资源包路径」下拉：列 `appendant/` 里齐全的皮肤包。
 *
 * 引擎那边 `resPackPath` 只认「包路径」或 `null`（`null` 走内置皮肤），所以「[默认]」
 * 提交的是空串，由 `toEngineJson` 转成 NULL。没有可选项时给一句提示，而不是留个空下拉。
 */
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
                .height(36.dp)
                .background(Phi.BgSurface)
                .border(1.dp, Phi.Border3, RectangleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                modifier = Modifier.weight(1f),
                color = Phi.Text,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("▾", color = Phi.TextDimmed, fontSize = 10.sp)
        }
        androidx.compose.material3.DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(Phi.BgRaised).border(1.dp, Phi.Border2, RectangleShape),
        ) {
            androidx.compose.material3.DropdownMenuItem(
                text = { Text("[默认]  内置皮肤", color = Phi.Text, fontSize = 13.sp) },
                onClick = { onPick("[默认]"); expanded = false },
            )
            packs.forEach { pack ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Column {
                            Text("${pack.display}  ${pack.fileCount} 项", color = Phi.Text, fontSize = 13.sp)
                            Text(pack.name, color = Phi.TextDimmed, fontSize = 10.sp)
                        }
                    },
                    onClick = { onPick(pack.path); expanded = false },
                )
            }
            if (packs.isEmpty()) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("appendant/ 里还没有皮肤包，去「设置 → 资源包」导入", color = Phi.TextDimmed, fontSize = 11.sp) },
                    onClick = { expanded = false },
                )
            }
        }
    }
}
