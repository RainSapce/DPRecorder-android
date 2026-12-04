package com.daogemm.dpr.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.editor.DraftInfo
import com.daogemm.dpr.editor.DraftLane
import com.daogemm.dpr.editor.DraftMedia
import com.daogemm.dpr.editor.DraftRepository
import com.daogemm.dpr.editor.EditorDraft
import com.daogemm.dpr.editor.EditorExport
import com.daogemm.dpr.editor.EditorImport
import com.daogemm.dpr.editor.KIND_CHART
import com.daogemm.dpr.editor.KIND_COVER
import com.daogemm.dpr.editor.KIND_LYRIC
import com.daogemm.dpr.editor.KIND_MUSIC
import com.daogemm.dpr.editor.LANE_AUDIO
import com.daogemm.dpr.editor.LANE_IMAGE
import com.daogemm.dpr.editor.LANE_TEXT
import com.daogemm.dpr.editor.MediaImport
import com.daogemm.dpr.editor.TRACK_CHART
import com.daogemm.dpr.editor.TRACK_COVER
import com.daogemm.dpr.editor.TRACK_MUSIC
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * DPE「编辑窗口」的编辑器本体（桌面端 `EditorWindow.vue` + `EditorInspector` / `EditorPreview`
 * / `EditorEditBar` / `EditorTimeline` 四块）。
 *
 * 这里的宽度是「屏宽 3/4」：主界面占左边 1/4，编辑器占右边 3/4（见 [com.daogemm.dpr.SplitLayout]）。
 * 所以内部按三块排：左边功能栏（素材 / 信息）、中间预览、底部时间轴。
 *
 * 和桌面端的差别：
 *  - 素材导入走 SAF 并**复制进草稿目录**（`content://` 授权活不过重启，见 `MediaImport`）
 *  - 不做独立窗口，`BackHandler` 就是关窗
 *  - 特效轨（文字噪域）还没接，轨道数据仍然原样读写，不丢桌面端写下的字段
 */
@Composable
fun EditorScreen(draftId: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val baseDir = remember { context.getExternalFilesDir(null) ?: context.filesDir }
    val repo = remember { DraftRepository(baseDir) }

    var draft by remember { mutableStateOf<EditorDraft?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var duration by remember { mutableStateOf(0.0) }
    var selected by remember { mutableStateOf<String?>(TRACK_MUSIC) }
    var saveJob by remember { mutableStateOf<Job?>(null) }

    /** 改草稿的统一入口：先落 UI 状态，再防抖写盘（连续拖字段不会把磁盘写满）。 */
    fun apply(next: EditorDraft) {
        draft = next
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(280)
            withContext(Dispatchers.IO) { repo.save(next) }
        }
    }

    LaunchedEffect(draftId) {
        val loaded = withContext(Dispatchers.IO) { repo.load(draftId) }
        draft = loaded
        duration = loaded?.music?.path?.takeIf { File(it).isFile }
            ?.let { withContext(Dispatchers.IO) { MediaImport.audioDuration(it) } } ?: 0.0
    }

    val current = draft
    if (current == null) {
        Box(Modifier.fillMaxSize().background(Phi.BgBase), contentAlignment = Alignment.Center) {
            Text("草稿不存在或读不出来", color = Phi.TextCaption, fontSize = 12.sp)
        }
        return
    }

    BackHandler { onClose() }

    Column(Modifier.fillMaxSize().background(Phi.BgBase)) {
        EditorTitleBar(
            draft = current,
            status = status,
            onClose = onClose,
            onExport = {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { EditorExport.export(current, File(baseDir, "dpe/editor/export")) }
                    }
                    status = result.fold(
                        onSuccess = { "已导出：${it.name}" },
                        onFailure = { it.message ?: "导出失败" },
                    )
                }
            },
        )

        Row(Modifier.weight(1f).fillMaxWidth()) {
            SidePanel(
                draft = current,
                mediaDir = MediaImport.mediaDir(baseDir, current.id),
                onApply = ::apply,
                onStatus = { status = it },
            )
            Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
            PreviewPane(current, Modifier.weight(1f))
        }

        Timeline(
            draft = current,
            duration = max(duration, 10.0),
            selected = selected,
            onSelect = { selected = it },
            onApply = ::apply,
        )
    }
}

