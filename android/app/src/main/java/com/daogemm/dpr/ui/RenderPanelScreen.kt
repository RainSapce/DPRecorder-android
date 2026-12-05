package com.daogemm.dpr.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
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
 * 渲染页整体缩放系数。
 *
 * 桌面版就是按 1:1 的 dp 排的，这里保持 100%，和原版一一对应。
 * （曾经放大到 1.25/1.55，字是大了，但网格、间距、字号比例全和原版对不上。）
 */
private const val UI_SCALE = 1.0f

/**
 * DPR 桌面版「渲染」页的 Android 复刻。
 *
 * 版式对齐上游 `ConfigView.vue` / `App.vue`：
 *   顶栏（DPRecorder v1.2.8 · Render / Editor）
 *   → 左侧一级导航（渲染 / 批量 / 任务）+ 锚点树（谱面信息 / 谱面）
 *   → 谱面信息横幅卡（标题 / 键·曲师·谱师·谱面 / 曲绘 / 路径）
 *   → 「渲染」组（预设配置 · 资源包 · 参数 · 音频 · 玩家 · 更多）
 *   → 「谱面」组（元素 · 界面 · 按键 · 判定线 · 噪域 · 谱面修改 · 更多）
 *   → 贴底操作条（调整延时 / 预览 / 渲染）
 *
 * 字段一律三列网格，左标签右控件；开关是原版那对 `✓` `×` 双按钮。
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
    val baseDensity = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(baseDensity.density * UI_SCALE, baseDensity.fontScale),
    ) {
        RenderPanelContent(
            chartEntry, activeTab, onTab, onPickChart, onPlay, onPreview, onRender, onTweakOffset, onPart,
        )
    }
}

@Composable
private fun RenderPanelContent(
    chartEntry: ChartEntry?,
    activeTab: String,
    onTab: (String) -> Unit,
    onPickChart: () -> Unit,
    onPlay: () -> Unit,
    onPreview: () -> Unit,
    onRender: () -> Unit,
    onTweakOffset: () -> Unit,
    onPart: (Part) -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val offsets = remember { mutableStateMapOf<String, Int>() }
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }

    fun jump(id: String) {
        scope.launch { scroll.animateScrollTo((offsets[id] ?: 0).coerceAtLeast(0)) }
    }

    Column(Modifier.fillMaxSize().background(Phi.BgPage)) {
        // ── 顶栏 ── 与其它页同一份：DPRecorder + [Render|Editor] 切换器。
        // 安卓没有窗口概念，不画最小化/最大化/关闭。
        DprTopBar(Part.of(activeTab), onPart)

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // ── 左侧导航 ──
            Column(
                Modifier
                    .width(178.dp)
                    .fillMaxHeight()
                    .background(Phi.NavFill)
                    .padding(vertical = 6.dp),
            ) {
                RailItem("\u25C8", "渲染", activeTab == "渲染") { onTab("渲染") }
                RailItem("\u25A4", "批量", activeTab == "批量") { onTab("批量") }
                RailItem("\u2261", "任务", activeTab == "任务") { onTab("任务") }

                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border1))
                Spacer(Modifier.height(4.dp))

                // 锚点树（可折叠，点一条跳一段，和桌面端一样）
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    TreeGroup(
                        "谱面信息",
                        listOf("谱面信息" to "sec-chart-info"),
                        collapsed,
                        ::jump,
                    )
                    TreeGroup(
                        "谱面",
                        (RenderConfigData.renderSections + RenderConfigData.chartSections)
                            .map { it.title to it.id },
                        collapsed,
                        ::jump,
                    )
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border1))
                RailItem("\u2699", "设置", false) { onTab("设置") }
            }

            // ── 内容区 ──
            // 底色用 `--phi-bg-page`（#232324）：桌面端整个渲染页就是这一层色，
            // 分区靠「细线 + 栏间竖线」分，不靠给每块铺一层更亮的底。
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(Phi.BgPage)
                    .verticalScroll(scroll)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                ChartHeader(entry = chartEntry, onPick = onPickChart, offsets = offsets)
                Spacer(Modifier.height(10.dp))

                // 「渲染」组
                GroupHeader("渲染", "grp-render", collapsed, offsets)
                if (collapsed["grp-render"] != true) {
                    RenderConfigData.renderSections.forEach { RenderSection(it, collapsed, offsets) }
                }
                Spacer(Modifier.height(16.dp))
                // 「谱面」组
                GroupHeader("谱面", "grp-chart", collapsed, offsets)
                if (collapsed["grp-chart"] != true) {
                    RenderConfigData.chartSections.forEach { RenderSection(it, collapsed, offsets) }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        // ── 贴底操作条 ──
        // 桌面端 `.render-view__actions`：只有一条顶部 0.5px 细线，没有填充底
        // （它贴在页面底色上），按钮是 `v-btn variant="text"`，最右那个「渲染」是实心强调色。
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
        Row(
            Modifier
                .fillMaxWidth()
                .height(46.dp)
                .background(Phi.BgPage)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarButton("调整延时", onTweakOffset)
            Spacer(Modifier.weight(1f))
            // 纯自动渲染工具：不再提供手动打谱入口，统一 autoplay 预览。
            BarButton("预览", onPreview)
            Spacer(Modifier.width(4.dp))
            BarButton("渲染", onRender, accent = true)
        }
    }
}

// ───────────────────────── 顶栏以下的小部件 ─────────────────────────

@Composable
private fun RailItem(icon: String, label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            // 选中项是 `--phi-nav-item-active`（#43454a），不是卡片底色
            .background(if (active) Phi.NavActive else Color.Transparent)
            .clickable { onClick() }
            .padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 选中项左侧一条蓝色竖条，和原版导航一致。
        Box(
            Modifier
                .width(2.dp)
                .height(14.dp)
                .background(if (active) Phi.Accent else Color.Transparent),
        )
        Spacer(Modifier.width(8.dp))
        Text(icon, color = if (active) Phi.Accent else Phi.TextTertiary, fontSize = 11.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            color = if (active) Phi.Text else Phi.TextSecondary,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun TreeGroup(
    title: String,
    anchors: List<Pair<String, String>>,
    collapsed: MutableMap<String, Boolean>,
    onJump: (String) -> Unit,
) {
    val key = "tree-$title"
    val open = collapsed[key] != true
    Row(
        Modifier
            .fillMaxWidth()
            .height(28.dp)
            .clickable { collapsed[key] = open }
            .padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (open) "▾" else "▸", color = Phi.TextDimmed, fontSize = 9.sp)
        Spacer(Modifier.width(6.dp))
        Text(title, color = Phi.TextTertiary, fontSize = 10.sp)
    }
    if (open) {
        anchors.forEach { (label, id) ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(24.dp)
                    .clickable { onJump(id) }
                    .padding(start = 30.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, color = Phi.TextDimmed, fontSize = 10.sp)
            }
        }
    }
}

/**
 * 底栏按钮 —— 桌面端 `v-btn variant="text"`：无底、无描边、白字，
 * 最右那个「渲染」套 `gradient-primary`（实心强调色 + 反色字）。
 */
