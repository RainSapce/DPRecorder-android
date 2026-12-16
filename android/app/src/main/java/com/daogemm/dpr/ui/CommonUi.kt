package com.daogemm.dpr.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * 窗口的两个部分，对应桌面端 `DPR/src/parts.ts` 里的 `PARTS`。
 *
 * 桌面端是一个窗口里换「换哪条线」：`Render`（录制/渲染）与 `Editor`（谱面编辑与工具）。
 * DPSSimulator（`DPS/dps-ui`）把同一套导航做成左侧常驻栏 + 右侧面板；
 * 安卓上窄屏把它收成「顶栏 + 底部导航 + 抽屉」，宽屏（≥ 720dp）保留左侧常驻栏。
 */
enum class Part(val label: String, val nav: List<String>, val home: String) {
    /** 录制与渲染：渲染 / 批量 / 任务。 */
    Render("Render", listOf("渲染", "批量", "任务"), "渲染"),

    /** 谱面编辑与工具：编辑窗口 / 谱面修改 / 噪域播放器 / Malody 导入。 */
    Editor("Editor", listOf("编辑窗口", "谱面修改", "噪域播放器", "Malody 导入"), "编辑窗口");

    companion object {
        /** 由当前页面的标签反查它属于哪一部分（设置页两边共用，归 Render）。 */
        fun of(tab: String): Part = entries.firstOrNull { tab in it.nav } ?: Render
    }
}

/** 正与编辑器并排（只占 1/4 屏）时为 true：脚手架此时不画顶栏 / 导航，整块让给内容。 */
val LocalDprEmbedded = compositionLocalOf { false }

/** 当前是否窄屏版式（由 [DprScaffold] 在根上算一次，底部条 / 子组件用）。 */
val LocalDprCompact = compositionLocalOf { true }

/** 侧栏 / 抽屉里的一个锚点。`id` 为空表示分组标题（不可点）。 */
data class DprAnchor(val label: String, val id: String = "")

/** 一级导航项（DPRecorder 的 Render / Editor 两个部分）。 */
private fun navIcon(label: String): ImageVector = when (label) {
    "渲染" -> Icons.Outlined.PlayArrow
    "批量" -> Icons.Outlined.List
    "任务" -> Icons.Outlined.CheckCircle
    "编辑窗口" -> Icons.Outlined.Edit
    "谱面修改" -> Icons.Outlined.Build
    "噪域播放器" -> Icons.Outlined.PlayArrow
    "Malody 导入" -> Icons.Outlined.Add
    "设置" -> Icons.Outlined.Settings
    "主页" -> Icons.Outlined.Home
    else -> Icons.Outlined.Info
}

/** 极细的分隔线（0.5 dp，桌面端 0.5 px 的同款）。 */
@Composable
fun DprHairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border2))
}

// ───────────────────────── 自适应脚手架 ─────────────────────────

/**
 * 页面骨架：顶栏 + 导航（窄屏底部导航 + 抽屉；宽屏左侧常驻栏）+ 内容 + 贴底操作条。
 *
 * 结构参照桌面端 `App.vue` 与 DPSSimulator `HomePage`：
 *  - 顶栏：`DPRecorder v1.4.0` + `[Render | Editor]` 切换器（桌面端 `.phi-titlebar`）；
 *  - 导航：一级路由（渲染 / 批量 / 任务 / … / 设置），宽屏是左侧栏（DPSSimulator 的 rail），
 *    窄屏是底部导航；抽屉里另外列出 `DPSimulator` 设置页那样的左栏锚点；
 *  - 底部操作条由各页自己传（渲染页的「调整延时 / 预览 / 渲染」）。
 *
 * 全局直角、`#151517` 底、0.5 dp 描边，配色继续吃 [Phi]（与引擎 `ui/theme.rs` 同源）。
 */