// ─────────────────────────────── 标题栏 ───────────────────────────────

/** 编辑器自己的标题栏：草稿名 + 目录 + 导出 / 关闭。和桌面端 `.editor-titlebar` 同形。 */
@Composable
private fun EditorTitleBar(
    draft: EditorDraft,
    status: String?,
    onClose: () -> Unit,
    onExport: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(40.dp).background(Phi.NavFill).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).background(Phi.Accent, RectangleShape))
        Spacer(Modifier.width(8.dp))
        Text(
            draft.name.ifBlank { "未命名草稿" },
            color = Phi.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(150.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            status ?: draft.dir,
            color = if (status != null) Phi.Accent else Phi.TextCaption,
            fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        DprButton("导出 .pez", onExport, accent = true)
        Spacer(Modifier.width(6.dp))
        DprButton("关闭", onClose)
    }
}

// ─────────────────────────────── 左侧功能栏 ───────────────────────────────

private enum class PanelTab(val label: String) { Media("素材"), Info("信息") }

@Composable
private fun SidePanel(
    draft: EditorDraft,
    mediaDir: File,
    onApply: (EditorDraft) -> Unit,
    onStatus: (String) -> Unit,
) {
    var tab by remember { mutableStateOf(PanelTab.Media) }

    Column(Modifier.width(196.dp).fillMaxHeight().background(Phi.BgLayer1)) {
        Row(Modifier.fillMaxWidth().height(30.dp)) {
            PanelTab.entries.forEach { item ->
                val active = item == tab
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .background(if (active) Phi.BgLayer2 else Color.Transparent)
                        .clickable { tab = item },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        item.label,
                        color = if (active) Phi.Text else Phi.TextTertiary,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border2))

        when (tab) {
            PanelTab.Media -> MediaPanel(draft, mediaDir, onApply, onStatus)
            PanelTab.Info -> InfoPanel(draft, onApply)
        }
    }
}

@Composable
private fun MediaPanel(
    draft: EditorDraft,
    mediaDir: File,
    onApply: (EditorDraft) -> Unit,
    onStatus: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                uris.flatMap { uri ->
                    // 谱面包（.pez/.zip）要解开才能用：解开后把包里的音乐和曲绘也一起收进素材库
                    val chart = runCatching { EditorImport.fromUri(context, uri, mediaDir) }.getOrNull()
                    if (chart != null) {
                        listOfNotNull(chart.chart, chart.music, chart.cover)
                    } else {
                        listOfNotNull(runCatching { MediaImport.import(context, uri, mediaDir) }.getOrNull())
                    }
                }
            }
            if (imported.isEmpty()) {
                onStatus("没有可识别的素材（谱面 / 音频 / 图片 / 歌词）")
                return@launch
            }
            var next = draft
            imported.forEach { next = next.withMedia(it) }
            onApply(next)
            onStatus("已导入 ${imported.size} 项素材")
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("素材库 ${draft.media.size}", color = Phi.TextTertiary, fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            DprButton("+ 导入", { picker.launch(arrayOf("*/*")) })
        }

        if (draft.media.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("点「导入」挑谱面 / 音频 / 曲绘", color = Phi.TextDimmed, fontSize = 10.sp)
            }
            return@Column
        }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(draft.media, key = { it.path }) { media ->
                MediaRow(
                    media = media,
                    onTrack = draft.onTrack(media.kind)?.path == media.path,
                    targets = targetsFor(draft, media),
                    onPick = { label, next ->
                        onApply(next)
                        onStatus("已把「${media.name}」$label")
                    },
                    onRemove = {
                        onApply(draft.forgetMedia(media.path))
                        onStatus("已移除「${media.name}」")
                    },
                )
            }
        }
    }
}

