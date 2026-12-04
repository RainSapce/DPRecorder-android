package com.daogemm.dpr.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
 * 版式照截图：卡片网格；卡上从上到下是曲绘缩略图、草稿名、修改时间。末尾那张虚线框的
 * 「+ 新建草稿」卡片负责建新项目。
 *
 * [compact] 是「正和编辑器并排」时的窄版：整页只剩 1/4 屏宽，标题栏和左栏都放不下，
 * 所以只留一条细横条 + 单列卡片 —— 左边选草稿、右边改草稿，就是桌面端那个
 * 「列表窗口 + 编辑窗口」的关系。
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
     * 桌面能拖是因为 Tauri 直接拿到磁盘路径和目录；Android 上 SAF 给的是一次性
     * `content://`，所以这里选完就**解包到草稿自己的素材目录**，再把谱面、包里的音乐和曲绘
     * 一起挂到三条主轨上 —— 用户按一下「用这个包建草稿」，效果和拖进来一样。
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
                        // 素材库里那份「已导进来」的清单，和桌面 drag 后一致
                        media = listOfNotNull(chart.chart, chart.music, chart.cover),
                    )
                    val saved = withContext(Dispatchers.IO) { drafts.save(next) }
                    refresh()
                    message = "已导入「${saved.name}」"
                    onOpen(saved)
                },
                onFailure = { error ->
                    // 建了又没导进来，就别留一份空草稿在列表里
                    withContext(Dispatchers.IO) { drafts.delete(created.id) }
                    message = error.message ?: "导入失败"
                },
            )
        }
    }

    LaunchedEffect(compact) { refresh() }

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        if (!compact) DprTopBarTabs(Part.Editor, onTab)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (!compact) EditorRail("编辑窗口", onTab)

            Column(Modifier.weight(1f).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(if (compact) 34.dp else 44.dp)
                        .padding(horizontal = if (compact) 8.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "编辑窗口",
                        color = Phi.Text,
                        fontSize = if (compact) 12.sp else 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("${items.size} 份", color = Phi.TextCaption, fontSize = 10.sp)
                    Spacer(Modifier.weight(1f))
                    message?.let {
                        Text(
                            it, color = Phi.Accent, fontSize = 9.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp),
                        )
                    }
                }

                // 一张草稿都没有时也要能建 —— 所以「新建」那张卡片始终在网格里，
                // 空列表只是没有前面的草稿卡，不是整页换成一句提示。
                LazyVerticalGrid(
                    // 自适应列宽：窄版 1 列、正常宽度 3~4 列，不用两套布局
                    columns = GridCells.Adaptive(minSize = if (compact) 104.dp else 160.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = if (compact) 8.dp else 14.dp,
                        vertical = 6.dp,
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
                            onDelete = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { drafts.delete(draft.id) }
                                    refresh()
                                    message = "已删除「${draft.name}」"
                                }
                            },
                        )
                    }
                    item {
                        NewDraftCard(compact, "新建草稿", "从空白开始") {
                            scope.launch {
                                val draft = withContext(Dispatchers.IO) { drafts.create() }
                                refresh()
                                message = "已新建「${draft.name}」"
                                // 新建之后直接开编辑器，少一次点击
                                onOpen(draft)
                            }
                        }
                    }
                    // 没有拖放，也没有谱面库：直接调系统文件选择器，选完解包建草稿再打开
                    item {
                        NewDraftCard(compact, "导入谱面", "选 .pez / .zip") {
                            chartPicker.launch(arrayOf("*/*"))
                        }
                    }
                }
            }
        }
    }
}

/** 一张草稿卡片：曲绘 / 名字 / 改过的时间。整张可点，点开就是在右边打开编辑器。 */
@Composable
private fun DraftCard(
    draft: EditorDraft,
    compact: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Phi.BgLayer1, RectangleShape)
            .border(1.dp, Phi.Border3, RectangleShape)
            .clickable { onOpen() },
    ) {
        // 曲绘：草稿自己挂了就用它，没有就看谱面包里的插画，都没有就留个占位。
        Box(
            Modifier.fillMaxWidth().aspectRatio(2.4f).background(Phi.BgLayer3),
            contentAlignment = Alignment.Center,
        ) {
            val cover = draft.cover?.path?.takeIf { File(it).isFile }
            if (cover != null) {
                CoverImage(cover, Modifier.fillMaxSize(), ContentScale.Crop)
            } else {
                Text("▤", color = Phi.TextDimmed, fontSize = 22.sp)
            }
            // 删除：右上角一个小小的 ×，只在非窄版显示（窄版卡片太窄，容易误触）
            if (!compact) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(3.dp).size(18.dp)
                        .background(Color(0x99000000), RectangleShape)
                        .clickable { onDelete() },
                    contentAlignment = Alignment.Center,
                ) { Text("×", color = Phi.TextSecondary, fontSize = 11.sp) }
            }
        }
        Column(Modifier.padding(horizontal = if (compact) 7.dp else 10.dp, vertical = if (compact) 5.dp else 8.dp)) {
            Text(
                draft.name.ifBlank { "未命名草稿" },
                color = Phi.Text, fontSize = if (compact) 10.sp else 11.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!compact) {
                Spacer(Modifier.height(3.dp))
                Text(
                    formatTime(draft.updated),
                    color = Phi.TextCaption, fontSize = 9.sp,
                )
            }
        }
    }
}

/** 虚线框的「＋」卡片：新建草稿 / 导入谱面都用它，只是文案不同。 */
@Composable
private fun NewDraftCard(compact: Boolean, title: String, subtitle: String = "", onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Phi.Border3, RectangleShape)
            .clickable { onClick() }
            .padding(vertical = if (compact) 14.dp else 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("+", color = Phi.TextTertiary, fontSize = if (compact) 16.sp else 20.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            title, color = Phi.TextTertiary,
            fontSize = if (compact) 9.sp else 10.sp, textAlign = TextAlign.Center,
        )
        if (subtitle.isNotBlank() && !compact) {
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle, color = Phi.TextDimmed,
                fontSize = 8.sp, textAlign = TextAlign.Center,
            )
        }
    }
}

/** DPE 的左栏：四个一级页面 + 沉底的设置。 */
@Composable
fun EditorRail(active: String, onTab: (String) -> Unit) {
    Column(
        Modifier.width(178.dp).fillMaxSize().background(Phi.NavFill).padding(vertical = 6.dp),
    ) {
        Part.Editor.nav.forEach { label ->
            Row(
                Modifier.fillMaxWidth().height(30.dp)
                    .background(if (label == active) Phi.BgLayer2 else Color.Transparent)
                    .clickable { onTab(label) }
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(2.dp).height(14.dp).background(if (label == active) Phi.Accent else Color.Transparent))
                Spacer(Modifier.width(10.dp))
                Text(
                    label,
                    color = if (label == active) Phi.Text else Phi.TextTertiary,
                    fontSize = 11.sp,
                    fontWeight = if (label == active) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border1))
        Row(
            Modifier.fillMaxWidth().height(30.dp).clickable { onTab("设置") }
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(12.dp))
            Text("设置", color = Phi.TextTertiary, fontSize = 11.sp)
        }
    }
}

/** 时间戳 → `MM-DD HH:mm`（桌面端同款，够认出哪份是刚改过的）。 */
private fun formatTime(ms: Long): String {
    if (ms <= 0) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
