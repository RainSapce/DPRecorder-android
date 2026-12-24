package com.daogemm.dpr.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * 窗口的两个部分，对应桌面端 `DPR/src/parts.ts` 里的 `PARTS`。
 *
 * 桌面端是一个窗口里换「换哪条线」：`Render`（录制/渲染）与 `Editor`（谱面编辑与工具）。
 * 这里的骨架按桌面端 `App.vue` 1:1 复刻：40 px 标题栏、280 px 侧栏（可折叠成 56 px rail）、
 * `--phi-bg-base` 内容区 + 左侧 0.5 px 分隔线。
 */
enum class Part(val label: String, val nav: List<String>, val home: String) {
    /** 录制与渲染：渲染 / 批量 / 任务。 */
    Render("Render", listOf("渲染", "批量", "任务"), "渲染"),

    /** 谱面编辑与工具：编辑窗口 / 谱面修改 / 噪域播放器 / Malody 导入。 */
    Editor(
        "Editor",
        listOf("编辑窗口", "谱面修改", "分数计算器", "噪域播放器", "Malody 导入", "Berry 导入", "Riztime 合并", "Pjsk 导入"),
        "编辑窗口",
    );

    companion object {
        /** 由当前页面的标签反查它属于哪一部分（设置页两边共用，归 Render）。 */
        fun of(tab: String): Part = entries.firstOrNull { tab in it.nav } ?: Render
    }
}

/** 正与编辑器并排（只占 1/4 屏）时为 true：脚手架此时不画顶栏 / 侧栏，整块让给内容。 */
val LocalDprEmbedded = compositionLocalOf { false }

/**
 * 动效令牌（保持桌面端 0.2s 时长与「直角、克制」的整体风格，缓动换成自然加减速曲线）：
 *  - [PhiEase]      桌面端标准曲线 `cubic-bezier(0.4, 0, 0.2, 1)`（兼容保留）；
 *  - [PhiEaseInOut] 对称缓入缓出：起步慢、中段快、收尾慢（`cubic-bezier(0.65, 0, 0.35, 1)`）；
 *  - [PhiEaseOut]   缓出（进场）：起步快、收尾柔和停住（`cubic-bezier(0.22, 1, 0.36, 1)`）；
 *  - [PhiEaseIn]    缓入（退场）：起步慢、离开时加速（`cubic-bezier(0.55, 0, 1, 0.45)`）。
 */
val PhiEase = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
val PhiEaseInOut = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
val PhiEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
val PhiEaseIn = CubicBezierEasing(0.55f, 0f, 1f, 0.45f)
const val PhiDurMs = 200

/** 颜色过渡：对称缓入缓出，避免匀速硬切。 */
@Composable
fun phiColor(target: Color, label: String = "phiColor"): Color =
    animateColorAsState(targetValue = target, animationSpec = tween(PhiDurMs, easing = PhiEaseInOut), label = label).value

/** 侧栏里的一个叶子锚点（对应桌面端 `renderGroups[].children[]`）。 */
data class DprNavLeaf(val label: String, val id: String, val icon: ImageVector? = null)

/** 侧栏里的一个分组（对应桌面端 `renderGroups[]`：标题可折叠 + 子项）。 */
data class DprNavGroup(
    val title: String,
    val id: String,
    val icon: ImageVector? = null,
    val leaves: List<DprNavLeaf> = emptyList(),
)

/** 一级导航项（DPRecorder 的 Render / Editor 两个部分）。 */
private fun navIcon(label: String): ImageVector = when (label) {
    "渲染" -> Icons.Outlined.PlayArrow
    "批量" -> Icons.Outlined.List
    "任务" -> Icons.Outlined.CheckCircle
    "编辑窗口" -> Icons.Outlined.Edit
    "谱面修改" -> Icons.Outlined.Build
    "分数计算器" -> Icons.Outlined.Star
    "Berry 导入", "Riztime 合并", "Pjsk 导入" -> Icons.Outlined.Add
    "噪域播放器" -> Icons.Outlined.PlayArrow
    "Malody 导入" -> Icons.Outlined.Add
    "设置" -> Icons.Outlined.Settings
    "主页" -> Icons.Outlined.Home
    else -> Icons.Outlined.Info
}

/** 渲染页各分区的图标（桌面端用 mdi，这里用 Material 图标近似）。 */
internal fun sectionIcon(id: String): ImageVector = when (id) {
    "sec-chart-info" -> Icons.Outlined.Home
    "grp-render", "sec-preset" -> Icons.Outlined.Star
    "sec-respack" -> Icons.Outlined.Build
    "sec-params" -> Icons.Outlined.Settings
    "sec-audio" -> Icons.Outlined.PlayArrow
    "grp-chart", "sec-render-item", "sec-chart-key", "sec-block-area", "sec-chart-mod" -> Icons.Outlined.List
    "sec-chart-bg" -> Icons.Outlined.Edit
    "sec-player" -> Icons.Outlined.Person
    "sec-chart-line" -> Icons.Outlined.PlayArrow
    "sec-more-render", "sec-more-chart" -> Icons.Outlined.MoreVert
    else -> Icons.Outlined.List
}