/**
 * 一项素材能放到哪儿。
 *
 * 桌面端是把素材从库里**拖**到某条轨上（`EditorInspector` 的 drop 处理）；Android 没有拖，
 * 所以同一个动作换成「点一下素材 → 弹出可放的位置」—— 能放的轨列全，选哪个就是拖到哪。
 *
 * 返回的是「位置说明 → 应用后的草稿」，直接给菜单用。
 */
private fun targetsFor(draft: EditorDraft, media: DraftMedia): List<Pair<String, EditorDraft>> {
    val out = mutableListOf<Pair<String, EditorDraft>>()

    // 1) 主轨：谱面 / 音乐 / 曲绘各有一条，按素材类型对号入座
    when (media.kind) {
        KIND_CHART, KIND_MUSIC, KIND_COVER -> out +=
            "放到${kindLabel(media.kind)}主轨" to draft.withMedia(media)
    }

    // 2) 自己加的轨：图片轨收图片、音频轨收音频、文字轨收歌词
    val inLibrary = draft.copy(
        media = if (draft.media.any { it.path == media.path }) draft.media else draft.media + media,
    )
    draft.lanes.forEach { lane ->
        val accepts = when (lane.kind) {
            LANE_IMAGE -> media.kind == KIND_COVER
            LANE_AUDIO -> media.kind == KIND_MUSIC
            LANE_TEXT -> media.kind == KIND_LYRIC
            else -> false
        }
        if (accepts) {
            out += "放到「${lane.name.ifBlank { "轨道" }}」" to inLibrary.replaceLane(lane.copy(media = media))
        }
    }
    return out
}

private fun kindLabel(kind: String): String = when (kind) {
    KIND_CHART -> "谱面"
    KIND_MUSIC -> "音乐"
    KIND_COVER -> "曲绘"
    KIND_LYRIC -> "歌词"
    else -> "素材"
}

/**
 * 素材库里的一行。
 *
 * 点一下就有两个走向：只有一个可放位置（通常是主轨）就直接放；可放位置多于一个（比如一张图
 * 既能当曲绘、又能进某条图片轨）就弹菜单让用户挑 —— 这是桌面端「拖到哪条轨」的等价动作。
 */
@Composable
private fun MediaRow(
    media: DraftMedia,
    onTrack: Boolean,
    targets: List<Pair<String, EditorDraft>>,
    onPick: (String, EditorDraft) -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }

    Box {
        Row(
            Modifier.fillMaxWidth().height(30.dp).background(Phi.BgLayer2, RectangleShape)
                .border(1.dp, if (onTrack) Phi.Accent else Phi.Border3, RectangleShape)
                .clickable {
                    // 只有一个去处就别多一次点击；多个去处才弹菜单
                    if (targets.size == 1) {
                        val (label, next) = targets.first()
                        onPick(label, next)
                    } else if (targets.isEmpty()) {
                        open = false
                    } else {
                        open = true
                    }
                }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(kindLabel(media.kind).take(1), color = Phi.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Text(
                media.name, color = if (onTrack) Phi.Text else Phi.TextSecondary, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (onTrack) Text("●", color = Phi.Accent, fontSize = 8.sp)
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(18.dp).clickable { onRemove() },
                contentAlignment = Alignment.Center,
            ) { Text("×", color = Phi.TextTertiary, fontSize = 13.sp) }
        }

        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            targets.forEach { (label, next) ->
                DropdownMenuItem(
                    text = { Text(label, color = Phi.Text, fontSize = 11.sp) },
                    onClick = {
                        open = false
                        onPick(label, next)
                    },
                )
            }
        }
    }
}

