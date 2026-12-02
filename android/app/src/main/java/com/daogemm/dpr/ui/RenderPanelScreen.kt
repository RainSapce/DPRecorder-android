package com.daogemm.dpr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.launch

/**
 * DPR 桌面版「渲染」页的 Android 复刻。
 *
 * 布局顺序、分组名、字段全集都和上游 `ConfigView.vue` / `App.vue` 对齐：
 * 标题栏 → 左侧两级导航 → 谱面信息 → 渲染组 → 谱面组 → 贴底操作条。
 * 全局直角、1px 描边、平色填充，取自 `design/tokens.css`。
 */
@Composable
fun RenderPanelScreen(
    chartName: String?,
    activeTab: String,
    onTab: (String) -> Unit,
    onPickChart: () -> Unit,
    onPlay: () -> Unit,
    onPreview: () -> Unit,
    onRender: () -> Unit,
    onTweakOffset: () -> Unit,
    showPlayButton: Boolean = true,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val offsets = remember { mutableStateMapOf<String, Int>() }
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }

    fun jump(id: String) {
        val y = offsets[id] ?: 0
        scope.launch { scroll.animateScrollTo(y) }
    }

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        // ── 标题栏 ──
        Row(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(Phi.NavFill)
                .border(0.dp, androidx.compose.ui.graphics.Color.Transparent),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(12.dp))
            Text("DPRecorder", color = Phi.Text, fontSize = 13.sp)
            Text("  v1.2.8", color = Phi.TextCaption, fontSize = 10.sp)
            Spacer(Modifier.width(18.dp))
            listOf("渲染", "批量", "任务", "设置").forEach { tab ->
                val active = tab == activeTab
                Box(
                    Modifier
                        .height(26.dp)
                        .background(if (active) Phi.NavActive else Phi.BgBase)
                        .border(1.dp, Phi.Border1, RectangleShape)
                        .clickable { onTab(tab) }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(tab, color = if (active) Phi.Accent else Phi.TextTertiary, fontSize = 11.sp)
                }
                Spacer(Modifier.width(4.dp))
            }
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // ── 左侧两级导航 ──
            Column(
                Modifier
                    .width(172.dp)
                    .fillMaxHeight()
                    .background(Phi.NavFill)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                NavItem("‹", "谱面信息", false) { jump("sec-chart-info") }
                NavGroup("渲染", listOf("预设配置", "资源包", "参数", "音频", "玩家", "更多"),
                    collapsed, mapOf(
                        "预设配置" to "sec-preset", "资源包" to "sec-respack", "参数" to "sec-params",
                        "音频" to "sec-audio", "玩家" to "sec-player", "更多" to "sec-more-render",
                    ), scope, scroll, offsets)
                NavGroup("谱面", listOf("元素", "界面", "按键", "判定线", "噪域", "谱面修改", "更多"),
                    collapsed, mapOf(
                        "元素" to "sec-render-item", "界面" to "sec-chart-bg", "按键" to "sec-chart-key",
                        "判定线" to "sec-chart-line", "噪域" to "sec-block-area", "谱面修改" to "sec-chart-mod",
                        "更多" to "sec-more-chart",
                    ), scope, scroll, offsets)
                Spacer(Modifier.weight(1f).height(16.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Phi.Border3),
                )
                NavItem("⚙", "设置", false) { onTab("设置") }
            }

            // ── 内容区 ──
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(Phi.BgBase)
                    .verticalScroll(scroll)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 谱面信息：顶部横幅（点击选谱）
                SectionHeader(
                    id = "sec-chart-info", title = "谱面信息", expanded = collapsed["sec-chart-info"] != true,
                    offsets = offsets,
                ) { collapsed["sec-chart-info"] = it }
                if (collapsed["sec-chart-info"] != true) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(84.dp)
                            .background(Phi.BgLayer2)
                            .border(1.dp, Phi.Border3, RectangleShape)
                            .clickable { onPickChart() }
                            .padding(14.dp),
                    ) {
                        Column(Modifier.align(Alignment.CenterStart)) {
                            Text(chartName ?: "（拖拽谱面至此处 / 点击选择）", color = Phi.Text, fontSize = 13.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("点击选择谱面 · 解析后显示曲绘与难度", color = Phi.TextCaption, fontSize = 11.sp)
                        }
                    }
                    FieldGrid(RenderConfigData.chartInfoFields)
                }

                // 渲染组
                RenderConfigData.renderSections.forEach { section ->
                    RenderSection(section, collapsed, offsets)
                }
                // 谱面组
                RenderConfigData.chartSections.forEach { section ->
                    RenderSection(section, collapsed, offsets)
                }
                Spacer(Modifier.height(18.dp))
            }
        }

        // ── 贴底操作条 ──
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(Phi.NavFill),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(10.dp))
            BottomButton("调整偏移", onTweakOffset)
            BottomButton("调试", onPreview, accent = false)
            Spacer(Modifier.weight(1f))
            if (showPlayButton) BottomButton("游玩", onPlay)
            BottomButton("预览", onPreview)
            BottomButton("渲染", onRender, accent = true)
            Spacer(Modifier.width(10.dp))
        }
    }
}

@Composable
private fun RenderSection(
    section: SectionDef,
    collapsed: MutableMap<String, Boolean>,
    offsets: MutableMap<String, Int>,
) {
    val expanded = collapsed[section.id] != true
    SectionHeader(section.id, section.title, expanded, offsets) { collapsed[section.id] = it }
    if (expanded) FieldGrid(section.fields)
}

