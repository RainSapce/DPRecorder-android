package com.daogemm.dpr.ui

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.ExportSpec

/**
 * 批量渲染页。谱面多选 → 共用「渲染」页那套参数 → 逐张入队。
 * 真正的串行调度在 [com.daogemm.dpr.engine.ExportQueue] 里，进度去「任务」页看。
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
    val res = RenderConfigData.get("resolution").toString()
    val fps = RenderConfigData.get("fps").toString()
    val encoder = RenderConfigData.get("encoder").toString()
    val quality = RenderConfigData.get("quality").toString()
    val format = RenderConfigData.get("fileNameFormat").toString()
    val parts = res.split("x", "X", "×")
    val w = parts.getOrNull(0)?.toIntOrNull() ?: 1920
    val h = parts.getOrNull(1)?.toIntOrNull() ?: 1080
    val f = fps.toIntOrNull() ?: 60

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        DprTopBarTabs(Part.of("批量"), onTab)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("批量渲染", color = Phi.Text, fontSize = 19.sp)

            DprGroup("输出参数（取自「渲染」页）") {
                SummaryRow("分辨率", res)
                SummaryRow("帧率", "$fps FPS")
                SummaryRow("编码器", encoder)
                SummaryRow("质量参数", quality)
                SummaryRow("文件名格式", format)
                Spacer(Modifier.height(8.dp))
                DprButton("修改参数", onConfig)
            }

            DprGroup("谱面列表（${selected.size}）") {
                Row {
                    DprButton("添加谱面", onPick, accent = true)
                    Spacer(Modifier.width(8.dp))
                    DprButton("清空", onClear, enabled = selected.isNotEmpty())
                }
                Spacer(Modifier.height(10.dp))
                if (selected.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .background(Phi.Input)
                            .border(1.dp, Phi.Border3, RectangleShape)
                            .clickable { onPick() },
                        contentAlignment = Alignment.Center,
                    ) { Text("点击添加要批量渲染的谱面", color = Phi.TextCaption, fontSize = 12.sp) }
                } else {
                    selected.forEach { entry ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .padding(bottom = 4.dp)
                                .background(Phi.Input)
                                .border(1.dp, Phi.Border3, RectangleShape)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, color = Phi.Text, fontSize = 12.sp, maxLines = 1)
                                Text(
                                    "${entry.difficulty}  Lv.${entry.level}",
                                    color = Phi.TextCaption,
                                    fontSize = 10.sp,
                                )
                            }
                            Text("移除", color = Phi.Error, fontSize = 11.sp, modifier = Modifier.clickable { onRemove(entry) })
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(Phi.NavFill)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("共 ${selected.size} 张 · 串行导出", color = Phi.TextCaption, fontSize = 11.sp, modifier = Modifier.weight(1f))
            DprButton("开始批量渲染", { onStart(RenderConfigData.exportSpec(w, h, f)) }, accent = true, enabled = selected.isNotEmpty())
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = Phi.TextTertiary, fontSize = 11.sp, modifier = Modifier.width(86.dp))
        Text(value, color = Phi.Text, fontSize = 11.sp, modifier = Modifier.weight(1f))
    }
}
