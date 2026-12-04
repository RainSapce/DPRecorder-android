package com.daogemm.dpr.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportStatus
import com.daogemm.dpr.engine.ExportTask
import com.daogemm.dpr.settings.GameSettings

/** 任务页：队列、进度、历史、重试 / 取消 / 打开成品。 */
@Composable
fun TasksScreen(queue: ExportQueue, onTab: (String) -> Unit, onBatch: () -> Unit) {
    val context = LocalContext.current
    val tasks = queue.tasks.reversed()
    val stripWidth = GameSettings.load(context).stripWidth.coerceIn(15, 100)

    fun open(task: ExportTask) {
        if (task.outputUri.isBlank()) return
        runCatching {
            val uri = android.net.Uri.parse(task.outputUri)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        DprTopBarTabs(Part.of("任务"), onTab)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("任务", color = Phi.Text, fontSize = 19.sp, modifier = Modifier.weight(1f))
                DprButton("批量渲染", onBatch)
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Phi.BgLayer2)
                    .border(1.dp, Phi.Border3, RectangleShape)
                    .padding(10.dp),
            ) {
                Stat("总数", queue.tasks.size)
                Stat("排队", queue.pendingCount)
                Stat("成功", queue.tasks.count { it.status == ExportStatus.DONE })
                Stat("失败", queue.tasks.count { it.status == ExportStatus.FAILED })
            }

            if (tasks.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .background(Phi.Input)
                        .border(1.dp, Phi.Border3, RectangleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("暂无任务", color = Phi.TextSecondary, fontSize = 13.sp)
                        Spacer(Modifier.height(6.dp))
                        Text("在「渲染」页导单张，或在「批量」页排队", color = Phi.TextCaption, fontSize = 11.sp)
                    }
                }
            } else {
                tasks.forEach { task -> TaskCard(task, queue, ::open, stripWidth) }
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
            DprButton("清空已完成", { queue.clearFinished() })
            Spacer(Modifier.width(8.dp))
            DprButton("取消全部", { queue.cancelAll() }, enabled = queue.running)
        }
    }
}

@Composable
private fun RowScope.Stat(label: String, value: Int) {
    Column(Modifier.weight(1f)) {
        Text(value.toString(), color = Phi.Accent, fontSize = 16.sp)
        Text(label, color = Phi.TextCaption, fontSize = 10.sp)
    }
}

@Composable
private fun TaskCard(
    task: ExportTask,
    queue: ExportQueue,
    onOpen: (ExportTask) -> Unit,
    stripWidth: Int,
) {
    val (label, color) = when {
        task.status == ExportStatus.RUNNING && task.muxing -> "合并音频" to Phi.Accent
        task.status == ExportStatus.QUEUED -> "排队中" to Phi.TextCaption
        task.status == ExportStatus.LOADING -> "装载中" to Phi.Accent
        task.status == ExportStatus.RUNNING -> "导出中" to Phi.Accent
        task.status == ExportStatus.DONE -> "完成" to Phi.Success
        task.status == ExportStatus.FAILED -> "失败" to Phi.Error
        else -> "已取消" to Phi.TextCaption
    }
    val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
    Column(
        Modifier
            .fillMaxWidth()
            .background(Phi.BgLayer1)
            .border(1.dp, Phi.Border3, RectangleShape)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(task.chart.name, color = Phi.Text, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
            Spacer(Modifier.width(8.dp))
            Text(label, color = color, fontSize = 11.sp)
        }
        Spacer(Modifier.height(3.dp))
        Text(
            "${task.spec.width}x${task.spec.height} · ${task.spec.fps}fps · ${task.chart.difficulty} Lv.${task.chart.level}",
            color = Phi.TextCaption,
            fontSize = 10.sp,
        )
        if (task.status == ExportStatus.RUNNING || task.status == ExportStatus.LOADING) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { if (task.muxing) 1f else pct },
                modifier = Modifier.width(stripWidth.dp),
            )
            Text(
                when {
                    task.muxing -> "${task.total} 帧已完成，正在写入音轨"
                    task.total > 0 -> "${task.frame}/${task.total} 帧"
                    else -> "准备中…"
                },
                color = Phi.TextCaption,
                fontSize = 10.sp,
            )
        }
        if (task.error.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(task.error, color = Phi.Error, fontSize = 10.sp)
        }
        if (task.outputUri.isNotBlank()) {
            Text(task.outputUri, color = Phi.TextCaption, fontSize = 9.sp, maxLines = 1)
        }
        Spacer(Modifier.height(6.dp))
        Row {
            if (task.status == ExportStatus.RUNNING || task.status == ExportStatus.QUEUED || task.status == ExportStatus.LOADING) {
                DprButton("取消", { queue.cancel(task.id) })
            }
            if (task.status == ExportStatus.DONE) {
                DprButton("打开", { onOpen(task) })
            }
            if (task.status == ExportStatus.FAILED || task.status == ExportStatus.CANCELED) {
                DprButton("重试", { queue.retry(task.id) })
            }
            Spacer(Modifier.width(6.dp))
            DprButton("删除", { queue.remove(task.id) })
        }
    }
}
