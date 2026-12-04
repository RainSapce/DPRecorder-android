package com.daogemm.dpr.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportSpec
import com.daogemm.dpr.engine.ExportStatus

/**
 * 单曲导出对话框：参数 → 进度 → 结果。
 *
 * 三个页面共用 [PhiDialog] 那层皮（直角、88% 深底、居中标题、右对齐文字按钮），
 * 和桌面端所有弹窗一致；控件也换成桌面端那套分段选择（[PhiSegmented]）与细进度条
 * （[PhiProgressBar]），不再用 Material 的 `AlertDialog` / `FilterChip`
 * —— 后者的圆角胶囊和浅色描边跟这套深色直角界面完全不搭。
 */
@Composable
fun ExportDialog(
    entry: ChartEntry,
    queue: ExportQueue,
    onStart: (ExportSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    // 只认「本次对话框打开之后」入队的任务。否则同一个谱面第二次点渲染时，
    // dialogTask 会命中上一次的 DONE 任务，对话框直接跳到「导出完成」，
    // 参数页再也不出现（= 渲染一次之后无法再渲染）。
    val openedEpoch = remember { queue.epoch }
    val task = if (queue.epoch > openedEpoch) queue.dialogTask else null
    val relevant = task?.chart?.path == entry.path

    // ── 结果页 ──
    if (relevant && task!!.status in setOf(ExportStatus.DONE, ExportStatus.FAILED, ExportStatus.CANCELED)) {
        val success = task.status == ExportStatus.DONE
        val canceled = task.status == ExportStatus.CANCELED
        PhiDialog(
            title = if (success) "导出完成" else if (canceled) "导出已取消" else "导出失败",
            onDismissRequest = onDismiss,
            actions = { PhiDialogButton("好", onDismiss, primary = true) },
        ) {
            PhiDialogLine(entry.name)
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    success -> "已保存到相册 · ${task.outputUri.substringAfterLast('/')}"
                    canceled -> "已停止本次导出，临时文件已清理。"
                    else -> task.error.ifBlank { "未知错误" }
                },
                color = if (success || canceled) Phi.TextSecondary else Phi.Error,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
        return
    }

    // ── 进度页（导出中不允许关闭）──
    if (relevant && task!!.status in setOf(ExportStatus.LOADING, ExportStatus.RUNNING)) {
        val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
        PhiDialog(
            title = when {
                task.status == ExportStatus.LOADING -> "正在装载"
                // 画面早编完了，这时候在跑 ffmpeg 混音轨
                task.muxing -> "正在合并音频"
                else -> "正在导出"
            },
            onDismissRequest = null,
            actions = { PhiDialogButton("取消", { queue.cancelActive() }) },
        ) {
            PhiDialogLine(entry.name)
            Spacer(Modifier.height(4.dp))
            PhiDialogLine("${task.spec.width} × ${task.spec.height} · ${task.spec.fps} fps")
            Spacer(Modifier.height(14.dp))
            PhiProgressBar(if (task.muxing) 1f else pct)
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    task.muxing -> "${task.total} 帧已完成，正在写入音轨"
                    task.total > 0 -> "${task.frame} / ${task.total} 帧  ·  ${(pct * 100).toInt()}%"
                    else -> "准备中…"
                },
                color = Phi.TextTertiary,
                fontSize = 11.sp,
            )
        }
        return
    }

    // ── 参数页：默认值取自渲染面板，和上游「渲染」页共用一个配置源 ──
    val resRaw = remember { mutableStateOf(RenderConfigData.get("resolution").toString()) }
    val fps = remember { mutableIntStateOf(RenderConfigData.get("fps").toString().toIntOrNull() ?: 60) }
    val resolutions = remember {
        listOf(
            "640x360" to "360P", "854x480" to "480P", "1280x720" to "720P",
            "1920x1080" to "1080P", "2560x1440" to "2K", "3840x2160" to "4K",
        )
    }
    val fpsOptions = listOf(24, 30, 60, 120, 144)
    val currentLabel = resolutions.firstOrNull { it.first == resRaw.value }?.second
        ?: resRaw.value

    fun spec(): ExportSpec {
        val parts = resRaw.value.split("x", "X", "×")
        val w = parts.getOrNull(0)?.toIntOrNull() ?: 1920
        val h = parts.getOrNull(1)?.toIntOrNull() ?: 1080
        return RenderConfigData.exportSpec(w, h, fps.intValue)
    }

    PhiDialog(
        title = "导出视频",
        onDismissRequest = onDismiss,
        actions = {
            PhiDialogButton("取消", onDismiss)
            PhiDialogButton("开始导出", { onStart(spec()) }, primary = true)
        },
    ) {
        // 谱名 + 难度那一行：桌面端弹窗正文是纯白标题色的下一档，这里用次级色。
        Text(
            entry.name,
            color = Phi.Text,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        PhiDialogLine("${chartLevelText(entry)} · ${currentLabel} · ${fps.intValue}fps")
        Spacer(Modifier.height(16.dp))

        PhiDialogLabel("分辨率")
        Spacer(Modifier.height(6.dp))
        // 六档排两行，每行三格：一行六格在手机宽度下每格不足 50dp，字会挤掉。
        PhiSegmented(
            options = resolutions.take(3).map { it.second },
            selected = currentLabel,
            onSelect = { label -> resolutions.firstOrNull { it.second == label }?.let { resRaw.value = it.first } },
        )
        Spacer(Modifier.height(4.dp))
        PhiSegmented(
            options = resolutions.drop(3).map { it.second },
            selected = currentLabel,
            onSelect = { label -> resolutions.firstOrNull { it.second == label }?.let { resRaw.value = it.first } },
        )

        Spacer(Modifier.height(14.dp))
        PhiDialogLabel("帧率")
        Spacer(Modifier.height(6.dp))
        PhiSegmented(
            options = fpsOptions.map { "$it" },
            selected = fps.intValue.toString(),
            onSelect = { fps.intValue = it.toIntOrNull() ?: 60 },
        )

        if (queue.running) {
            Spacer(Modifier.height(12.dp))
            Text(
                "已有导出任务在进行，本次会排在后面执行。",
                color = Phi.Warning,
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}