@Composable
private fun InfoPanel(draft: EditorDraft, onApply: (EditorDraft) -> Unit) {
    val info = draft.info
    fun setInfo(next: DraftInfo) = onApply(draft.copy(info = next))

    Column(
        Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EditorField("草稿名", draft.name) { onApply(draft.copy(name = it)) }
        EditorField("曲名", info.name) { setInfo(info.copy(name = it)) }
        EditorField("难度（如 IN Lv.15）", info.difficulty) { setInfo(info.copy(difficulty = it)) }
        EditorField("谱师", info.charter) { setInfo(info.copy(charter = it)) }
        EditorField("曲师", info.composer) { setInfo(info.copy(composer = it)) }
        Spacer(Modifier.height(2.dp))
        Text(
            "曲名和音乐是导出的必需项。",
            color = Phi.TextCaption, fontSize = 9.sp,
        )
    }
}

/** 一个字段：标签在上、输入框在下。输入框用 BasicTextField 手画，跟主题那套直角一致。 */
@Composable
private fun EditorField(label: String, value: String, onChange: (String) -> Unit) {
    Column {
        Text(label, color = Phi.TextCaption, fontSize = 9.sp)
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier.fillMaxWidth().height(26.dp).background(Phi.Input, RectangleShape)
                .border(1.dp, Phi.Border3, RectangleShape).padding(horizontal = 7.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = Phi.Text, fontSize = 11.sp),
                cursorBrush = SolidColor(Phi.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ─────────────────────────────── 中间预览 ───────────────────────────────

/**
 * 实时谱面预览。
 *
 * 桌面端这里挂的是一整个 GL 预览窗口（`EditorPreview.vue` 走 `dpe_preview` 命令，把谱面
 * 交给引擎渲染）。Android 这一版先给「曲绘 + 信息」的静态画面：引擎预览要另开一个
 * SurfaceView 接同一个 GL 线程，是下一步的事，先不拿半成品占位骗人。
 */
@Composable
private fun PreviewPane(draft: EditorDraft, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxHeight().background(Phi.BgPage), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxHeight(0.86f).fillMaxWidth(0.72f)
                .background(Phi.BgBase, RectangleShape)
                .border(1.dp, Phi.Border3, RectangleShape),
            contentAlignment = Alignment.Center,
        ) {
            BlurredCoverBackground(draft.cover?.path, alpha = 0.5f)
            val cover = draft.cover?.path?.takeIf { File(it).isFile }
            if (cover != null) {
                CoverImage(cover, Modifier.fillMaxSize(), ContentScale.Crop)
            }
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Color(0xAA000000)).padding(10.dp),
            ) {
                Text(
                    draft.info.name.ifBlank { "（还没写曲名）" },
                    color = Phi.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    listOf(draft.info.difficulty, draft.info.charter, draft.info.composer)
                        .filter { it.isNotBlank() }.joinToString("  ·  ")
                        .ifBlank { "难度 / 谱师 / 曲师 还没填" },
                    color = Phi.TextSecondary, fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ─────────────────────────────── 时间轴 ───────────────────────────────

/** 时间轴的一行：主轨（音乐/谱面/曲绘）和自定义轨统一成这个形状再画。 */
private data class TrackRow(
    val id: String,
    val label: String,
    val detail: String,
    val start: Double,
    val length: Double,
    /** null 表示主轨：清空用 `setMainTrack(null)`。 */
    val lane: DraftLane?,
)

@Composable
private fun Timeline(
    draft: EditorDraft,
    duration: Double,
    selected: String?,
    onSelect: (String?) -> Unit,
    onApply: (EditorDraft) -> Unit,
) {
    val rows = remember(draft, duration) {
        buildList {
            add(
                TrackRow(
                    TRACK_MUSIC, "音乐",
                    draft.music?.name ?: "（空）",
                    0.0, if (draft.music != null) duration else 0.0, null,
                ),
            )
            add(
                TrackRow(
                    TRACK_CHART, "谱面",
                    draft.chart?.name ?: "（空）",
                    0.0, if (draft.chart != null) duration else 0.0, null,
                ),
            )
            add(
                TrackRow(
                    TRACK_COVER, "曲绘",
                    draft.cover?.name ?: "（空）",
                    0.0, if (draft.cover != null) duration else 0.0, null,
                ),
            )
            draft.lanes.forEach { lane ->
                add(
                    TrackRow(
                        lane.id,
                        lane.name.ifBlank { "轨道" },
                        lane.media?.name ?: lane.text.ifBlank { "（空）" },
                        lane.start,
                        if (lane.length > 0) lane.length else duration,
                        lane,
                    ),
                )
            }
        }
    }

    Column(Modifier.fillMaxWidth().height(190.dp).background(Phi.BgLayer1)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border2))
        Row(
            Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("时间轴", color = Phi.Text, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Text(formatSeconds(duration), color = Phi.TextCaption, fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            DprButton("+ 图片轨", { onApply(draft.addLane(LANE_IMAGE)) })
            Spacer(Modifier.width(6.dp))
            DprButton("+ 文字轨", { onApply(draft.addLane(LANE_TEXT)) })
            Spacer(Modifier.width(6.dp))
            DprButton("+ 音频轨", { onApply(draft.addLane(LANE_AUDIO)) })
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Phi.Border2))

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // 左列固定是轨道名，右列是刻度尺 + 片段块；两边共用同一份 rows，所以行数天然对齐。
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().height(18.dp)) {
                    Spacer(Modifier.width(TRACK_LABEL_WIDTH).fillMaxHeight().background(Phi.BgBase))
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
                    Ruler(duration, Modifier.weight(1f).fillMaxHeight())
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(rows, key = { it.id }) { row ->
                        TrackLine(
                            row = row,
                            duration = duration,
                            active = row.id == selected,
                            onClick = { onSelect(if (row.id == selected) null else row.id) },
                        )
                    }
                }
            }
        }

        // 选中一条轨之后，下面这条带子编辑它的起止时间
        selected?.let { id -> SelectionBar(draft, id, duration, onApply) }
    }
}