/** 极细的分隔线（0.5 dp，桌面端 0.5 px 的同款）。 */
@Composable
fun DprHairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border2))
}

// ───────────────────────── 自适应外壳（桌面端 App.vue 复刻） ─────────────────────────

/**
 * 页面骨架：标题栏（40 dp）+ 左侧常驻栏（280 dp，可折叠成 56 dp rail）+ 内容区 + 贴底操作条。
 *
 * 结构与取值对齐桌面端 `App.vue`：
 *  - 标题栏：`DPRecorder v1.4.0` + 紧挨着的 `[Render | Editor]` 切换器；
 *  - 侧栏：品牌行 + 折叠按钮（28×28）、一级导航（36 dp 行高、18 dp 图标）、
 *    渲染页的两级锚点树（分组可折叠、叶子缩进 28 dp）、底部「设置」；
 *  - 内容区：`--phi-bg-base`（`#151517`）底，左侧 0.5 dp 描边；
 *  - 窄屏（< 720 dp）默认折叠成 56 dp 图标 rail（与桌面端 `railCollapsed` 同形），可随时展开。
 */
@Composable
fun DprScaffold(
    part: Part,
    activeTab: String,
    onTab: (String) -> Unit,
    /** 顶部 Render/Editor 切换。留空时回落到 `onTab(part.home)`，避免各页漏传导致点不动。 */
    onPart: ((Part) -> Unit)? = null,
    hero: DprNavLeaf? = null,
    groups: List<DprNavGroup> = emptyList(),
    activeAnchor: String? = null,
    onAnchor: (String) -> Unit = {},
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable (compact: Boolean) -> Unit,
) {
    val embedded = LocalDprEmbedded.current
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Phi.BgBase)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        if (embedded) {
            Box(Modifier.fillMaxSize()) { content(true) }
            return@BoxWithConstraints
        }
        val compact = maxWidth < 720.dp
        var collapsedOverride by remember { mutableStateOf<Boolean?>(null) }
        val collapsed = collapsedOverride ?: compact
        // 侧栏宽度可拖动（桌面端 `.phi-nav__handle`：200–520，默认 280，持久化）。
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("dpr_ui", android.content.Context.MODE_PRIVATE) }
        var navWidth by remember {
            mutableStateOf(prefs.getFloat("navWidth", 280f).coerceIn(200f, 520f).dp)
        }
        // 侧栏折叠/展开时宽度过渡 0.2s（桌面端 `.phi-nav { transition: width ... }`）；
        // 拖动把手期间必须跟手，用 snap 关掉过渡（对应桌面端 `.phi-nav--resizing { transition: none }`）。
        var resizing by remember { mutableStateOf(false) }
        val sidebarWidth by animateDpAsState(
            targetValue = if (collapsed) 56.dp else navWidth,
            animationSpec = if (resizing) snap() else tween(PhiDurMs, easing = PhiEaseInOut),
            label = "navWidth",
        )
        Column(Modifier.fillMaxSize()) {
            DprTopBar(part = part, onPart = onPart ?: { target -> onTab(target.home) })
            Row(Modifier.weight(1f).fillMaxWidth()) {
                DprSidebar(
                    part = part,
                    activeTab = activeTab,
                    onTab = onTab,
                    hero = hero,
                    groups = groups,
                    activeAnchor = activeAnchor,
                    onAnchor = onAnchor,
                    collapsed = collapsed,
                    onToggleCollapsed = { collapsedOverride = !collapsed },
                    modifier = Modifier
                        .width(sidebarWidth)
                        .fillMaxHeight(),
                )
                if (!collapsed) {
                    // 右缘拖拽把手：12 dp 触控区，中间画 0.5 dp 分隔线；拖动改 navWidth。
                    val latestWidth = rememberUpdatedState(navWidth)
                    Box(
                        Modifier
                            .width(12.dp)
                            .fillMaxHeight()
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { resizing = true },
                                    onDragEnd = {
                                        resizing = false
                                        prefs.edit().putFloat("navWidth", latestWidth.value.value).apply()
                                    },
                                    onDragCancel = { resizing = false },
                                ) { change, dragAmount ->
                                    change.consume()
                                    val next = (latestWidth.value + (dragAmount.x / density).dp)
                                        .coerceIn(200.dp, 520.dp)
                                    navWidth = next
                                }
                            }
                            .drawBehind {
                                drawLine(
                                    color = Phi.Border3,
                                    start = Offset(size.width / 2f, 0f),
                                    end = Offset(size.width / 2f, size.height),
                                    strokeWidth = 0.5.dp.toPx(),
                                )
                            },
                    )
                } else {
                    // 内容区左缘 0.5 dp 描边（桌面端 `.phi-center { border-left: 0.5px }`）
                    Box(Modifier.width(0.5.dp).fillMaxHeight().background(Phi.Border3))
                }
                Column(Modifier.weight(1f).fillMaxHeight().background(Phi.BgBase)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { content(compact) }
                    bottomBar?.invoke()
                }
            }
        }
    }
}