@Composable
fun DprScaffold(
    part: Part,
    activeTab: String,
    onTab: (String) -> Unit,
    onPart: (Part) -> Unit = {},
    anchors: List<DprAnchor> = emptyList(),
    onAnchor: ((String) -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable (compact: Boolean) -> Unit,
) {
    val embedded = LocalDprEmbedded.current
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Phi.BgPage)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val compact = embedded || maxWidth < 720.dp
        if (embedded) {
            // 并排时只剩 1/4 宽，导航全让给内容
            Box(Modifier.fillMaxSize()) { content(true) }
            return@BoxWithConstraints
        }
        androidx.compose.runtime.CompositionLocalProvider(LocalDprCompact provides compact) {
            if (!compact) {
                Row(Modifier.fillMaxSize()) {
                    DprSideRail(
                        part = part,
                        activeTab = activeTab,
                        onTab = onTab,
                        anchors = anchors,
                        onAnchor = onAnchor,
                        modifier = Modifier.width(228.dp).fillMaxHeight(),
                    )
                    Column(Modifier.weight(1f).fillMaxHeight().background(Phi.BgPage)) {
                        DprTopBar(part = part, onPart = onPart, brand = false)
                        Box(Modifier.weight(1f).fillMaxWidth()) { content(false) }
                        bottomBar?.invoke()
                    }
                }
            } else {
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val scope = rememberCoroutineScope()
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerShape = RectangleShape,
                            drawerContainerColor = Phi.NavFill,
                            drawerContentColor = Phi.Text,
                            modifier = Modifier.width(290.dp),
                        ) {
                            DprDrawerContent(
                                part = part,
                                activeTab = activeTab,
                                anchors = anchors,
                                onTab = { tab ->
                                    scope.launch { drawerState.close() }
                                    onTab(tab)
                                },
                                onAnchor = { id ->
                                    scope.launch { drawerState.close() }
                                    onAnchor?.invoke(id)
                                },
                            )
                        }
                    },
                ) {
                    Column(Modifier.fillMaxSize().background(Phi.BgPage)) {
                        DprTopBar(
                            part = part,
                            onPart = onPart,
                            onMenu = { scope.launch { drawerState.open() } },
                        )
                        Box(Modifier.weight(1f).fillMaxWidth()) { content(true) }
                        bottomBar?.invoke()
                        DprBottomNav(part = part, activeTab = activeTab, onTab = onTab)
                    }
                }
            }
        }
    }
}

/** 顶栏：`DPRecorder v1.4.0` + `[Render | Editor]` 切换器（桌面端 `.phi-titlebar`）。 */
@Composable
fun DprTopBar(
    part: Part,
    onPart: (Part) -> Unit,
    onMenu: (() -> Unit)? = null,
    brand: Boolean = true,
) {
    Column(Modifier.fillMaxWidth().background(Phi.NavFill)) {
        Row(
            Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onMenu != null) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onMenu,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Menu,
                        contentDescription = "打开导航",
                        tint = Phi.Text,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(2.dp))
            } else {
                Spacer(Modifier.width(14.dp))
            }
            if (brand) {
                PhiMark(size = 16.dp, color = Phi.Accent)
                Spacer(Modifier.width(8.dp))
                Text("DPRecorder", color = Phi.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(5.dp))
                Text("v1.4.0", color = Phi.TextCaption, fontSize = 10.sp)
            }
            Spacer(Modifier.weight(1f))
            PartSwitcher(part, onPart)
            Spacer(Modifier.width(10.dp))
        }
        DprHairline(Modifier.background(Phi.Border1))
    }
}

/** 兼容旧调用：切到某个部分就是跳到那一部分的首页。 */
@Composable
fun DprTopBarTabs(part: Part, onTab: (String) -> Unit) {
    DprTopBar(part = part, onPart = { target -> onTab(target.home) })
}