private val TRACK_LABEL_WIDTH = 196.dp

/** 一行轨道：左边名字、右边片段块。左右两半在同一行里画，滚动因此永远同步。 */
@Composable
private fun TrackLine(row: TrackRow, duration: Double, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(26.dp)
            .background(if (active) Phi.BgLayer2 else Color.Transparent)
            .clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.width(TRACK_LABEL_WIDTH).fillMaxHeight().padding(start = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(2.dp).height(12.dp)
                    .background(if (active) Phi.Accent else Color.Transparent),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                row.label, color = if (active) Phi.Text else Phi.TextTertiary,
                fontSize = 10.sp, modifier = Modifier.width(52.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                row.detail, color = Phi.TextCaption, fontSize = 9.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val widthDp = maxWidth.value
            if (row.length > 0) {
                val total = max(duration, 1.0)
                val startFrac = (row.start / total).coerceIn(0.0, 1.0).toFloat()
                val lenFrac = (row.length / total).coerceIn(0.02, (1f - startFrac).toDouble()).toFloat()
                Box(
                    Modifier
                        .offset(x = (widthDp * startFrac).dp)
                        .width((widthDp * lenFrac).dp)
                        .height(18.dp)
                        .background(if (active) Phi.AccentStrong else Phi.BgLayer3, RectangleShape)
                        .border(1.dp, if (active) Phi.Accent else Phi.Border3, RectangleShape)
                        .clickable { onClick() },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        row.label, color = if (active) Phi.Text else Phi.TextSecondary,
                        fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 5.dp),
                    )
                }
            }
        }
    }
}

/** 刻度尺：按总长挑一个整数秒的步长，画竖线 + 秒数标签。 */
@Composable
private fun Ruler(duration: Double, modifier: Modifier = Modifier) {
    val total = max(duration, 1.0)
    Box(modifier.background(Phi.BgBase)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val step = pickStep(total, maxWidth.value)
            val lineColor = Phi.Border3
            Canvas(Modifier.fillMaxSize()) {
                var t = 0.0
                while (t <= total + 0.001) {
                    val x = (t / total).toFloat() * size.width
                    drawLine(
                        color = lineColor,
                        start = androidx.compose.ui.geometry.Offset(x, size.height * 0.45f),
                        end = androidx.compose.ui.geometry.Offset(x, size.height),
                        strokeWidth = 1f,
                    )
                    t += step
                }
            }
            // 只有两个端点标数字，密度够、也不会在小屏上糊成一条
            Text("0s", color = Phi.TextDimmed, fontSize = 8.sp, modifier = Modifier.padding(start = 2.dp))
            Text(
                formatSeconds(total), color = Phi.TextDimmed, fontSize = 8.sp,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 2.dp),
            )
            // widthPx 只是为了强制一次测量，避免空 Box 时约束是 Infinity
            if (widthPx < 0f) Unit
        }
    }
}