/** 标题栏：`DPRecorder v1.4.0` + `[Render | Editor]` 切换器（桌面端 `.phi-titlebar`）。 */
@Composable
fun DprTopBar(
    part: Part,
    onPart: (Part) -> Unit,
    onMenu: (() -> Unit)? = null,
    brand: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(Phi.NavFill)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (brand) {
            AppLogo(18.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "DPRecorder",
                color = Phi.Text,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.26.sp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "v1.4.0",
                color = Phi.TextCaption,
                fontSize = 11.5.sp,
                letterSpacing = 0.23.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        PartSwitcher(part, onPart)
        Spacer(Modifier.weight(1f))
    }
}

/** 兼容旧调用：切到某个部分就是跳到那一部分的首页。 */
@Composable
fun DprTopBarTabs(part: Part, onTab: (String) -> Unit) {
    DprTopBar(part = part, onPart = { target -> onTab(target.home) })
}

/** `<Render | Editor>`：等宽两格、1 px 分隔线、直角（桌面端 `.phi-parts`）。 */
@Composable
private fun PartSwitcher(current: Part, onPart: (Part) -> Unit) {
    Row(Modifier.height(24.dp).background(Phi.Border2, RectangleShape)) {
        Part.entries.forEachIndexed { i, p ->
            if (i > 0) Spacer(Modifier.width(1.dp).height(24.dp).background(Phi.Border2))
            val active = p == current
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            // 桌面端 `.phi-parts__item`：background-color / color 0.2s 过渡，hover 用 nav-item-hover。
            val bg = phiColor(
                when {
                    active -> Phi.NavActive
                    pressed -> Phi.NavHover
                    else -> Phi.BgBase
                },
                label = "partBg",
            )
            val fg = phiColor(
                when {
                    active -> Phi.Accent
                    pressed -> Phi.Text
                    else -> Phi.TextTertiary
                },
                label = "partFg",
            )
            Box(
                Modifier
                    .width(74.dp)
                    .height(24.dp)
                    .background(bg, RectangleShape)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                    ) { onPart(p) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    p.label,
                    color = fg,
                    fontSize = 12.sp,
                    letterSpacing = 0.72.sp,
                )
            }
        }
    }
}

// ───────────────────────── 左侧常驻栏 ─────────────────────────

