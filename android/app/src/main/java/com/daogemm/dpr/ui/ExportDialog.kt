package com.daogemm.dpr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportStatus
import com.daogemm.dpr.engine.ExportTask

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

    val rawTask = queue.dialogTask
    val active = rawTask != null && rawTask.status !in setOf(
        ExportStatus.DONE, ExportStatus.FAILED, ExportStatus.CANCELED,
    )
    // 桌面端 TaskStrip 用 `<transition name="fade-transition">`：出现/消失 0.2s 淡入淡出。
    // 退出动画期间还要拿最后一条任务的数据把长条画完，所以缓存一份。
    var lastTask by remember { mutableStateOf<ExportTask?>(null) }
    LaunchedEffect(rawTask?.id, active) {
        if (active && rawTask != null) lastTask = rawTask
    }

    AnimatedVisibility(
        visible = active,
        modifier = modifier,
        enter = fadeIn(tween(PhiDurMs, easing = PhiEaseOut)),
        exit = fadeOut(tween(PhiDurMs, easing = PhiEaseIn)),
    ) {
        val task = rawTask ?: lastTask ?: return@AnimatedVisibility
        val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
        val indeterminate = task.status == ExportStatus.LOADING || task.muxing || task.total <= 0

        Box(
            Modifier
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
                        pct,
                        Modifier.fillMaxWidth(),
                        indeterminate = indeterminate,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 排队中与任务页同一套图标：对齐桌面端 TasksView 的 `statusIcon`
                // （pending → mdi-timer-sand），这里画沙漏再配文字，一眼能认出是排队而不是渲染中。
                if (task.status == ExportStatus.QUEUED) {
                    Icon(
                        Icons.Outlined.HourglassEmpty,
                        contentDescription = "排队中",
                        tint = Phi.Accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                }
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
}
