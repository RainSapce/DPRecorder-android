package com.daogemm.dpr.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportStatus
import com.daogemm.dpr.engine.ExportTask

/** 任务页（桌面端 `TasksView.vue`）：队列、进度、历史、重试 / 取消 / 打开成品。 */
@Composable
fun TasksScreen(queue: ExportQueue, onTab: (String) -> Unit, onBatch: () -> Unit) {
    val context = LocalContext.current
    val tasks = queue.tasks.reversed()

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

    DprScaffold(
        part = Part.Render,
        activeTab = "任务",
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgPage)) {
                DprHairline(Modifier.background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DprButton("清空已完成", { queue.clearFinished() })
                    Spacer(Modifier.width(8.dp))
                    DprButton("取消全部", { queue.cancelAll() }, enabled = queue.running)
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
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("任务", color = Phi.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text("导出队列与历史", color = Phi.TextCaption, fontSize = 12.sp)
                }
                DprButton("批量渲染", onBatch)
            }
            Spacer(Modifier.height(10.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Phi.BgSurface, RectangleShape)
                    .border(1.dp, Phi.Border2, RectangleShape)
                    .padding(horizontal = 8.dp, vertical = 14.dp),
            ) {
                Stat("总数", queue.tasks.size)
                Stat("排队", queue.pendingCount)
                Stat("成功", queue.tasks.count { it.status == ExportStatus.DONE })
                Stat("失败", queue.tasks.count { it.status == ExportStatus.FAILED })
            }
            Spacer(Modifier.height(10.dp))

            if (tasks.isEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .background(Phi.BgSurface, RectangleShape)
                        .border(1.dp, Phi.Border2, RectangleShape),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("暂无任务", color = Phi.TextSecondary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    Text("在「渲染」页导单张，或在「批量」页排队", color = Phi.TextCaption, fontSize = 12.sp)
                }
            } else {
                tasks.forEach { task ->
                    TaskCard(task, queue, ::open)
                    Spacer(Modifier.height(8.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun RowScope.Stat(label: String, value: Int) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value.toString(), color = Phi.Accent, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text(label, color = Phi.TextCaption, fontSize = 11.sp)
    }
}

@Composable
private fun TaskCard(
    task: ExportTask,
    queue: ExportQueue,
    onOpen: (ExportTask) -> Unit,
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
            .background(Phi.BgSurface, RectangleShape)
            .border(1.dp, Phi.Border2, RectangleShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                task.chart.name,
                color = Phi.Text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(3.dp))
        Text(
            "${task.spec.width}x${task.spec.height} · ${task.spec.fps}fps · ${chartLevelText(task.chart)}",
            color = Phi.TextCaption,
            fontSize = 11.sp,
        )
        if (task.status == ExportStatus.RUNNING || task.status == ExportStatus.LOADING) {
            Spacer(Modifier.height(8.dp))
            PhiProgressBar(if (task.muxing) 1f else pct, indeterminate = task.total <= 0 || task.muxing)
            Spacer(Modifier.height(5.dp))
            Text(
                when {
                    task.muxing -> "${task.total} 帧已完成，正在写入音轨"
                    task.total > 0 -> "${task.frame}/${task.total} 帧 · ${(pct * 100).toInt()}%"
                    else -> "准备中…"
                },
                color = Phi.TextTertiary,
                fontSize = 11.sp,
            )
        }
        if (task.error.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(task.error, color = Phi.Error, fontSize = 11.sp)
        }
        if (task.outputUri.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                task.outputUri.substringAfterLast('/'),
                color = Phi.TextCaption,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (task.status == ExportStatus.RUNNING || task.status == ExportStatus.QUEUED || task.status == ExportStatus.LOADING) {
                DprButton("取消", { queue.cancel(task.id) })
            }
            if (task.status == ExportStatus.DONE) {
                DprButton("打开", { onOpen(task) }, accent = true)
            }
            if (task.status == ExportStatus.FAILED || task.status == ExportStatus.CANCELED) {
                DprButton("重试", { queue.retry(task.id) }, accent = true)
            }
            Spacer(Modifier.width(8.dp))
            DprButton("删除", { queue.remove(task.id) })
        }
    }
}