@Composable
private fun BarButton(label: String, onClick: () -> Unit, accent: Boolean = false) {
    Box(
        Modifier
            .height(32.dp)
            .background(if (accent) Phi.Accent else Color.Transparent, RectangleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (accent) Phi.OnPrimary else Phi.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (accent) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

/**
 * 谱面信息横幅：曲绘模糊铺底（桌面端那层 banner 背景）+ 压暗渐变 + 大标题/元信息 + 右侧曲绘。
 * 点击进选谱。
 */
@Composable
private fun ChartHeader(entry: ChartEntry?, onPick: () -> Unit, offsets: MutableMap<String, Int>) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(142.dp)
            .background(Phi.BgLayer1)
            .onGloballyPositioned { offsets["sec-chart-info"] = it.boundsInParent().top.toInt() }
            .clickable { onPick() }
            .clipToBounds(),
    ) {
        // 严格对齐桌面端 ChartHero.vue：
        //   .chart-hero__bg      { opacity: 0.55; filter: blur(36px) saturate(1.4) }
        //   .chart-hero__scrim   {
        //     linear-gradient(90deg, base 0%, base 55% 42%, transparent 100%),
        //     linear-gradient(0deg,  base 0%, transparent 65%)
        //   }
        // 两层遮罩叠加，横向渐变在上（和 CSS 多背景顺序一致）。
        ChartBackdrop(entry?.illustrationPath)
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    // CSS 的 0deg 是从下往上：底部 base 全不透明，向上 65% 处透明。
                    // Compose 的 verticalGradient 是从上往下，所以透明段是顶部 35%。
                    Brush.verticalGradient(
                        0f to Phi.BgBase.copy(alpha = 0f),
                        0.35f to Phi.BgBase.copy(alpha = 0f),
                        1f to Phi.BgBase,
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Phi.BgBase,
                        0.42f to Phi.BgBase.copy(alpha = 0.55f),
                        1f to Phi.BgBase.copy(alpha = 0f),
                    ),
                ),
        )

        Row(
            Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Text(
                    entry?.name ?: "点击选择谱面",
                    color = if (entry != null) Phi.Text else Phi.TextTertiary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                if (entry != null) {
                    Row(
                        Modifier
                            .background(Phi.BgLayer3)
                            .border(1.dp, Phi.Border2, RectangleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            chartLevelText(entry),
                            color = Phi.TextSecondary,
                            fontSize = 9.sp,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                MetaRow("曲师", "—")
                MetaRow("画师", "—")
                MetaRow("谱师", entry?.charter?.takeIf { it.isNotBlank() } ?: "—")
            }
            Spacer(Modifier.width(16.dp))
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    Modifier
                        .width(196.dp)
                        .height(98.dp)
                        .background(Phi.BgLayer3)
                        .border(1.dp, Phi.Border1, RectangleShape),
                ) {
                    ChartJacket(entry?.illustrationPath)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    entry?.path?.substringAfterLast('/') ?: "点击选择谱面",
                    color = Phi.TextTertiary,
                    fontSize = 8.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 横幅背景：曲绘糊成色斑，再压一层暗渐变（见 ChartHeader）。 */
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
            // ChartHero.vue 的 .chart-hero__bg 是 opacity: 0.55，
            // 再叠两层 scrim；这里必须保留 0.55，不能改成 1。
            alpha = 0.55f,
        )
    }
}

@Composable
private fun MetaRow(key: String, value: String) {
    Row(Modifier.height(17.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(key, color = Phi.TextDimmed, fontSize = 9.sp, modifier = Modifier.width(38.dp))
        Text(value, color = Phi.TextSecondary, fontSize = 10.sp, maxLines = 1)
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

// ───────────────────────── 分组 / 字段网格 ─────────────────────────

/**
 * 一级分组标题 —— 桌面端 `PhiGroup.vue`。
 *
 * 特征：46px 高、整条 `--phi-interactive-hover`（8% 白）填充底、**左侧 3px 强调色竖条
 * 贯穿整个高度**、标题 1.05rem / 700 / 纯白、右侧 chevron。
 * 组与组之间不画线 —— 填充底本身就够分隔了。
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
            .clickable { collapsed[id] = open },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左边那条 3dp 强调色竖条（桌面端是 `border-left: 3px solid var(--phi-accent)`，
        // 贯穿整条标题带，不是一小段）
        Box(Modifier.width(3.dp).fillMaxHeight().background(Phi.Accent))
        Spacer(Modifier.width(12.dp))
        Text(title, color = Phi.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(if (open) "▴" else "▾", color = Phi.TextTertiary, fontSize = 11.sp)
        Spacer(Modifier.width(12.dp))
    }
}

/**
 * 二级分区 —— 桌面端 `PhiSection.vue`。
 *
 * 和一级分组必须明显区分开，所以这里**没有填充底**：只有顶部一条 0.5px 细线，
 * 标题 1rem / 600 / 次级字色，前面一根 3×15 的短竖条当「子项」标记；
 * 展开后内容左侧还有一条 1px 导引竖线，把分区「挂」在这条线上。
 */
@Composable
private fun RenderSection(
    section: SectionDef,
    collapsed: MutableMap<String, Boolean>,
    offsets: MutableMap<String, Int>,
) {
    val open = collapsed[section.id] != true
    Column(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { offsets[section.id] = it.boundsInParent().top.toInt() },
    ) {
        // 分区之间的 0.5px 细线（第一条也画：它紧跟在分组标题带下面，正好是分界）
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
        Row(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clickable { collapsed[section.id] = open }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).height(15.dp).background(Phi.Border4))
            Spacer(Modifier.width(8.dp))
            Text(
                section.title,
                color = Phi.TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(if (open) "▴" else "▾", color = Phi.TextTertiary, fontSize = 10.sp)
        }
        if (open) {
            Row(Modifier.fillMaxWidth()) {
                // 内容左侧那条导引竖线（桌面端挂在 `.phi-section__body::before`）
                Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
                FieldGrid(section.fields)
            }
        }
    }
}

/**
 * 三列网格：字段按「从左到右、再换行」排列，和桌面端 `.cfg-grid` 一致。
 *
 * 栏与栏之间那两条 1px 竖线是这个版式的骨架（桌面端是 `.cfg-grid::before/::after`，
 * 落在 1/3 与 2/3 处）。占满整行的字段（文件名格式 / 资源包路径 / 水印）会把网格
 * 打断成前后两块 —— 桌面端靠 `:not(:has(...))` 去掉整行网格的竖线，这里用「分块」
 * 达到同样的效果：长输入框里不会横穿一条线。
 */
private val wideKeys = setOf("fileNameFormat", "resPackPath", "watermark")

@Composable
private fun FieldGrid(fields: List<FieldDef>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        var i = 0
        while (i < fields.size) {
            if (fields[i].key in wideKeys) {
                FieldCell(fields[i], Modifier.fillMaxWidth())
                i += 1
                continue
            }
            val run = ArrayList<FieldDef>()
            while (i < fields.size && fields[i].key !in wideKeys) {
                run += fields[i]
                i += 1
            }
            GridBlock(run)
        }
    }
}

/** 一块连续的三列网格（外面那两条栏间竖线画在这里）。 */
@Composable
private fun GridBlock(fields: List<FieldDef>) {
    val drawRules = fields.size > 1
    Column(
        Modifier
            .fillMaxWidth()
            .drawWithContent {
                drawContent()
                if (!drawRules) return@drawWithContent
                val stroke = 1f
                val color = Phi.Border2
                val x1 = size.width / 3f
                val x2 = size.width * 2f / 3f
                drawLine(color, Offset(x1, 0f), Offset(x1, size.height), stroke)
                drawLine(color, Offset(x2, 0f), Offset(x2, size.height), stroke)
            },
    ) {
        var rowStart = 0
        while (rowStart < fields.size) {
            val rowFields = fields.subList(rowStart, minOf(rowStart + 3, fields.size))
            Row(Modifier.fillMaxWidth()) {
                repeat(3) { slot ->
                    val f = rowFields.getOrNull(slot)
                    if (f != null) {
                        FieldCell(f, Modifier.weight(1f))
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            rowStart += 3
        }
    }
}

@Composable
private fun FieldCell(field: FieldDef, modifier: Modifier) {
    // 「文件名格式」这种长标签的字段压窄标签区，把宽度让给输入框。
    val labelWidth = if (field.key in wideKeys) 58.dp else 84.dp
    Row(
        modifier.height(32.dp).padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            field.label,
            modifier = Modifier.width(labelWidth),
            color = Phi.TextSecondary,
            fontSize = 10.sp,
            maxLines = 1,
        )
        Box(Modifier.weight(1f)) { FieldControl(field) }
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
    when (val type = field.type) {
        FieldType.Switch -> TogglePair(value == "true", onChange = { commit(it) })
        is FieldType.Options -> {
            var expanded by remember { mutableStateOf(false) }
            Box {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .background(Phi.BgLayer3)
                        .border(1.dp, Phi.Border1, RectangleShape)
                        .clickable { expanded = true }
                        .padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(value, modifier = Modifier.weight(1f), color = Phi.Text, fontSize = 10.sp, maxLines = 1)
                    Text("▾", color = Phi.TextDimmed, fontSize = 8.sp)
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier.background(Phi.BgLayer2).border(1.dp, Phi.Border2, RectangleShape),
                ) {
                    type.items.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(item, color = Phi.Text, fontSize = 11.sp) },
                            onClick = { commit(item); expanded = false },
                        )
                    }
                }
            }
        }
        FieldType.Number, FieldType.Time, FieldType.Text, FieldType.Color -> {
            // 自绘输入框：Material3 的 OutlinedTextField 最小高度 56dp，压到 24dp 会裁字。
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = { raw ->
                    val v = if (type == FieldType.Number || type == FieldType.Time) {
                        raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: raw
                    } else raw
                    commit(v)
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (type == FieldType.Number || type == FieldType.Time) KeyboardType.Number else KeyboardType.Text,
                ),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.sp, color = Phi.Text),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Phi.Accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .background(Phi.BgLayer3)
                            .border(1.dp, Phi.Border1, RectangleShape)
                            .padding(horizontal = 7.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { inner() }
                },
            )
        }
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
                .height(24.dp)
                .background(Phi.BgLayer3)
                .border(1.dp, Phi.Border1, RectangleShape)
                .clickable { expanded = true }
                .padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, modifier = Modifier.weight(1f), color = Phi.Text, fontSize = 10.sp, maxLines = 1)
            Text("▾", color = Phi.TextDimmed, fontSize = 8.sp)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(Phi.BgLayer2).border(1.dp, Phi.Border2, RectangleShape),
        ) {
            DropdownMenuItem(
                text = { Text("[默认]  内置皮肤", color = Phi.Text, fontSize = 11.sp) },
                onClick = { onPick("[默认]"); expanded = false },
            )
            packs.forEach { pack ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("${pack.display}  ${pack.fileCount} 项", color = Phi.Text, fontSize = 11.sp)
                            Text(pack.name, color = Phi.TextDimmed, fontSize = 9.sp)
                        }
                    },
                    onClick = { onPick(pack.path); expanded = false },
                )
            }
            if (packs.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("appendant/ 里还没有皮肤包，去「设置 → 资源包」导入", color = Phi.TextDimmed, fontSize = 10.sp) },
                    onClick = { expanded = false },
                )
            }
        }
    }
}