/** 左侧栏：品牌/折叠按钮 → 一级导航 → 渲染页锚点树 → 设置（对齐桌面端 `.phi-nav`）。 */
@Composable
private fun DprSidebar(
    part: Part,
    activeTab: String,
    onTab: (String) -> Unit,
    hero: DprNavLeaf?,
    groups: List<DprNavGroup>,
    activeAnchor: String?,
    onAnchor: (String) -> Unit,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val openState = remember { mutableStateMapOf<String, Boolean>() }
    Column(
        modifier
            .background(Phi.NavFill)
            .then(if (collapsed) Modifier else Modifier.padding(start = 12.dp, end = 12.dp))
            .padding(top = 8.dp, bottom = 12.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .then(if (collapsed) Modifier else Modifier.padding(start = 4.dp)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.Start,
        ) {
            val collapseInteraction = remember { MutableInteractionSource() }
            val collapsePressed by collapseInteraction.collectIsPressedAsState()
            val collapseBg = phiColor(if (collapsePressed) Phi.Hover else Color.Transparent, label = "collapseBg")
            val collapseTint = phiColor(if (collapsePressed) Phi.Text else Phi.TextSecondary, label = "collapseTint")
            Box(
                Modifier
                    .size(28.dp)
                    .background(collapseBg, RectangleShape)
                    .clickable(
                        interactionSource = collapseInteraction,
                        indication = null,
                        onClick = onToggleCollapsed,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (collapsed) Icons.Outlined.KeyboardArrowRight else Icons.Outlined.KeyboardArrowLeft,
                    contentDescription = if (collapsed) "展开侧栏" else "折叠侧栏",
                    tint = collapseTint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // 一级导航
        Column(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            part.nav.forEach { label ->
                SidebarMainItem(
                    label = label,
                    active = label == activeTab,
                    icon = navIcon(label),
                    collapsed = collapsed,
                    onClick = { onTab(label) },
                )
            }
        }

        // 渲染页的两级锚点树
        if (!collapsed && part == Part.Render && (hero != null || groups.isNotEmpty())) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
            Spacer(Modifier.height(4.dp))
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                hero?.let { h ->
                    SidebarSubItem(
                        label = h.label,
                        icon = h.icon,
                        active = activeAnchor == h.id,
                        onClick = { onAnchor(h.id) },
                    )
                }
                groups.forEach { g ->
                    val open = openState[g.id] != false
                    SidebarSubItem(
                        label = g.title,
                        icon = g.icon,
                        active = activeAnchor == g.id,
                        group = true,
                        caretOpen = open,
                        onClick = {
                            openState[g.id] = !open
                            if (g.id.isNotBlank()) onAnchor(g.id)
                        },
                    )
                    if (open) {
                        g.leaves.forEach { leaf ->
                            SidebarLeafItem(
                                label = leaf.label,
                                icon = leaf.icon,
                                active = activeAnchor == leaf.id,
                                onClick = { onAnchor(leaf.id) },
                            )
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        // 设置沉底
        Box(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .height(0.5.dp)
                .background(Phi.Border3),
        )
        Spacer(Modifier.height(8.dp))
        SidebarMainItem(
            label = "设置",
            active = activeTab == "设置",
            icon = navIcon("设置"),
            collapsed = collapsed,
            onClick = { onTab("设置") },
        )
    }
}

@Composable
private fun SidebarMainItem(
    label: String,
    active: Boolean,
    icon: ImageVector,
    collapsed: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 桌面端 `.phi-nav__item { transition: background-color 0.2s }`，hover → nav-item-hover。
    val bg = phiColor(
        when {
            active -> Phi.NavActive
            pressed -> Phi.NavHover
            else -> Color.Transparent
        },
        label = "navItemBg",
    )
    val tint = phiColor(if (active) Phi.Accent else Phi.TextSecondary, label = "navItemTint")
    if (collapsed) {
        Box(
            Modifier
                .size(36.dp)
                .padding(horizontal = 2.dp)
                .background(bg, RectangleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 2.dp)
                .background(bg, RectangleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                label,
                color = Phi.Text,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 锚点树里的「组标题」/「谱面信息」：32 dp 行高、13 sp。 */
@Composable
private fun SidebarSubItem(
    label: String,
    icon: ImageVector?,
    active: Boolean,
    group: Boolean = false,
    caretOpen: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = phiColor(
        when {
            active -> Phi.NavActive
            pressed -> Phi.NavHover
            else -> Color.Transparent
        },
        label = "subItemBg",
    )
    val tint = phiColor(if (active) Phi.Accent else Phi.TextSecondary, label = "subItemTint")
    Row(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .padding(horizontal = 2.dp)
            .background(bg, RectangleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            label,
            color = Phi.Text,
            fontSize = 13.sp,
            fontWeight = if (group) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (group) {
            Text(if (caretOpen) "▴" else "▾", color = Phi.TextTertiary, fontSize = 11.sp)
        }
    }
}

/** 分组里的叶子条目：缩进 28 dp、30 dp 行高、13 sp。 */
@Composable
private fun SidebarLeafItem(
    label: String,
    icon: ImageVector?,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = phiColor(
        when {
            active -> Phi.NavActive
            pressed -> Phi.NavHover
            else -> Color.Transparent
        },
        label = "leafItemBg",
    )
    val tint = phiColor(if (active) Phi.Accent else Phi.TextTertiary, label = "leafItemTint")
    val fg = phiColor(if (active) Phi.Text else Phi.TextSecondary, label = "leafItemFg")
    Row(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .padding(horizontal = 2.dp)
            .background(bg, RectangleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(start = 28.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            label,
            color = fg,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ───────────────────────── 基础控件（桌面端 CSS 1:1） ─────────────────────────

/**
 * 一级分组 —— 桌面端 `PhiGroup.vue` 复刻：
 * 标题带 46 dp、`--phi-interactive-hover` 填充底、左侧 3 dp 强调色竖条、标题 1.05 rem 700；
 * 组体左外 3 dp、左内 11 dp、左侧 1 dp `--phi-border-l3` 导引线。
 */
@Composable
fun DprGroup(
    title: String,
    defaultOpen: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by remember(title) { mutableStateOf(defaultOpen) }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 16.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(46.dp)
                .background(Phi.Hover)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(Phi.Accent))
            Spacer(Modifier.width(9.dp))
            Text(
                title,
                color = Phi.Text,
                fontSize = 16.8.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.34.sp,
            )
            Spacer(Modifier.weight(1f))
            Text(if (open) "▴" else "▾", color = Phi.TextTertiary, fontSize = 13.sp)
            Spacer(Modifier.width(12.dp))
        }
        // 桌面端 `v-expand-transition`：组体高度展开/收起 0.2s；展开缓出、收起缓入。
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(PhiDurMs, easing = PhiEaseOut)),
            exit = shrinkVertically(tween(PhiDurMs, easing = PhiEaseIn)),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 3.dp)
                    .drawBehind {
                        // 组体左缘导引线：3 dp 外缩进 + 1 px 线 + 11 dp 内缩进 = 内容起点 15 dp。
                        // 用 drawBehind 按实际高度画线，不用 IntrinsicSize（子内容里可能有
                        // BoxWithConstraints 等 SubcomposeLayout，固有测量会直接崩）。
                        val x = 0.5.dp.toPx()
                        drawLine(
                            color = Phi.Border3,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    .padding(start = 12.dp),
                content = content,
            )
        }
    }
}

/**
 * 纯标题分组（设置页用）—— 桌面端 `PhiGroup plain`：
 * 去掉浅底与折叠，只留 24 sp 加粗标题 + 左侧 5 dp 强调色竖条；组内缩进 20 dp。
 */
@Composable
fun DprPlainGroup(
    title: String,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(5.dp).height(30.dp).background(Phi.Accent))
            Spacer(Modifier.width(20.dp))
            Text(
                title,
                color = Phi.Text,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.48.sp,
            )
            Spacer(Modifier.weight(1f))
            action?.invoke()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.fillMaxWidth().padding(start = 25.dp)) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

/** 按钮（桌面端 `v-btn`）：40 dp 高、14 sp、水平 16 dp、直角；`accent` 为实心强调色 tonal。 */
@Composable
fun DprButton(
    label: String,
    onClick: () -> Unit,
    accent: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 桌面端 `.v-btn { transition: background-color 0.2s }`；强调色按钮按下用 hover 档 AccentStrong。
    val bg = phiColor(
        when {
            !enabled -> Color.Transparent
            accent -> if (pressed) Phi.AccentStrong else Phi.Accent
            pressed -> Phi.Hover
            else -> Color.Transparent
        },
        label = "btnBg",
    )
    val fg = phiColor(
        when {
            !enabled -> Phi.TextDimmed
            accent -> Phi.OnPrimary
            else -> Phi.Text
        },
        label = "btnFg",
    )
    Box(
        modifier
            .height(40.dp)
            .background(bg, RectangleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.28.sp,
            maxLines = 1,
        )
    }
}

/** 无底文字按钮（行内操作 / 底部操作条）：40 dp 高、14 sp、白字。 */
@Composable
fun DprTextButton(
    label: String,
    onClick: () -> Unit,
    color: Color = Phi.Text,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = phiColor(if (pressed && enabled) Phi.Hover else Color.Transparent, label = "textBtnBg")
    val fg = phiColor(if (enabled) color else Phi.TextDimmed, label = "textBtnFg")
    Box(
        modifier
            .height(40.dp)
            .background(bg, RectangleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.28.sp,
            maxLines = 1,
        )
    }
}

/**
 * 输入框（桌面端 `.config-root .v-field`）：直角、`--phi-input-major`（`#2c2c2e`）底、
 * 1 dp `--phi-border-l3` 外框（聚焦变强调色）、40 px 内容高 + 外框合计 42 dp、文字 1 rem 纯白。
 */
@Composable
fun DprTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    enabled: Boolean = true,
    fontSize: TextUnit = 16.sp,
    readOnly: Boolean = false,
    placeholder: String = "",
) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        enabled = enabled && !readOnly,
        readOnly = readOnly,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text),
        textStyle = TextStyle(fontSize = fontSize, color = if (enabled) Phi.Text else Phi.TextTertiary),
        cursorBrush = SolidColor(Phi.Accent),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            val borderColor = phiColor(if (focused) Phi.Accent else Phi.Border3, label = "tfBorder")
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .background(if (enabled) Phi.Input else Phi.BgLayer1, RectangleShape)
                    .border(1.dp, borderColor, RectangleShape)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        placeholder,
                        color = Phi.TextCaption,
                        fontSize = fontSize,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            }
        },
    )
}

/** 下拉选择（桌面端 v-select，filled + 外框）：42 dp 高、1 rem 文字、选项面板直角深底。 */
@Composable
fun DprDropdown(
    current: String,
    options: List<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    val borderColor = phiColor(if (expanded) Phi.Accent else Phi.Border3, label = "ddBorder")
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(42.dp)
                .background(if (enabled) Phi.Input else Phi.BgLayer1, RectangleShape)
                .border(1.dp, borderColor, RectangleShape)
                .clickable(
                    enabled = enabled,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                current,
                modifier = Modifier.weight(1f),
                color = if (enabled) Phi.Text else Phi.TextTertiary,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("▾", color = Phi.TextTertiary, fontSize = 12.sp)
        }
        DprPopupMenu(expanded = expanded, onDismiss = { expanded = false }, minWidth = 180.dp) {
            options.forEach { item ->
                DprPopupItem(text = item, onClick = {
                    onPick(item)
                    expanded = false
                })
            }
        }
    }
}

/**
 * 自绘下拉面板 —— 桌面端 Vuetify `v-select` 的菜单（直角、0.5px 描边、深底、无 MD3 涟漪/阴影）。
 * 不用 Material3 `DropdownMenu`：那个自带圆角、elevation 与涟漪，和 DPR 的「直角细线」观感冲突。
 */
@Composable
fun DprPopupMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    minWidth: Dp = 180.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 桌面端 `fade-transition`：淡入淡出 0.2s。用 MutableTransitionState 保留退出动画。
    val state = remember { MutableTransitionState(false) }
    SideEffect { state.targetState = expanded }
    if (!state.currentState && !state.targetState) return
    androidx.compose.ui.window.Popup(
        onDismissRequest = onDismiss,
        alignment = Alignment.TopStart,
    ) {
        AnimatedVisibility(
            visibleState = state,
            enter = fadeIn(tween(PhiDurMs, easing = PhiEaseOut)),
            exit = fadeOut(tween(PhiDurMs, easing = PhiEaseIn)),
        ) {
            Column(
                Modifier
                    .widthIn(min = minWidth)
                    .background(Phi.BgLayer2, RectangleShape)
                    .border(0.5.dp, Phi.Border3, RectangleShape)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                content = content,
            )
        }
    }
}

/** 下拉项：42 dp 行高、直角、按下用 DPR 的交互叠层，无 MD3 涟漪。 */
@Composable
fun DprPopupItem(text: String, onClick: () -> Unit, fontSize: androidx.compose.ui.unit.TextUnit = 14.sp) {
    DprPopupItemCustom(onClick = onClick) {
        Text(text, color = Phi.Text, fontSize = fontSize, maxLines = 2)
    }
}

/** 自定义内容的下拉项（资源包那种两行显示）。 */
@Composable
fun DprPopupItemCustom(onClick: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = phiColor(if (pressed) Phi.Hover else Color.Transparent, label = "popupItemBg")
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .background(bg, RectangleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(content = content)
    }
}

/**
 * 原版方形开关：桌面端 `design/config.css` 的 `.cfg-switch`，DPSSimulator `ui.rs` 同款。
 *
 * 96×42（对齐文本框外高）、直角、透明底 + 1 px 外框、左右各半、中间一条分界线、无滑块；
 * 灰底只给选中那格，被选中那半边保留语义色（✓ 绿 / × 红），另一半是 caption 灰。
 * 记号用直线绘制（原版 mdi-check / mdi-close），不用字体里的弯勾弯叉。
 */
@Composable
fun TogglePair(
    on: Boolean,
    onChange: (Boolean) -> Unit,
    width: Dp = 96.dp,
    height: Dp = 42.dp,
    markSize: Dp = 18.dp,
    enabled: Boolean = true,
) {
    Row(
        Modifier
            .width(width)
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .border(1.dp, Phi.Border3, RectangleShape),
    ) {
        SwitchCell(true, on, Phi.SwitchOn, markSize, Modifier.weight(1f), enabled) { if (enabled) onChange(true) }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
        SwitchCell(false, !on, Phi.SwitchOff, markSize, Modifier.weight(1f), enabled) { if (enabled) onChange(false) }
    }
}

@Composable
private fun SwitchCell(
    check: Boolean,
    selected: Boolean,
    markColor: Color,
    markSize: Dp,
    modifier: Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // `.cfg-switch__opt { transition: background-color 0.2s, color 0.2s }`；
    // hover 时未选中那格有底色反馈，触屏用按下态近似。
    val bg = phiColor(
        when {
            selected -> Phi.Active
            pressed -> Phi.Hover
            else -> Color.Transparent
        },
        label = "switchCellBg",
    )
    val fg = phiColor(if (selected) markColor else Phi.TextCaption, label = "switchCellFg")
    Box(
        modifier
            .fillMaxHeight()
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(markSize)) {
            val w = size.width
            val h = size.height
            val stroke = w * 0.115f
            if (check) {
                // 原版 mdi-check：直线折线
                val path = Path().apply {
                    moveTo(w * 0.18f, h * 0.54f)
                    lineTo(w * 0.40f, h * 0.76f)
                    lineTo(w * 0.83f, h * 0.26f)
                }
                drawPath(
                    path,
                    color = fg,
                    style = Stroke(width = stroke, cap = StrokeCap.Square, join = StrokeJoin.Miter),
                )
            } else {
                // 原版 mdi-close：两条直线交叉
                drawLine(
                    fg,
                    Offset(w * 0.26f, h * 0.26f),
                    Offset(w * 0.74f, h * 0.74f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Square,
                )
                drawLine(
                    fg,
                    Offset(w * 0.74f, h * 0.26f),
                    Offset(w * 0.26f, h * 0.74f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Square,
                )
            }
        }
    }
}

/**
 * 滑条：桌面端 `.cfg-slider` 的方角版 —— 已填充段 `--phi-static-neutral-500`（`#7f8287`）、
 * 滑块 `--phi-static-neutral-600`（`#545557`）方块、未填充段透明。
 */
@Composable
fun PhiSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
) {
    val fraction = ((value - range.start) / ((range.endInclusive - range.start).takeIf { it > 0f } ?: 1f)).coerceIn(0f, 1f)
    val latest by rememberUpdatedState(onValueChange)
    val rangeState = rememberUpdatedState(range)

    Box(
        modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun emit(x: Float) {
                        val f = (x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val r = rangeState.value
                        latest(r.start + f * (r.endInclusive - r.start))
                    }
                    emit(down.position.x)
                    drag(down.id) { change ->
                        emit(change.position.x)
                        change.consume()
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cy = size.height / 2f
            val trackH = 6.dp.toPx()
            val w = size.width
            drawRect(
                color = Phi.TrackFill,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(w * fraction, trackH),
            )
            val thumb = 14.dp.toPx()
            val tx = (w * fraction - thumb / 2f).coerceIn(0f, (w - thumb).coerceAtLeast(0f))
            drawRect(
                color = Phi.TrackThumb,
                topLeft = Offset(tx, cy - thumb / 2f),
                size = Size(thumb, thumb),
            )
        }
    }
}

/** 通用设置行：左标签 + 右控件（DPSSimulator 设置列表行；桌面端配置条目同款）。 */
@Composable
fun DprFieldRow(
    label: String,
    modifier: Modifier = Modifier,
    controlWidth: Dp = 190.dp,
    control: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = Phi.Text,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(controlWidth), contentAlignment = Alignment.CenterEnd) { control() }
    }
}

/** 说明文字：caption 灰、1 rem×0.8、行距 1.7。 */
@Composable
fun DprHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(vertical = 5.dp),
        color = Phi.TextCaption,
        fontSize = 12.sp,
        lineHeight = 19.sp,
    )
}

