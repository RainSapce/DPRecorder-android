package com.daogemm.dpr.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.editor.DraftRepository
import com.daogemm.dpr.editor.EditorDraft
import com.daogemm.dpr.editor.EditorImport
import com.daogemm.dpr.editor.MediaImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * DPE「编辑窗口」页：一份份草稿的列表（桌面端 `ChartEditView.vue`）。
 *
 * 版式：分组标题 + 自适应卡片网格；卡片从上到下是曲绘缩略图、草稿名、修改时间，
 * 末尾两张「新建草稿」「导入谱面」卡片与桌面端一致。
 *
 * [compact] 是「正和编辑器并排」时的窄版：整页只剩 1/4 屏宽，只留一条细标题 + 单列卡片。
 */
@Composable
fun ChartEditScreen(
    repo: ChartRepository,
    onTab: (String) -> Unit,
    compact: Boolean = false,
    onOpen: (EditorDraft) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val baseDir = remember { context.getExternalFilesDir(null) ?: context.filesDir }
    val drafts = remember { DraftRepository(baseDir) }
    var items by remember { mutableStateOf<List<Pair<EditorDraft, File>>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        items = withContext(Dispatchers.IO) { drafts.list() }
    }

    /**
     * 「导入谱面」= 桌面端把谱面包拖进窗口的等价动作。
     *
     * Android 上 SAF 给的是一次性 `content://`，所以这里选完就**解包到草稿自己的素材目录**，
     * 再把谱面、包里的音乐和曲绘一起挂到三条主轨上。
     */
    val chartPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val created = withContext(Dispatchers.IO) { drafts.create() }
            val mediaDir = MediaImport.mediaDir(baseDir, created.id)
            val imported = withContext(Dispatchers.IO) {
                runCatching { EditorImport.fromUri(context, uri, mediaDir) }
            }
            imported.fold(
                onSuccess = { chart ->
                    val next = created.copy(
                        name = chart.info.name.ifBlank { created.name },
                        info = chart.info,
                        chart = chart.chart,
                        music = chart.music ?: created.music,
                        cover = chart.cover ?: created.cover,
                        media = listOfNotNull(chart.chart, chart.music, chart.cover),
                    )
                    val saved = withContext(Dispatchers.IO) { drafts.save(next) }
                    refresh()
                    message = "已导入「${saved.name}」"
                    onOpen(saved)
                },
                onFailure = { error ->
                    withContext(Dispatchers.IO) { drafts.delete(created.id) }
                    message = error.message ?: "导入失败"
                },
            )
        }
    }

    LaunchedEffect(compact) { refresh() }

    val onNew: () -> Unit = {
        scope.launch {
            val draft = withContext(Dispatchers.IO) { drafts.create() }
            refresh()
            message = "已新建「${draft.name}」"
            onOpen(draft)
        }
    }
    val onImport: () -> Unit = { chartPicker.launch(arrayOf("*/*")) }

    if (compact) {
        // 与编辑器并排：只剩 1/4 屏宽，不画顶栏和导航
        Column(Modifier.fillMaxSize().background(Phi.BgPage)) {
            Row(
                Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("编辑窗口", color = Phi.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text("${items.size} 份", color = Phi.TextCaption, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                message?.let {
                    Text(it, color = Phi.Accent, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            DraftGrid(
                items = items,
                compact = true,
                onOpen = onOpen,
                onNew = onNew,
                onImport = onImport,
                onDelete = { draft ->
                    scope.launch {
                        withContext(Dispatchers.IO) { drafts.delete(draft.id) }
                        refresh()
                        message = "已删除「${draft.name}」"
                    }
                },
            )
        }
    } else {
        DprScaffold(part = Part.Editor, activeTab = "编辑窗口", onTab = onTab) { isCompact ->
            Column(Modifier.fillMaxSize().background(Phi.BgPage)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = if (isCompact) 16.dp else 20.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("编辑窗口", color = Phi.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text("${items.size} 份草稿 · 点卡片打开编辑器", color = Phi.TextCaption, fontSize = 12.sp)
                    }
                    message?.let {
                        Text(
                            it,
                            color = Phi.Accent,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(120.dp),
                        )
                    }
                }
                DraftGrid(
                    items = items,
                    compact = isCompact,
                    onOpen = onOpen,
                    onNew = onNew,
                    onImport = onImport,
                    onDelete = { draft ->
                        scope.launch {
                            withContext(Dispatchers.IO) { drafts.delete(draft.id) }
                            refresh()
                            message = "已删除「${draft.name}」"
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DraftGrid(
    items: List<Pair<EditorDraft, File>>,
    compact: Boolean,
    onOpen: (EditorDraft) -> Unit,
    onNew: () -> Unit,
    onImport: () -> Unit,
    onDelete: (EditorDraft) -> Unit,
) {
    // 自适应列宽：窄版 1 列、正常宽度 2~4 列
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = if (compact) 106.dp else 168.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = if (compact) 8.dp else 20.dp,
            end = if (compact) 8.dp else 20.dp,
            top = 4.dp,
            bottom = 20.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
        items(items.size, key = { items[it].first.id }) { index ->
            val draft = items[index].first
            DraftCard(
                draft = draft,
                compact = compact,
                onOpen = { onOpen(draft) },
                onDelete = { onDelete(draft) },
            )
        }
        item {
            NewDraftCard(compact, "新建草稿", "从空白开始", onNew)
        }
        item {
            NewDraftCard(compact, "导入谱面", "选 .pez / .zip", onImport)
        }
    }
}

/** 一张草稿卡片：曲绘 / 名字 / 改过的时间，整张可点。 */
@Composable
private fun DraftCard(
    draft: EditorDraft,
    compact: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 桌面端 `.draft-card`：border-color / background 0.2s 过渡，hover 提亮到 layer-2。
    val bg = phiColor(if (pressed) Phi.BgLayer2 else Phi.BgSurface, label = "draftBg")
    val borderColor = phiColor(if (pressed) Phi.Border4 else Phi.Border2, label = "draftBorder")
    Column(
        Modifier
            .fillMaxWidth()
            .background(bg, RectangleShape)
            .border(1.dp, borderColor, RectangleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onOpen),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.8f).background(Phi.BgRaised),
            contentAlignment = Alignment.Center,
        ) {
            val cover = draft.cover?.path?.takeIf { File(it).isFile }
            if (cover != null) {
                CoverImage(cover, Modifier.fillMaxSize(), ContentScale.Crop)
            } else {
                Text("▤", color = Phi.TextDimmed, fontSize = 24.sp)
            }
            if (!compact) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(28.dp)
                        .background(Color(0x99000000), RectangleShape)
                        .clickable(onClick = onDelete),
                    contentAlignment = Alignment.Center,
                ) { Text("×", color = Phi.TextSecondary, fontSize = 14.sp) }
            }
        }
        Column(Modifier.padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 6.dp else 9.dp)) {
            Text(
                draft.name.ifBlank { "未命名草稿" },
                color = Phi.Text,
                fontSize = if (compact) 11.sp else 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact) {
                Spacer(Modifier.height(3.dp))
                Text(formatTime(draft.updated), color = Phi.TextCaption, fontSize = 11.sp)
            }
        }
    }
}

/** 虚线感的「＋」卡片：新建草稿 / 导入谱面都用它，只是文案不同。 */
@Composable
private fun NewDraftCard(compact: Boolean, title: String, subtitle: String = "", onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .height(if (compact) 104.dp else 132.dp)
            .background(Phi.BgSurface, RectangleShape)
            .border(1.dp, Phi.Border3, RectangleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("+", color = Phi.TextTertiary, fontSize = if (compact) 18.sp else 24.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            title,
            color = Phi.TextSecondary,
            fontSize = if (compact) 11.sp else 14.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        if (subtitle.isNotBlank() && !compact) {
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                color = Phi.TextCaption,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** DPE 的左栏：四个一级页面 + 沉底的设置（保留给旧调用方，新布局改用 [DprScaffold]）。 */
@Composable
fun EditorRail(active: String, onTab: (String) -> Unit) {
    Column(
        Modifier.width(200.dp).fillMaxSize().background(Phi.NavFill).padding(vertical = 6.dp),
    ) {
        Part.Editor.nav.forEach { label ->
            Row(
                Modifier.fillMaxWidth().height(42.dp)
                    .background(if (label == active) Phi.NavActive else Color.Transparent)
                    .clickable { onTab(label) }
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(3.dp).height(16.dp).background(if (label == active) Phi.Accent else Color.Transparent))
                Spacer(Modifier.width(10.dp))
                Text(
                    label,
                    color = if (label == active) Phi.Text else Phi.TextTertiary,
                    fontSize = 13.sp,
                    fontWeight = if (label == active) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        DprHairline(Modifier.background(Phi.Border1))
        Row(
            Modifier.fillMaxWidth().height(42.dp).clickable { onTab("设置") }
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(12.dp))
            Text("设置", color = Phi.TextTertiary, fontSize = 13.sp)
        }
    }
}

/** 时间戳 → `MM-DD HH:mm`（桌面端同款，够认出哪份是刚改过的）。 */
private fun formatTime(ms: Long): String {
    if (ms <= 0) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