@Composable
private fun SectionHeader(
    id: String,
    title: String,
    expanded: Boolean,
    offsets: MutableMap<String, Int>,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(Phi.BgLayer2)
            .border(1.dp, Phi.Border3, RectangleShape)
            .onGloballyPositioned { offsets[id] = it.boundsInParent().top.toInt() }
            .clickable { onToggle(!expanded) }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = Phi.Text, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Text(if (expanded) "▴" else "▾", color = Phi.TextTertiary, fontSize = 11.sp)
    }
}

@Composable
private fun FieldGrid(fields: List<FieldDef>) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Phi.BgLayer1)
            .border(1.dp, Phi.Border3, RectangleShape),
    ) {
        fields.forEachIndexed { index, field ->
            FieldRow(field)
            if (index != fields.lastIndex) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border1))
            }
        }
    }
}

@Composable
private fun FieldRow(field: FieldDef) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            field.label,
            modifier = Modifier.width(142.dp),
            color = Phi.TextSecondary,
            fontSize = 11.sp,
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
    when (val type = field.type) {
        FieldType.Switch -> {
            val on = value == "true"
            Box(
                Modifier
                    .size(26.dp, 22.dp)
                    .background(if (on) Phi.BgLayer3 else Phi.Input)
                    .border(1.dp, Phi.Border3, RectangleShape)
                    .clickable { commit(!on) },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (on) "✓" else "✗", color = if (on) Phi.Success else Phi.Error, fontSize = 12.sp)
            }
        }
        is FieldType.Options -> {
            var expanded by remember { mutableStateOf(false) }
            Box {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .background(Phi.Input)
                        .border(1.dp, Phi.Border3, RectangleShape)
                        .clickable { expanded = true }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(value, modifier = Modifier.weight(1f), color = Phi.Text, fontSize = 11.sp, maxLines = 1)
                    Text("▾", color = Phi.TextCaption, fontSize = 10.sp)
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier.background(Phi.BgLayer2).border(1.dp, Phi.Border3, RectangleShape),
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
            // 不用 OutlinedTextField：Material3 它有 56dp 的最小高度，压到 30dp 后
            // 基线文字会被裁掉（UI 树里有值但屏幕上看不见）。这里自绘同样式输入框。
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
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = Phi.Text),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Phi.Accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .background(Phi.Input)
                            .border(1.dp, Phi.Border3, RectangleShape)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { inner() }
                },
            )
        }
    }
}

@Composable
private fun NavItem(icon: String, label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .background(if (active) Phi.NavActive else androidx.compose.ui.graphics.Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(icon, color = Phi.TextTertiary, fontSize = 12.sp)
        Spacer(Modifier.width(10.dp))
        Text(label, color = Phi.TextSecondary, fontSize = 11.sp)
    }
}

@Composable
private fun NavGroup(
    title: String,
    children: List<String>,
    collapsed: MutableMap<String, Boolean>,
    ids: Map<String, String>,
    scope: kotlinx.coroutines.CoroutineScope,
    scroll: androidx.compose.foundation.ScrollState,
    offsets: MutableMap<String, Int>,
) {
    var open by remember(title) { mutableStateOf(true) }
    NavItem(if (open) "▾" else "▸", title, false) { open = !open }
    if (open) {
        children.forEach { child ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .clickable {
                        scope.launch { scroll.animateScrollTo(offsets[ids[child]] ?: 0) }
                    }
                    .padding(start = 34.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(child, color = Phi.TextTertiary, fontSize = 11.sp)
            }
        }
    }
}

/** 「批量 / 任务」页外壳：标题栏与渲染页一致，内容区留 DPR 风格的空状态。 */
@Composable
fun PlaceholderScreen(title: String, activeTab: String, message: String, onTab: (String) -> Unit) {
    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        Row(
            Modifier.fillMaxWidth().height(40.dp).background(Phi.NavFill),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(12.dp))
            Text("DPRecorder  v1.2.8", color = Phi.Text, fontSize = 13.sp)
            Spacer(Modifier.width(18.dp))
            listOf("渲染", "批量", "任务", "设置").forEach { tab ->
                Box(
                    Modifier
                        .height(26.dp)
                        .background(if (tab == activeTab) Phi.NavActive else Phi.BgBase)
                        .border(1.dp, Phi.Border1, RectangleShape)
                        .clickable { onTab(tab) }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(tab, color = if (tab == activeTab) Phi.Accent else Phi.TextTertiary, fontSize = 11.sp)
                }
                Spacer(Modifier.width(4.dp))
            }
        }
        Box(Modifier.fillMaxSize().padding(24.dp)) {
            Text(title, color = Phi.Text, fontSize = 19.sp)
            Text(
                message,
                modifier = Modifier.align(Alignment.Center),
                color = Phi.TextTertiary,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun BottomButton(label: String, onClick: () -> Unit, accent: Boolean = false) {
    Box(
        Modifier
            .height(30.dp)
            .background(if (accent) Phi.Accent else Phi.BgLayer2)
            .border(1.dp, if (accent) Phi.Accent else Phi.Border3, RectangleShape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (accent) Phi.OnPrimary else Phi.Text, fontSize = 11.sp)
    }
    Spacer(Modifier.width(6.dp))
}
