package com.daogemm.dpr.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ChartListScreen(
    repo: ChartRepository,
    onBack: () -> Unit,
    onPick: (ChartEntry) -> Unit,
    onExport: (ChartEntry) -> Unit,
    multiSelect: Boolean = false,
    selected: List<ChartEntry> = emptyList(),
    onSelectionChange: (List<ChartEntry>) -> Unit = {},
    onConfirm: () -> Unit = {},
) {
    var charts by remember { mutableStateOf<List<ChartEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var importing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val expanded = GameSettings.load(LocalContext.current).listExpand

    suspend fun refresh() {
        loading = true
        charts = withContext(Dispatchers.IO) { repo.scan() }
        loading = false
    }

    LaunchedEffect(Unit) { refresh() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.importZip(uri) }
            importing = false
            result.onFailure { message = "导入失败：${it.message}" }
            refresh()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 10.dp, top = 44.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                "谱面",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { scope.launch { refresh() } }) {
                Icon(Icons.Filled.Refresh, contentDescription = "刷新")
            }
            IconButton(
                onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                enabled = !importing,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "导入 zip")
            }
        }

        if (importing) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("正在导入…", style = MaterialTheme.typography.bodyMedium)
            }
        }

        message?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
            }

            charts.isEmpty() -> EmptyCharts(
                onImport = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
            )

            else -> LazyColumn(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(charts, key = { it.path }) { entry ->
                    ChartRow(
                        entry = entry,
                        repo = repo,
                        multiSelect = multiSelect,
                        checked = selected.any { it.path == entry.path },
                        onClick = {
                            if (multiSelect) {
                                val next = if (selected.any { it.path == entry.path }) selected - entry else selected + entry
                                onSelectionChange(next)
                            } else onPick(entry)
                        },
                        onExport = { onExport(entry) },
                        expanded = expanded,
                    )
                }
            }
        }

        if (multiSelect) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Phi.NavFill)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("已选 ${selected.size} 张", color = Phi.Text, modifier = Modifier.weight(1f))
                TextButton(onClick = { onSelectionChange(if (selected.size == charts.size) emptyList() else charts) }) {
                    Text(if (selected.size == charts.size) "取消全选" else "全选")
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onConfirm, enabled = selected.isNotEmpty()) { Text("完成") }
            }
        }
    }
}

@Composable
private fun ChartRow(
    entry: ChartEntry,
    repo: ChartRepository,
    onClick: () -> Unit,
    onExport: () -> Unit,
    multiSelect: Boolean = false,
    checked: Boolean = false,
    expanded: Boolean = true,
) {
    val bitmap by produceState<android.graphics.Bitmap?>(null, entry.path) {
        value = withContext(Dispatchers.IO) { repo.loadIllustration(entry, 256) }
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(0.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, Phi.Border3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multiSelect) {
                Checkbox(checked = checked, onCheckedChange = { onClick() })
                Spacer(Modifier.width(6.dp))
            }
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(0.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        entry.name.take(1),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.width(14.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    listOf(entry.difficulty.ifBlank { "?" }, "Lv.${entry.level.ifBlank { "?" }}" ).joinToString("  ·  "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (expanded && entry.charter.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "谱师 ${entry.charter}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text(
                entry.level.ifBlank { "—" },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Black,
                color = Phi.Accent.copy(alpha = 0.9f),
            )

            Spacer(Modifier.width(6.dp))

            // 导出按钮
            IconButton(onClick = onExport, modifier = Modifier.size(36.dp)) {
                Text("⬇", style = MaterialTheme.typography.titleMedium, color = Phi.Accent)
            }
        }
    }
}

@Composable
private fun EmptyCharts(onImport: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "还没有谱面",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "点右上角 + 导入 zip，或把谱面目录放进\nAndroid/data/com.daogemm.dpr/files/charts/",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(18.dp))
            TextButton(onClick = onImport) { Text("导入谱面") }
        }
    }
}
