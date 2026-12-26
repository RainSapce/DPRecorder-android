package com.daogemm.dpr.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.ExportSpec

/**
 * 批量渲染页（桌面端 `BatchView.vue` 的安卓版）。
 *
 * 谱面多选 → 共用「渲染」页那套参数 → 逐张入队；真正的串行调度在
 * [com.daogemm.dpr.engine.ExportQueue] 里，进度去「任务」页看。
 */
@Composable
fun BatchScreen(
    selected: List<ChartEntry>,
    onPick: () -> Unit,
    onRemove: (ChartEntry) -> Unit,
    onClear: () -> Unit,
    onStart: (ExportSpec) -> Unit,
    onConfig: () -> Unit,
    onTab: (String) -> Unit,
) {
    // 输出规格（分辨率 / 帧率）由「导出参数」弹窗选择，留空默认 1080P60；
    // 编码器、质量参数、文件名格式仍取自渲染页。
    val context = LocalContext.current
    var showSpecDialog by remember { mutableStateOf(false) }
    var formatRevision by remember { mutableStateOf(0) }
    val spec = remember(formatRevision) { RenderConfigData.exportFormat() }
    val encoder = RenderConfigData.get("encoder").toString()
    val quality = RenderConfigData.get("quality").toString()
    val fileNameFormat = RenderConfigData.get("fileNameFormat").toString()

    if (showSpecDialog) {
        ExportSpecDialog(
            onDismiss = { showSpecDialog = false },
            onConfirm = { fmt ->
                RenderConfigData.setExportFormat(context, fmt)
                formatRevision++
                showSpecDialog = false
                onStart(RenderConfigData.exportSpec(fmt.width, fmt.height, fmt.fps))
            },
        )
    }

    DprScaffold(
        part = Part.Render,
        activeTab = "批量",
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgPage)) {
                DprHairline(Modifier.background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "共 ${selected.size} 张 · 串行导出",
                        color = Phi.TextCaption,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    DprButton(
                        "开始批量渲染",
                        { showSpecDialog = true },
                        accent = true,
                        enabled = selected.isNotEmpty(),
                    )
                }
            }
        },
    ) { compact ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = 12.dp),
        ) {
            Text("批量渲染", color = Phi.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(3.dp))
            Text("多张谱面共用渲染页参数，按顺序逐张导出", color = Phi.TextCaption, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            DprGroup("输出参数") {
                SummaryRow("分辨率", spec.resolution)
                SummaryRow("帧率", "${spec.fps} FPS")
                SummaryRow("编码器", encoder)
                SummaryRow("质量参数", quality)
                SummaryRow("文件名格式", fileNameFormat)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DprButton("修改输出参数", { showSpecDialog = true })
                    Spacer(Modifier.width(8.dp))
                    DprButton("打开渲染页", onConfig)
                }
            }

            DprGroup("谱面列表（${selected.size}）") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp)) {
                    DprButton("添加谱面", onPick, accent = selected.isEmpty())
                    Spacer(Modifier.width(8.dp))
                    DprButton("清空", onClear, enabled = selected.isNotEmpty())
                }
                if (selected.isEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(96.dp)
                            .background(Phi.BgSurface, RectangleShape)
                            .border(1.dp, Phi.Border2, RectangleShape)
                            .clickable(onClick = onPick),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("点击添加要批量渲染的谱面", color = Phi.TextTertiary, fontSize = 13.sp)
                    }
                } else {
                    selected.forEach { entry ->
                        DprHairline(Modifier.background(Phi.Border1))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 58.dp)
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.name,
                                    color = Phi.Text,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "${chartLevelText(entry)} · ${entry.path.substringAfterLast('/')}",
                                    color = Phi.TextCaption,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            DprTextButton("移除", { onRemove(entry) }, color = Phi.Error)
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Phi.TextTertiary, fontSize = 12.sp, modifier = Modifier.width(90.dp))
        Text(
            value,
            color = Phi.Text,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