/** 刻度步长：按总长挑一个「大约 8 格」的整数秒，避免短曲子刻度糊成一片。 */
private fun pickStep(total: Double, widthDp: Float): Double {
    val target = total / max(widthDp / 60f, 1f)
    return when {
        target <= 1 -> 1.0
        target <= 2 -> 2.0
        target <= 5 -> 5.0
        target <= 10 -> 10.0
        target <= 30 -> 30.0
        else -> 60.0
    }
}

/**
 * 选中轨道的起止时间编辑带。
 *
 * 桌面端是直接拖片段的两端；电视/手机上拖拽精度太差，这里改成两个数字框 —— 改完立刻
 * 落到草稿里，时间轴上的块同步跟着变。
 */
@Composable
private fun SelectionBar(
    draft: EditorDraft,
    trackId: String,
    duration: Double,
    onApply: (EditorDraft) -> Unit,
) {
    val lane = draft.lane(trackId)
    val mainKind = draft.mainKindOf(trackId)
    Row(
        Modifier.fillMaxWidth().height(34.dp).background(Phi.BgLayer2).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            lane?.name ?: "主轨道", color = Phi.Text, fontSize = 10.sp,
            modifier = Modifier.width(70.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )

        if (lane == null) {
            Text("长度跟着音乐走（${formatSeconds(duration)}）", color = Phi.TextCaption, fontSize = 9.sp)
            Spacer(Modifier.weight(1f))
            if (mainKind != null && draft.onTrack(mainKind) != null) {
                DprButton("清空这条轨", {
                    onApply(draft.setMainTrack(mainKind, null))
                })
            }
        } else {
            SmallNumber("起点", lane.start) { onApply(draft.replaceLane(lane.copy(start = it))) }
            SmallNumber("长度", lane.length) { onApply(draft.replaceLane(lane.copy(length = it))) }
            Spacer(Modifier.weight(1f))
            DprButton("删除轨", {
                onApply(draft.removeLane(lane.id))
            })
        }
    }
}

@Composable
private fun SmallNumber(label: String, value: Double, onChange: (Double) -> Unit) {
    var text by remember(value) { mutableStateOf(trimNumber(value)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Phi.TextCaption, fontSize = 9.sp)
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier.width(58.dp).height(22.dp).background(Phi.Input, RectangleShape)
                .border(1.dp, Phi.Border3, RectangleShape).padding(horizontal = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = text,
                onValueChange = { raw ->
                    text = raw.filter { it.isDigit() || it == '.' || it == '-' }
                    text.toDoubleOrNull()?.let { onChange(max(0.0, it)) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                textStyle = TextStyle(color = Phi.Text, fontSize = 10.sp),
                cursorBrush = SolidColor(Phi.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.width(3.dp))
        Text("s", color = Phi.TextCaption, fontSize = 9.sp)
    }
}

// ─────────────────────────────── 小工具 ───────────────────────────────

/** 秒 → `m:ss`（时间轴标签、总长都按这个显示）。 */
private fun formatSeconds(seconds: Double): String {
    val total = seconds.roundToInt().coerceAtLeast(0)
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/** 3.0 显示成 `3`，3.25 显示成 `3.25` —— 数字框里不要一进来就是一串小数。 */
private fun trimNumber(value: Double): String {
    if (value == value.toLong().toDouble()) return value.toLong().toString()
    return String.format("%.2f", value)
}
