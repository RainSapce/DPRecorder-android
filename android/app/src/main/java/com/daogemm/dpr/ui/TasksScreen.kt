package com.daogemm.dpr.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportStatus
import com.daogemm.dpr.engine.ExportTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 任务页 —— 桌面端 `TasksView.vue` 的 1:1 复刻：
 *  - 折叠行：小曲绘 + 曲名 + 难度徽章 + 状态图标 + 折叠箭头，整行可点；
 *  - 展开：200 dp 高的谱面横幅（ChartHero，中间按钮载入渲染页）+ 底部状态 / 谱面路径 /
 *    按状态给出的操作按钮（取消 / 重试 / 移除 / 查看输出 / 打开成品）；
 *  - 底部批量操作栏：已选 N 项 · 全选 / 反选 / 取消 / 移除 / 取消选择；
 *  - 移除 / 取消前的询问弹窗、输出弹窗。
 */
@Composable
fun TasksScreen(
    queue: ExportQueue,
    onTab: (String) -> Unit,
    onBatch: () -> Unit,
    onOpenInRender: (ExportTask) -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val toast: (String) -> Unit = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }

    // 显示顺序与桌面端一致：最旧在上、最新在下（`queue.tasks` 本身就是入队顺序）。
    val tasks = queue.tasks

    var expandedIds by remember { mutableStateOf(setOf<String>()) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    // 弹窗状态
    var removeIds by remember { mutableStateOf<List<String>?>(null) }
    var cancelIds by remember { mutableStateOf<List<String>?>(null) }
    var outputTask by remember { mutableStateOf<ExportTask?>(null) }

    fun toggleExpanded(id: String) {
        expandedIds = if (id in expandedIds) expandedIds - id else expandedIds + id
    }

    fun toggleSelected(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun openOutput(task: ExportTask) {
        if (task.outputUri.isBlank()) return
        runCatching {
            val uri = android.net.Uri.parse(task.outputUri)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { toast("打不开成品文件") }
    }

    fun isRunningTask(task: ExportTask): Boolean =
        task.status == ExportStatus.RUNNING || task.status == ExportStatus.LOADING || task.status == ExportStatus.QUEUED

    fun removeTasks(ids: List<String>, deleteFile: Boolean) {
        removeIds = null
        ids.forEach { id ->
            val task = tasks.firstOrNull { it.id == id } ?: return@forEach
            if (isRunningTask(task)) queue.cancel(id)
            queue.remove(id, deleteOutput = deleteFile)
        }
        selectedIds = selectedIds - ids.toSet()
    }

    fun cancelTasks(ids: List<String>, deleteFile: Boolean) {
        cancelIds = null
        ids.forEach { id ->
            val task = tasks.firstOrNull { it.id == id } ?: return@forEach
            queue.cancel(id)
            if (deleteFile && task.outputUri.isNotBlank()) queue.deleteOutput(id)
        }
    }

    /** 点「取消」：选中的里面有正在渲染的就先弹询问（桌面端同款），否则直接取消。 */
    fun requestCancel(ids: List<String>) {
        if (ids.isEmpty()) return
        val running = ids.any { id ->
            val t = tasks.firstOrNull { it.id == id }
            t != null && (t.status == ExportStatus.RUNNING || t.status == ExportStatus.LOADING)
        }
        if (running) cancelIds = ids else cancelTasks(ids, false)
    }

    DprScaffold(
        part = Part.Render,
        activeTab = "任务",
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgBase)) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Phi.Border3))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("已选 ${selectedIds.size} 项", color = Phi.TextSecondary, fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    DprTextButton("全选", {
                        selectedIds = tasks.map { it.id }.toSet()
                    }, color = Phi.TextSecondary, enabled = tasks.isNotEmpty())
                    DprTextButton("反选", {
                        selectedIds = tasks.map { it.id }.toSet() - selectedIds
                    }, color = Phi.TextSecondary, enabled = tasks.isNotEmpty())
                    DprTextButton("取消", {
                        requestCancel(selectedIds.toList())
                    }, color = Phi.TextSecondary, enabled = selectedIds.isNotEmpty())
                    DprTextButton("移除", {
                        if (selectedIds.isNotEmpty()) removeIds = selectedIds.toList()
                    }, color = Phi.TextSecondary, enabled = selectedIds.isNotEmpty())
                    DprTextButton("取消选择", {
                        selectedIds = emptySet()
                    }, color = Phi.TextSecondary, enabled = selectedIds.isNotEmpty())
                }
            }
        },
    ) { _ ->
        Column(Modifier.fillMaxSize()) {
            if (tasks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("（暂无任务）", color = Phi.TextSecondary, fontSize = 17.sp)
                }
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                ) {
                    tasks.forEach { task ->
                        TaskItem(
                            task = task,
                            expanded = task.id in expandedIds,
                            selected = task.id in selectedIds,
                            onToggleExpand = { toggleExpanded(task.id) },
                            onToggleSelect = { toggleSelected(task.id) },
                            onOpenInRender = { onOpenInRender(task) },
                            onCancel = { requestCancel(listOf(task.id)) },
                            onRetry = {
                                queue.retry(task.id)
                                toast("已重新排进渲染队列")
                            },
                            onRemove = { removeIds = listOf(task.id) },
                            onShowOutput = { outputTask = task },
                            onOpenOutput = { openOutput(task) },
                            onCopyPath = {
                                clipboard?.setPrimaryClip(ClipData.newPlainText("chart", task.chart.path))
                                toast("已复制谱面路径")
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    // ── 移除前的询问 ──
    removeIds?.let { ids ->
        val list = ids.mapNotNull { id -> tasks.firstOrNull { it.id == id } }
        val running = list.any { isRunningTask(it) }
        PhiDialog(
            title = "移除任务",
            onDismissRequest = { removeIds = null },
            actions = {
                PhiDialogButton("取消", { removeIds = null })
                PhiDialogButton("仅移除任务", { removeTasks(ids, false) })
                PhiDialogButton("任务和文件都移除", { removeTasks(ids, true) }, primary = true)
            },
        ) {
            PhiDialogLine("确认移除任务？", dim = false)
            if (running) PhiDialogLine("正在渲染的任务会先被取消")
            PhiDialogLine("输出文件也一并移除吗？")
        }
    }

    // ── 取消前的询问（有正在渲染的任务时） ──
    cancelIds?.let { ids ->
        PhiDialog(
            title = "取消",
            onDismissRequest = { cancelIds = null },
            actions = {
                PhiDialogButton("关闭", { cancelIds = null })
                PhiDialogButton("仅取消", { cancelTasks(ids, false) })
                PhiDialogButton("取消并移除文件", { cancelTasks(ids, true) }, primary = true)
            },
        ) {
            PhiDialogLine("有正在渲染的任务，取消后要移除已经渲染出来的视频文件吗？", dim = false)
        }
    }

    // ── 输出弹窗 ──
    outputTask?.let { task ->
        val failed = task.status == ExportStatus.FAILED || task.status == ExportStatus.CANCELED
        val body = buildString {
            if (task.error.isNotBlank()) append(task.error)
            else {
                append("状态：${statusLabel(task)}\n")
                append("谱面：${task.chart.path}\n")
                if (task.outputUri.isNotBlank()) append("输出：${task.outputUri}\n")
                if (task.total > 0) append("帧数：${task.frame}/${task.total}\n")
                append("\n（安卓端没有保留渲染过程的完整日志，这里只显示失败原因与任务信息）")
            }
        }
        PhiDialog(
            title = "输出",
            onDismissRequest = { outputTask = null },
            actions = {
                if (failed) {
                    PhiDialogButton("删除残缺输出", {
                        queue.deleteOutput(task.id)
                        toast("已删除残缺的输出文件")
                        outputTask = null
                    })
                }
                PhiDialogButton("复制输出", {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("output", body))
                    toast("已复制到剪贴板")
                })
                PhiDialogButton("关闭", { outputTask = null }, primary = true)
            },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .background(Phi.BgBase, RectangleShape)
                    .border(0.5.dp, Phi.Border3, RectangleShape)
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(
                    body,
                    color = Phi.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

/** 折叠行右侧的状态图标（与桌面端 `statusIcon` 一一对应）。 */
private fun statusIcon(task: ExportTask): ImageVector = when (task.status) {
    ExportStatus.QUEUED -> Icons.Outlined.HourglassEmpty
    ExportStatus.LOADING, ExportStatus.RUNNING -> Icons.Outlined.PauseCircleOutline
    ExportStatus.DONE -> Icons.Outlined.CheckCircle
    ExportStatus.FAILED -> Icons.Outlined.ErrorOutline
    ExportStatus.CANCELED -> Icons.Outlined.Cancel
}

private fun formatDuration(seconds: Double): String {
    val total = kotlin.math.ceil(seconds).toInt().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return when {
        h > 0 -> "$h 时 $m 分 $s 秒"
        m > 0 -> "$m 分 $s 秒"
        else -> "$s 秒"
    }
}

/** 状态描述（与桌面端 `describeStatus` 同口径）。 */
private fun statusLabel(task: ExportTask): String {
    val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
    return when (task.status) {
        ExportStatus.QUEUED -> "等待中…"
        ExportStatus.LOADING -> "加载中…"
        ExportStatus.RUNNING -> {
            if (task.muxing) "混音中…"
            else {
                val elapsed = ((System.currentTimeMillis() - task.createdAt) / 1000.0).coerceAtLeast(0.001)
                val fps = if (task.frame > 0) task.frame / elapsed else 0.0
                val estimate = if (fps > 0.01 && task.total > task.frame) (task.total - task.frame) / fps else 0.0
                val tail = buildString {
                    if (fps > 0.01) append(String.format(Locale.US, ", %.1f FPS", fps))
                    if (estimate > 0.5) append(", 预计 ${formatDuration(estimate)} 结束")
                }
                String.format(Locale.US, "渲染中 (%.2f%%)", pct * 100f) + tail
            }
        }
        ExportStatus.DONE -> {
            val elapsed = if (task.finishedAt > task.createdAt) (task.finishedAt - task.createdAt) / 1000.0 else 0.0
            if (elapsed > 0.5) "已完成，耗时 ${formatDuration(elapsed)}" else "已完成"
        }
        ExportStatus.CANCELED -> "已取消"
        ExportStatus.FAILED -> "失败"
    }
}

/** 一条任务：左侧勾选框 + 右侧卡片（折叠行 / 进度条 / 展开详情）。 */
@Composable
private fun TaskItem(
    task: ExportTask,
    expanded: Boolean,
    selected: Boolean,
    onToggleExpand: () -> Unit,
    onToggleSelect: () -> Unit,
    onOpenInRender: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onShowOutput: () -> Unit,
    onOpenOutput: () -> Unit,
    onCopyPath: () -> Unit,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(150),
        label = "taskChevron",
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        // 勾选框：桌面端悬停 / 选中才显示；手机没有悬停，常驻显示以便批量选择。
        Box(
            Modifier
                .padding(top = 17.dp, end = 8.dp)
                .size(26.dp)
                .background(if (selected) Phi.Accent else Color.Transparent, RectangleShape)
                .border(1.dp, if (selected) Phi.Accent else Phi.Border3, RectangleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleSelect,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(Icons.Outlined.Check, contentDescription = "选择", tint = Phi.OnPrimary, modifier = Modifier.size(18.dp))
            }
        }

        Column(
            Modifier
                .weight(1f)
                .background(Phi.BgLayer1, RectangleShape)
                .border(0.5.dp, Phi.Border3, RectangleShape),
        ) {
            // ── 折叠行 ──
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleExpand,
                    )
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TaskThumb(path = task.chart.illustrationPath)
                Spacer(Modifier.width(12.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        task.chart.name,
                        color = Phi.Text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(12.dp))
                    DiffBadge(chartLevelText(task.chart))
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    statusIcon(task),
                    contentDescription = statusLabel(task),
                    tint = Phi.TextSecondary,
                    modifier = Modifier.size(21.dp),
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Outlined.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = Phi.TextCaption,
                    modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = chevronRotation },
                )
            }

            // ── 进度条：渲染走百分比，加载 / 混音走不确定态 ──
            when {
                task.status == ExportStatus.RUNNING && !task.muxing -> {
                    val pct = if (task.total > 0) task.frame.toFloat() / task.total else 0f
                    PhiProgressBar(pct, height = 6.dp)
                }
                task.status == ExportStatus.LOADING || (task.status == ExportStatus.RUNNING && task.muxing) -> {
                    PhiProgressBar(0f, height = 6.dp, indeterminate = true)
                }
            }

            // ── 展开详情：200 dp 横幅 + 状态 / 路径 / 操作按钮 ──
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(PhiDurMs, easing = PhiEase)),
                exit = shrinkVertically(tween(PhiDurMs, easing = PhiEase)),
            ) {
                Column {
                    Box(Modifier.fillMaxWidth()) {
                        ChartHero(entry = task.chart, onPick = {}, fixedHeight = 200.dp)
                        // 桌面端悬停时整层浮出「载入到渲染页」；手机改成居中一枚常驻按钮。
                        Box(
                            Modifier
                                .align(Alignment.Center)
                                .size(56.dp)
                                .background(Color.Black.copy(alpha = 0.45f), RectangleShape)
                                .border(0.5.dp, Phi.Border3, RectangleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onOpenInRender,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Refresh,
                                contentDescription = "载入到渲染页",
                                tint = Phi.Text,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(statusLabel(task), color = Phi.TextSecondary, fontSize = 13.5.sp)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                task.chart.path,
                                color = Phi.TextCaption,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onCopyPath,
                                ),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            when (task.status) {
                                ExportStatus.QUEUED, ExportStatus.LOADING, ExportStatus.RUNNING -> {
                                    IconAction(Icons.Outlined.Cancel, "取消", onCancel)
                                }
                                ExportStatus.FAILED, ExportStatus.CANCELED -> {
                                    IconAction(Icons.Outlined.Refresh, "重试", onRetry)
                                    IconAction(Icons.Outlined.Delete, "移除任务", onRemove)
                                    IconAction(Icons.Outlined.BugReport, "查看输出", onShowOutput)
                                }
                                ExportStatus.DONE -> {
                                    IconAction(Icons.Outlined.OpenInNew, "打开文件", onOpenOutput)
                                    IconAction(Icons.Outlined.BugReport, "查看输出", onShowOutput)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 折叠行左侧的小曲绘（64 dp 宽、2048:1080 比例，与桌面端 `.task-row__cover` 同款）。 */
@Composable
private fun TaskThumb(path: String?) {
    Box(
        Modifier
            .width(64.dp)
            .height(64.dp * 1080f / 2048f)
            .background(Phi.BgLayer3, RectangleShape)
            .border(0.5.dp, Phi.Border3, RectangleShape)
            .clip(RectangleShape),
        contentAlignment = Alignment.Center,
    ) {
        var bitmap by remember(path) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
        LaunchedEffect(path) {
            bitmap = if (path == null) null else withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
            }
        }
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text("▤", color = Phi.TextCaption, fontSize = 16.sp)
        }
    }
}

/** 难度徽章：与 ChartHero 同款（灰底白字、直角、20 dp 高）。 */
@Composable
private fun DiffBadge(text: String) {
    Box(
        Modifier
            .height(20.dp)
            .background(Phi.TrackThumb, RectangleShape)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text.uppercase(),
            color = Color.White,
            fontSize = 11.5.sp,
            letterSpacing = 0.69.sp,
            maxLines = 1,
        )
    }
}

/** 底部操作按钮：40 dp 方形、桌面端 `.task-foot__buttons .btn` 的图标按钮。 */
@Composable
private fun IconAction(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .background(Phi.Hover, RectangleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = Phi.Text, modifier = Modifier.size(20.dp))
    }
}
