package com.daogemm.dpr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportSpec
import com.daogemm.dpr.engine.ExportStatus

/**
 * 单曲导出参数对话框：定位为纯 1080P60 自动渲染，分辨率 / 帧率不给选项。
 *
 * 与桌面端一致：点「开始导出」后立即关掉弹窗，渲染转入右下角的浮动任务条
 * ([RenderTaskStrip])，不阻塞界面；进度 / 结果都在任务条和「任务」页里看。
 */
@Composable
fun ExportDialog(
    entry: ChartEntry,
    queue: ExportQueue,
    onStart: (ExportSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    val exportWidth = 1920
    val exportHeight = 1080
    val exportFps = 60

    fun spec(): ExportSpec = RenderConfigData.exportSpec(exportWidth, exportHeight, exportFps)

    PhiDialog(
        title = "导出视频",
        onDismissRequest = onDismiss,
        actions = {
            PhiDialogButton("取消", onDismiss)
            PhiDialogButton("开始导出", { onStart(spec()) }, primary = true)
        },
    ) {
        Text(
            entry.name,
            color = Phi.Text,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        PhiDialogLine("${chartLevelText(entry)} · 1080P · 60fps")
        Spacer(Modifier.height(16.dp))
        PhiDialogLine("固定输出：1920 × 1080 · 60 fps")
        Spacer(Modifier.height(4.dp))
        if (queue.running) {
            Spacer(Modifier.height(8.dp))
            PhiDialogLine("已有导出任务在进行，本次会排在后面执行。")
        }
    }
}

/**
 * 浮动渲染任务条 —— 桌面端 `TaskStrip.vue` 的复刻。
 *
 * 挂在 App 根层，右下角；只要有活跃任务（装载 / 导出 / 排队 / 合并音轨）就显示：
 * 左侧曲绘，右侧第一行曲名 + 难度徽章、第二行细进度条。整条可点，跳到「任务」页；
 * 右端一个取消按钮，停掉当前任务。任务结束后自动消失，结果在任务页 / 通知栏看。
 * 宽度按设置里的「任务条宽度」百分比。
 */
@Composable
fun RenderTaskStrip(
    queue: ExportQueue,
    widthFraction: Float,
    onOpenTasks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // 位置（相对右下角的 dp 偏移）持久化，仿桌面端 floatingStrip.ts。
    // 默认 bottom=72dp：渲染页底部有一排「游玩 / 预览 / 渲染」按钮（约 56dp 高），
    // 贴着 0dp 会正好压住它们 —— 用户报告「渲染时点不到按钮」就是这个原因。
    val prefs = remember {
        context.getSharedPreferences("dpr_floating_strip", android.content.Context.MODE_PRIVATE)
    }
    var bottomOffset by remember { mutableStateOf(prefs.getFloat("bottom", 72f)) }
    var rightOffset by remember { mutableStateOf(prefs.getFloat("right", 16f)) }
    var lastDragEnd by remember { mutableStateOf(0L) }

    val task = queue.dialogTask ?: return
    if (task.status in setOf(ExportStatus.DONE, ExportStatus.FAILED, ExportStatus.CANCELED)) return

    val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
    val indeterminate = task.status == ExportStatus.LOADING || task.muxing || task.total <= 0

    Box(
        modifier
            .fillMaxWidth(widthFraction.coerceIn(0.2f, 1f))
            .offset {
                IntOffset(
                    -rightOffset.dp.roundToPx(),
                    -bottomOffset.dp.roundToPx(),
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        lastDragEnd = System.currentTimeMillis()
                        prefs.edit()
                            .putFloat("bottom", bottomOffset)
                            .putFloat("right", rightOffset)
                            .apply()
                    },
                ) { change, amount ->
                    change.consume()
                    val dx = with(density) { amount.x.toDp().value }
                    val dy = with(density) { amount.y.toDp().value }
                    // 往上拖是负 dy ⇒ bottom 增大；往左拖是负 dx ⇒ right 增大。
                    bottomOffset = (bottomOffset - dy).coerceIn(8f, 600f)
                    rightOffset = (rightOffset - dx).coerceIn(8f, 600f)
                }
            }
            .background(Phi.BgSurface.copy(alpha = 0.88f), RectangleShape)
            .border(0.5.dp, Phi.Border3, RectangleShape)
            .clickable {
                // 拖动结束时 Compose 仍可能补发一次 click；300ms 内的都当成拖动的尾巴吞掉。
                if (System.currentTimeMillis() - lastDragEnd > 300L) onOpenTasks()
            },
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(width = 56.dp, height = 32.dp)
                    .background(Phi.BgPage, RectangleShape)
                    .border(0.5.dp, Phi.Border3, RectangleShape),
            ) {
                CoverImage(task.chart.illustrationPath, Modifier.fillMaxWidth())
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    task.chart.name,
                    color = Phi.Text,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                PhiProgressBar(
                    if (indeterminate) 0.35f else pct,
                    Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    task.muxing -> "合并音频"
                    task.status == ExportStatus.LOADING -> "装载中"
                    task.status == ExportStatus.QUEUED -> "排队中"
                    else -> "${(pct * 100).toInt()}%"
                },
                color = Phi.Accent,
                fontSize = 11.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "取消",
                color = Phi.Error,
                fontSize = 11.sp,
                modifier = Modifier.clickable { queue.cancel(task.id) },
            )
        }
    }
}
