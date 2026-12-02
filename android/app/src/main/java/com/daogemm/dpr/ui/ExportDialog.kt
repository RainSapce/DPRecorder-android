package com.daogemm.dpr.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportSpec
import com.daogemm.dpr.engine.ExportStatus

/** 单曲导出对话框：参数 → 进度 → 结果。状态由 [ExportQueue] 统一提供。 */
@Composable
fun ExportDialog(
    entry: ChartEntry,
    queue: ExportQueue,
    onStart: (ExportSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    val task = queue.dialogTask
    val relevant = task?.chart?.path == entry.path

    if (relevant && task!!.status in setOf(ExportStatus.DONE, ExportStatus.FAILED, ExportStatus.CANCELED)) {
        val success = task.status == ExportStatus.DONE
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = onDismiss,
            title = { Text(if (success) "导出完成" else if (task.status == ExportStatus.CANCELED) "导出已取消" else "导出失败") },
            text = {
                Text(
                    if (success) "已保存到\n${task.outputUri.replace("content://media/external/video/media/", "")}" else task.error,
                    color = Phi.TextSecondary,
                )
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("好") } },
        )
        return
    }

    if (relevant && task!!.status in setOf(ExportStatus.LOADING, ExportStatus.RUNNING)) {
        val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = { /* 导出中不允许关闭 */ },
            title = { Text(if (task.status == ExportStatus.LOADING) "正在装载…" else "正在导出…") },
            text = {
                Column {
                    Text(entry.name, color = Phi.TextSecondary)
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (task.total > 0) "${task.frame} / ${task.total} 帧" else "准备中…",
                            color = Phi.TextSecondary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { queue.cancelActive() }) { Text("取消") } },
        )
        return
    }

    // 参数阶段：默认值取自渲染面板，和上游「渲染」页共用一个配置源。
    val resRaw = remember { mutableStateOf(RenderConfigData.get("resolution").toString()) }
    val fps = remember { mutableIntStateOf(RenderConfigData.get("fps").toString().toIntOrNull() ?: 60) }
    val resolutions = remember {
        listOf(
            "360P" to "640x360", "480P" to "854x480", "720P" to "1280x720",
            "1080P" to "1920x1080", "1440P" to "2560x1440", "4K" to "3840x2160",
        )
    }
    val fpsOptions = listOf(24, 30, 60, 120, 144)

    fun spec(): ExportSpec {
        val parts = resRaw.value.split("x", "X", "×")
        val w = parts.getOrNull(0)?.toIntOrNull() ?: 1920
        val h = parts.getOrNull(1)?.toIntOrNull() ?: 1080
        return RenderConfigData.exportSpec(w, h, fps.intValue)
    }

    AlertDialog(
        shape = RectangleShape,
        onDismissRequest = onDismiss,
        title = { Text("导出视频") },
        text = {
            Column {
                Text(entry.name, color = Phi.TextCaption)
                Spacer(Modifier.height(12.dp))
                Text("分辨率", color = Phi.TextSecondary)
                Spacer(Modifier.height(6.dp))
                resolutions.chunked(3).forEach { row ->
                    Row(modifier = Modifier.padding(bottom = 4.dp)) {
                        row.forEach { (label, value) ->
                            FilterChip(
                                selected = resRaw.value == value,
                                onClick = { resRaw.value = value },
                                label = { Text(label) },
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("帧率", color = Phi.TextSecondary)
                Spacer(Modifier.height(6.dp))
                Row {
                    fpsOptions.forEach { f ->
                        FilterChip(
                            selected = fps.intValue == f,
                            onClick = { fps.intValue = f },
                            label = { Text("${f}fps") },
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                }
                if (queue.running) {
                    Spacer(Modifier.height(8.dp))
                    Text("已有导出任务在进行，将排在后面执行。", color = Phi.Warning)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onStart(spec()) }) { Text("开始导出") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