/**
 * 原版开关：桌面端 `design/config.css` 的 `.cfg-switch`。
 *
 * 它不是「两个分开的小方块」，而是**一个整体**：一圈 `--phi-border-l3` 外框、
 * 左右各占一半、中间一条 `--phi-border-l2` 分界线、直角、无滑块；
 * **灰底只给选中的那一格**（`--phi-interactive-active`），另一格保持透明。
 * 记号只有被选中那半边保留语义色（开 = 绿勾、关 = 红叉），另一半是 caption 灰。
 *
 * 桌面端是 96×42（对齐 Vuetify 的 40px 输入框）；这里按行高 24dp 等比缩到 56×24，
 * 保证和同一行的输入框一样高。
 */
@Composable
fun TogglePair(
    on: Boolean,
    onChange: (Boolean) -> Unit,
    width: Dp = 56.dp,
    height: Dp = 24.dp,
) {
    Row(
        Modifier
            .width(width)
            .height(height)
            .border(1.dp, Phi.Border3, RectangleShape),
    ) {
        SwitchCell("✓", on, Phi.SwitchOn, Modifier.weight(1f)) { onChange(true) }
        // 两格中间那条分界线（桌面端 `.cfg-switch__opt--no` 的 border-left）
        Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
        SwitchCell("×", !on, Phi.SwitchOff, Modifier.weight(1f)) { onChange(false) }
    }
}

@Composable
private fun SwitchCell(
    mark: String,
    selected: Boolean,
    markColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .fillMaxHeight()
            .background(if (selected) Phi.Active else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(mark, color = if (selected) markColor else Phi.TextCaption, fontSize = 11.sp)
    }
}

/** 「批量 / 任务」等页面的公共外壳（顶栏 + 标题 + 空状态）。 */
@Composable
fun PlaceholderScreen(title: String, activeTab: String, message: String, onTab: (String) -> Unit) {
    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        Row(
            Modifier.fillMaxWidth().height(34.dp).background(Phi.NavFill),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(10.dp))
            Text("DPRecorder  v1.2.8", color = Phi.Text, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            listOf("渲染", "批量", "任务", "设置").forEach { tab ->
                Text(
                    tab,
                    color = if (tab == activeTab) Phi.Accent else Phi.TextDimmed,
                    fontSize = 10.sp,
                    modifier = Modifier.clickable { onTab(tab) }.padding(horizontal = 8.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.fillMaxSize().padding(24.dp)) {
            Text(title, color = Phi.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(message, modifier = Modifier.align(Alignment.Center), color = Phi.TextDimmed, fontSize = 12.sp)
        }
    }
}