// ───────────────────────── 配置网格（桌面端 .cfg-grid 复刻） ─────────────────────────

/** 一个配置条目：标签 + 控件；`full` 独占整行，`labelWidth` 定宽（设置页 160 dp）。 */
data class CfgCell(
    val label: String,
    val full: Boolean = false,
    val labelWidth: Dp? = null,
    val control: @Composable () -> Unit,
)

/**
 * 配置网格 —— 桌面端 `.cfg-grid`：
 *  - 普通条目按 3 列排（窄屏自适应降到 2 / 1 列），行距 4 dp，内边距 8 / 4 / 12 dp；
 *  - 每个条目最小高 36 dp、左右内边距 12 dp、标签与控件间距 12 dp；
 *  - 标签沿用桌面端 `.config-root` 的覆盖：纯白 1 rem、单行省略；控件右对齐；
 *  - `full` 条目独占整行：标签按内容宽度，控件吃掉剩余宽度。
 */
@Composable
fun DprConfigGrid(
    cells: List<CfgCell>,
    modifier: Modifier = Modifier,
    preferColumns: Int = 3,
    fillControl: Boolean = false,
    topPadding: Dp = 8.dp,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = when {
            preferColumns <= 1 -> 1
            maxWidth >= 900.dp -> preferColumns
            maxWidth >= 600.dp -> minOf(preferColumns, 2)
            else -> 1
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = topPadding, bottom = 12.dp, start = 4.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            var i = 0
            while (i < cells.size) {
                if (cells[i].full || columns == 1) {
                    CfgItemRow(cells[i], Modifier.fillMaxWidth(), fillControl, full = true)
                    i += 1
                    continue
                }
                val run = ArrayList<CfgCell>()
                while (i < cells.size && !cells[i].full) {
                    run += cells[i]
                    i += 1
                }
                run.chunked(columns).forEach { row ->
                    val n = row.size
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                drawContent()
                                if (n <= 1) return@drawWithContent
                                for (k in 1 until n) {
                                    val x = size.width * k / n
                                    drawLine(Phi.Border2, Offset(x, 0f), Offset(x, size.height), 1f)
                                }
                            },
                    ) {
                        row.forEach { cell ->
                            CfgItemRow(cell, Modifier.weight(1f), fillControl, full = false)
                        }
                        repeat(columns - n) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CfgItemRow(cell: CfgCell, modifier: Modifier, fillControl: Boolean, full: Boolean) {
    if (full) {
        Row(
            modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (cell.label.isNotEmpty()) {
                Text(
                    cell.label,
                    color = Phi.Text,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.45f, fill = false),
                )
                Spacer(Modifier.width(12.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { cell.control() }
        }
    } else {
        Row(
            modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.then(
                    if (cell.labelWidth != null) Modifier.width(cell.labelWidth) else Modifier.weight(1f),
                ),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    cell.label,
                    color = Phi.Text,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier.then(
                    when {
                        cell.labelWidth != null || fillControl -> Modifier.weight(1f)
                        else -> Modifier.weight(0.78f)
                    },
                ),
                contentAlignment = Alignment.CenterEnd,
            ) { cell.control() }
        }
    }
}

/** 难度文本：统一收敛成 `AT Lv.18`，不会拼出 `AT Lv.18 Lv.AT Lv.18`。 */
fun chartLevelText(entry: com.daogemm.dpr.chart.ChartEntry?): String {
    if (entry == null) return "—"
    val d = entry.difficulty.trim().replace(Regex("\\s+"), " ")
    val lv = entry.level.trim().replace(Regex("\\s+"), " ")
    if (d.contains("Lv", ignoreCase = true)) return d
    val label = d.substringBefore(' ').ifBlank { "?" }
    if (lv.contains("Lv", ignoreCase = true)) return lv
    return if (lv.isBlank()) label else "$label Lv.$lv"
}

/**
 * 品牌图标：直接用原始 `assets/icon.png`（桌面端标题栏 `favicon.png` 同款），
 * 不要用矢量重画。加载失败时退回 [PhiMark]。
 */
@Composable
fun AppLogo(size: Dp) {
    val context = LocalContext.current
    val bitmap = remember {
        runCatching {
            context.assets.open("icon.png").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = "DPRecorder",
            modifier = Modifier.size(size),
            contentScale = ContentScale.Fit,
        )
    } else {
        PhiMark(size = size, color = Phi.Text)
    }
}

/** φ 标记：一个圆加一条竖线，和启动图标同一个形状。 */
@Composable
fun PhiMark(size: Dp, color: Color) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = s * 0.235f
        val stroke = s * 0.085f
        drawCircle(color = color, radius = r, center = Offset(cx, cy), style = Stroke(width = stroke))
        drawLine(
            color = color,
            start = Offset(cx, cy - s * 0.44f),
            end = Offset(cx, cy + s * 0.44f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

// ───────────────────────── 曲绘 / 斜切（加载页、结算页、渲染页共用） ─────────────────────────

/**
 * 斜切变换：`x' = x + kx * y`、`y' = y + ky * x`。
 */
fun Modifier.shear(kx: Float, ky: Float = 0f): Modifier = this.drawWithContent {
    val m = Matrix()
    m.values[4] = kx
    m.values[1] = ky
    drawContext.canvas.save()
    drawContext.transform.transform(m)
    drawContent()
    drawContext.canvas.restore()
}

/** 曲绘缩小到 [targetWidth] 宽再做多次盒式模糊。 */
fun decodeBlurred(path: String, targetWidth: Int = 96, radius: Int = 3, passes: Int = 3): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetWidth * 2) sample *= 2
    val raw = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: return null
    val w = targetWidth
    val h = max(1, raw.height * w / raw.width)
    val small = Bitmap.createScaledBitmap(raw, w, h, true)
    if (small !== raw) raw.recycle()
    val blurred = boxBlur(small, radius, passes)
    if (blurred !== small) small.recycle()
    return blurred.asImageBitmap()
}

private fun boxBlur(src: Bitmap, radius: Int, passes: Int): Bitmap {
    val w = src.width
    val h = src.height
    val buf = IntArray(w * h)
    src.getPixels(buf, 0, w, 0, 0, w, h)
    val tmp = IntArray(w * h)
    repeat(passes) {
        blurAxis(buf, tmp, w, h, radius, horizontal = true)
        blurAxis(tmp, buf, w, h, radius, horizontal = false)
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(buf, 0, w, 0, 0, w, h)
    return out
}

private fun blurAxis(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
    val len = if (horizontal) w else h
    val lines = if (horizontal) h else w
    for (line in 0 until lines) {
        for (i in 0 until len) {
            var a = 0
            var rr = 0
            var gg = 0
            var bb = 0
            var n = 0
            for (d in -r..r) {
                val j = (i + d).coerceIn(0, len - 1)
                val p = if (horizontal) src[line * w + j] else src[j * w + line]
                a += (p ushr 24) and 0xFF
                rr += (p ushr 16) and 0xFF
                gg += (p ushr 8) and 0xFF
                bb += p and 0xFF
                n++
            }
            val o = if (horizontal) line * w + i else i * w + line
            dst[o] = ((a / n) shl 24) or ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
        }
    }
}

/** 清晰曲绘（不模糊），加载页 / 结算页的大图用。 */
@Composable
fun CoverImage(
    path: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    if (path == null) return
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }
    }
    bitmap?.let {
        Image(bitmap = it, contentDescription = null, modifier = modifier, contentScale = contentScale)
    }
}

/** 全屏曲绘模糊背景（加载页 / 结算页的底）。[alpha] 控制强度，[tint] 叠一层色偏。 */
@Composable
fun BlurredCoverBackground(
    path: String?,
    modifier: Modifier = Modifier,
    alpha: Float = 0.7f,
    targetWidth: Int = 64,
    tint: Color = Color(0x66091018),
) {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching { decodeBlurred(path, targetWidth, 4, 3) }.getOrNull()
        }
    }
    Box(modifier.fillMaxSize()) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alpha = alpha,
            )
        }
        Box(Modifier.fillMaxSize().background(tint))
    }
}