/** `<Render | Editor>`：等宽两格、1px 分隔线、直角（桌面端 `.phi-parts`）。 */
@Composable
private fun PartSwitcher(current: Part, onPart: (Part) -> Unit) {
    Row(
        Modifier
            .height(30.dp)
            .background(Phi.Border2, RectangleShape),
    ) {
        Part.entries.forEachIndexed { i, p ->
            if (i > 0) Spacer(Modifier.width(1.dp).height(30.dp).background(Phi.Border2))
            val active = p == current
            Box(
                Modifier
                    .width(62.dp)
                    .height(30.dp)
                    .background(if (active) Phi.NavActive else Phi.BgBase, RectangleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onPart(p) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    p.label,
                    color = if (active) Phi.Accent else Phi.TextTertiary,
                    fontSize = 11.sp,
                    letterSpacing = 0.4.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
    }
}

// ───────────────────────── 导航：侧栏 / 抽屉 / 底部导航 ─────────────────────────

/** 宽屏左侧常驻栏：品牌 → 一级路由 → 本页锚点 → 设置 → 底部品牌块（DPSSimulator `HomePage::render_rail`）。 */
@Composable
private fun DprSideRail(
    part: Part,
    activeTab: String,
    onTab: (String) -> Unit,
    anchors: List<DprAnchor>,
    onAnchor: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.background(Phi.NavFill)) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PhiMark(size = 16.dp, color = Phi.Accent)
            Spacer(Modifier.width(8.dp))
            Text("DPRecorder", color = Phi.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(5.dp))
            Text("v1.4.0", color = Phi.TextCaption, fontSize = 10.sp)
        }
        DprHairline(Modifier.background(Phi.Border1))
        Spacer(Modifier.height(6.dp))

        part.nav.forEach { label ->
            DprRailItem(label = label, active = label == activeTab, icon = navIcon(label)) { onTab(label) }
        }

        if (anchors.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            DprHairline(Modifier.background(Phi.Border1))
            Text(
                "本页导航",
                color = Phi.TextCaption,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp),
            )
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                anchors.forEach { anchor ->
                    if (anchor.id.isBlank()) {
                        Text(
                            anchor.label,
                            color = Phi.TextTertiary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp),
                        )
                    } else {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(36.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onAnchor?.invoke(anchor.id) }
                                .padding(start = 28.dp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                anchor.label,
                                color = Phi.TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        DprHairline(Modifier.background(Phi.Border1))
        DprRailItem(label = "设置", active = activeTab == "设置", icon = navIcon("设置")) { onTab("设置") }
        Spacer(Modifier.height(2.dp))
        // 底部品牌块：DPSSimulator 导航栏底部那块「图标 + 名字 + 版本」
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PhiMark(size = 24.dp, color = Phi.TextSecondary)
            Spacer(Modifier.width(9.dp))
            Column {
                Text("DPRecorder", color = Phi.TextSecondary, fontSize = 12.sp)
                Text("v1.4.0", color = Phi.TextTertiary, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun DprRailItem(label: String, active: Boolean, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(42.dp)
            .background(if (active) Phi.NavActive else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(16.dp)
                .background(if (active) Phi.Accent else Color.Transparent),
        )
        Spacer(Modifier.width(9.dp))
        Icon(
            icon,
            contentDescription = null,
            tint = if (active) Phi.Accent else Phi.TextTertiary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = if (active) Phi.Text else Phi.TextTertiary,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

/** 窄屏抽屉内容：一级路由 + 本页锚点 + 设置 + 版本号。 */
@Composable
private fun DprDrawerContent(
    part: Part,
    activeTab: String,
    anchors: List<DprAnchor>,
    onTab: (String) -> Unit,
    onAnchor: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, top = 18.dp, bottom = 12.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PhiMark(size = 22.dp, color = Phi.Accent)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("DPRecorder", color = Phi.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("v1.4.0 · ${part.label}", color = Phi.TextCaption, fontSize = 11.sp)
            }
        }
        DprHairline(Modifier.background(Phi.Border1))
        Spacer(Modifier.height(6.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            part.nav.forEach { label ->
                DprRailItem(label = label, active = label == activeTab, icon = navIcon(label)) { onTab(label) }
            }
            if (anchors.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                DprHairline(Modifier.background(Phi.Border1))
                Text(
                    "本页导航",
                    color = Phi.TextCaption,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 4.dp),
                )
                anchors.forEach { anchor ->
                    if (anchor.id.isBlank()) {
                        Text(
                            anchor.label,
                            color = Phi.TextTertiary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 4.dp),
                        )
                    } else {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onAnchor(anchor.id) }
                                .padding(start = 32.dp, end = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(anchor.label, color = Phi.TextSecondary, fontSize = 13.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        DprHairline(Modifier.background(Phi.Border1))
        DprRailItem(label = "设置", active = activeTab == "设置", icon = navIcon("设置")) { onTab("设置") }
        Text(
            "DPRecorder Android · GPL-3.0",
            color = Phi.TextCaption,
            fontSize = 10.sp,
            modifier = Modifier.padding(start = 18.dp, top = 8.dp, bottom = 14.dp),
        )
    }
}

/** 窄屏底部导航：一级路由 + 设置（图标 + 文字，选中项顶部 2 dp 强调条）。 */
@Composable
private fun DprBottomNav(part: Part, activeTab: String, onTab: (String) -> Unit) {
    val items = part.nav + "设置"
    Column(Modifier.fillMaxWidth().background(Phi.NavFill)) {
        DprHairline(Modifier.background(Phi.Border1))
        Row(Modifier.fillMaxWidth().height(58.dp)) {
            items.forEach { label ->
                val active = label == activeTab
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onTab(label) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(if (active) Phi.Accent else Color.Transparent),
                    )
                    Spacer(Modifier.height(6.dp))
                    Icon(
                        navIcon(label),
                        contentDescription = null,
                        tint = if (active) Phi.Accent else Phi.TextTertiary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        label,
                        color = if (active) Phi.Text else Phi.TextTertiary,
                        fontSize = if (label.length > 3) 9.5.sp else 11.sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}

// ───────────────────────── 基础控件 ─────────────────────────

/** 分组卡片：桌面端 `PhiGroup` 的标题带（左 3 dp 强调条）+ DPSSimulator 的 `SURFACE_1` 面板。 */
@Composable
fun DprGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(42.dp)
                .background(Phi.BgRaised)
                .border(1.dp, Phi.Border2, RectangleShape),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(Phi.Accent))
            Spacer(Modifier.width(10.dp))
            Text(title, color = Phi.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(Phi.BgSurface)
                .border(1.dp, Phi.Border2, RectangleShape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            content = content,
        )
    }
}

/** 按钮：实心强调（`accent`）/ 抬一层的次级按钮；直角、无涟漪。 */
@Composable
fun DprButton(
    label: String,
    onClick: () -> Unit,
    accent: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val bg = when {
        !enabled -> Phi.BgLayer2
        accent -> Phi.Accent
        else -> Phi.BgRaised
    }
    val fg = when {
        !enabled -> Phi.TextDimmed
        accent -> Phi.OnPrimary
        else -> Phi.Text
    }
    Box(
        modifier
            .height(38.dp)
            .background(bg, RectangleShape)
            .border(1.dp, if (accent) Phi.Accent else Phi.Border3, RectangleShape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 无底文字按钮（底部操作条 / 行内操作）。 */
@Composable
fun DprTextButton(
    label: String,
    onClick: () -> Unit,
    color: Color = Phi.TextSecondary,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .heightIn(min = 36.dp)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) color else Phi.TextDimmed,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 自绘输入框：直角、`SURFACE_1` 底、1 dp 描边，高度 36 dp（Material 默认 56 dp 太高）。 */
@Composable
fun DprTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    enabled: Boolean = true,
    fontSize: TextUnit = 13.sp,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text),
        textStyle = TextStyle(fontSize = fontSize, color = if (enabled) Phi.Text else Phi.TextDimmed),
        cursorBrush = SolidColor(Phi.Accent),
        modifier = modifier,
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .background(if (enabled) Phi.BgSurface else Phi.BgLayer1)
                    .border(1.dp, Phi.Border3, RectangleShape)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) { inner() }
        },
    )
}

/** 下拉选择：桌面端配置项下拉的方角版，选项高 44 dp 保证手指点得中。 */
@Composable
fun DprDropdown(
    current: String,
    options: List<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(if (enabled) Phi.BgSurface else Phi.BgLayer1)
                .border(1.dp, Phi.Border3, RectangleShape)
                .clickable(
                    enabled = enabled,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                current,
                modifier = Modifier.weight(1f),
                color = if (enabled) Phi.Text else Phi.TextDimmed,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
            Text("▾", color = Phi.TextDimmed, fontSize = 10.sp)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .background(Phi.BgRaised)
                .border(1.dp, Phi.Border2, RectangleShape),
        ) {
            options.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item, color = Phi.Text, fontSize = 13.sp) },
                    modifier = Modifier.heightIn(min = 42.dp),
                    onClick = {
                        onPick(item)
                        expanded = false
                    },
                )
            }
        }
    }
}

/**
 * 原版开关：桌面端 `design/config.css` 的 `.cfg-switch`，DPSSimulator `ui.rs` 同款。
 *
 * 一个整体外框、左右各半、中间一条分界线、无滑块；灰底只给选中那格，
 * 被选中那半边保留语义色（✓ 绿 / × 红）。手机触控默认取 64×32。
 */
@Composable
fun TogglePair(
    on: Boolean,
    onChange: (Boolean) -> Unit,
    width: Dp = 64.dp,
    height: Dp = 32.dp,
) {
    Row(
        Modifier
            .width(width)
            .height(height)
            .border(1.dp, Phi.Border3, RectangleShape),
    ) {
        SwitchCell("✓", on, Phi.SwitchOn, Modifier.weight(1f)) { onChange(true) }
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
        Text(
            mark,
            color = if (selected) markColor else Phi.TextCaption,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 滑条：直角细轨（4 dp）+ 方形滑块，配色照桌面端 `--phi-track-*`。
 * 不用 Material3 的圆角滑块，避免和整套直角界面打架。
 */
@Composable
fun PhiSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
) {
    val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
    val latest by rememberUpdatedState(onValueChange)
    val rangeState = rememberUpdatedState(range)

    Box(
        modifier
            .fillMaxWidth()
            .height(36.dp)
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
            val trackH = 4.dp.toPx()
            val w = size.width
            // 轨道
            drawRect(
                color = Phi.Border3,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(w, trackH),
            )
            // 已填充段
            drawRect(
                color = Phi.Accent,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(w * fraction, trackH),
            )
            // 方形滑块
            val thumbW = 10.dp.toPx()
            val thumbH = 22.dp.toPx()
            val tx = (w * fraction - thumbW / 2f).coerceIn(0f, (w - thumbW).coerceAtLeast(0f))
            drawRect(
                color = Phi.Text,
                topLeft = Offset(tx, cy - thumbH / 2f),
                size = Size(thumbW, thumbH),
            )
        }
    }
}

/** 通用设置行：左标签 + 右控件（DPSSimulator 设置列表的 58 行高版，手机触控 48 dp 起）。 */
@Composable
fun DprFieldRow(
    label: String,
    modifier: Modifier = Modifier,
    controlWidth: Dp = 170.dp,
    control: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = Phi.TextSecondary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(controlWidth), contentAlignment = Alignment.CenterEnd) { control() }
    }
}

/** 说明文字：caption 灰、12 sp、行距 17 sp。 */
@Composable
fun DprHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(vertical = 5.dp),
        color = Phi.TextCaption,
        fontSize = 11.sp,
        lineHeight = 16.sp,
    )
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

// ───────────────────────── 曲绘 / 斜切（加载页、结算页、渲染页共用）─────────────────────────

/**
 * 斜切变换：`x' = x + kx * y`、`y' = y + ky * x`。
 *
 * Phigros 那套加载页/结算页的卡片、曲绘都是平行四边形，Compose 没有现成的 shear，
 * 用 DrawTransform 拼一个 4×4 矩阵（列主序）套在内容外面。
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

/**
 * 曲绘缩小到 [targetWidth] 宽再做多次盒式模糊。
 *
 * minSdk 26，Compose 的 `Modifier.blur` 只在 Android 12+ 生效，所以在 CPU 上把图糊好。
 * 96px 的小图放大回全屏后就是柔和的色块，代价可以忽略。
 */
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
