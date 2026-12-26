package com.daogemm.dpr.editor

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 一份草稿里的一项素材：只记原文件的绝对路径，不复制、不改动那些文件。
 *
 * 对应桌面端 `drafts.rs::DraftMedia`。原文件被挪走或删掉时草稿本身不会坏 —— `path` 照样留着，
 * 界面按「文件不在」显示，用户把文件放回去就还能用。
 */
data class DraftMedia(
    val path: String,
    val name: String,
    /** [KIND_CHART] / [KIND_MUSIC] / [KIND_COVER] / [KIND_LYRIC]。 */
    val kind: String,
    val folder: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("path", path)
        put("name", name)
        put("kind", kind)
        if (folder != null) put("folder", folder) else put("folder", JSONObject.NULL)
    }

    companion object {
        fun from(o: JSONObject): DraftMedia = DraftMedia(
            path = o.optString("path"),
            name = o.optString("name"),
            kind = o.optString("kind"),
            folder = o.optString("folder").takeIf { it.isNotBlank() },
        )
    }
}

/** 素材库里的一个文件夹，可以套文件夹。 */
data class DraftFolder(val id: String, val name: String, val parent: String? = null) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        if (parent != null) put("parent", parent) else put("parent", JSONObject.NULL)
    }

    companion object {
        fun from(o: JSONObject) = DraftFolder(
            id = o.optString("id"),
            name = o.optString("name"),
            parent = o.optString("parent").takeIf { it.isNotBlank() },
        )
    }
}

/** 草稿自己填的谱面信息。谱面里自带的那份只当兜底，草稿填了就以草稿为准。 */
data class DraftInfo(
    val name: String = "",
    /** 形如 `IN Lv.15`（引擎会从中拆出难度标签与定数）。 */
    val difficulty: String = "",
    val charter: String = "",
    val composer: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("difficulty", difficulty)
        put("charter", charter)
        put("composer", composer)
    }

    companion object {
        fun from(o: JSONObject) = DraftInfo(
            name = o.optString("name"),
            difficulty = o.optString("difficulty"),
            charter = o.optString("charter"),
            composer = o.optString("composer"),
        )
    }
}

/**
 * 自己加上去的一条轨道上的一个片段。
 *
 * 桌面端（`drafts.rs::DraftClip`）上特效轨的片段还带一份 `effect`（文字噪域参数）。Android
 * 这一版只做「时间区间」那部分，`effect` 原样留在 JSON 里不被清掉 —— 草稿在两端之间来回搬
 * 不会丢数据，等这边的特效轨补上了再解析它。
 */
data class DraftClip(
    val id: String,
    /** 片段起点（秒）。 */
    val start: Double = 0.0,
    /** 片段长度（秒）。 */
    val length: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("start", start)
        put("length", length)
    }

    companion object {
        fun from(o: JSONObject) = DraftClip(
            id = o.optString("id"),
            start = o.optDouble("start", 0.0),
            length = o.optDouble("length", 0.0),
        )
    }
}

/**
 * 自己加上去的一条轨道（图片 / 文字 / 音频 / 特效）。
 *
 * 三条主轨（音乐 / 谱面 / 曲绘）不在这里 —— 它们是 [EditorDraft.music] 这些字段本身，
 * 长度跟着音乐走。这里的轨道由 `start` + `length` 自己定，所以能比音乐还长。
 */
data class DraftLane(
    val id: String,
    val name: String = "",
    val media: DraftMedia? = null,
    val start: Double = 0.0,
    val length: Double = 0.0,
    /** [LANE_IMAGE] / [LANE_TEXT] / [LANE_AUDIO] / [LANE_EFFECT]。 */
    val kind: String = LANE_IMAGE,
    val text: String = "",
    val clips: List<DraftClip> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("media", media?.toJson() ?: JSONObject.NULL)
        put("start", start)
        put("length", length)
        put("kind", kind)
        put("text", text)
        put("clips", JSONArray().apply { clips.forEach { put(it.toJson()) } })
    }

    companion object {
        fun from(o: JSONObject) = DraftLane(
            id = o.optString("id"),
            name = o.optString("name"),
            media = o.optJSONObject("media")?.let { DraftMedia.from(it) }?.takeIf { it.path.isNotBlank() },
            start = o.optDouble("start", 0.0),
            length = o.optDouble("length", 0.0),
            kind = o.optString("kind").takeIf { it.isNotBlank() } ?: LANE_IMAGE,
            text = o.optString("text"),
            clips = o.optJSONArray("clips")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DraftClip::from) }
            } ?: emptyList(),
        )
    }
}

/** 主轨道的 id（时间轴上排在前面的那三条，长度跟音乐走）。 */
const val TRACK_MUSIC = "music"
const val TRACK_CHART = "chart"
const val TRACK_COVER = "cover"

const val LANE_IMAGE = "image"
const val LANE_TEXT = "text"
const val LANE_AUDIO = "audio"
const val LANE_EFFECT = "effect"

/**
 * 编辑窗口的「草稿」：剪映那样的一个个项目。
 *
 * 一个草稿 = `<外部私有目录>/dpe/editor/drafts/<id>/draft.json`。与桌面端
 * `drafts.rs::EditorDraft` 是同一份结构 —— 只记素材的原文件路径，素材本身不复制。
 */
data class EditorDraft(
    val id: String,
    val name: String = "",
    /** Unix 毫秒。 */
    val created: Long = 0,
    val updated: Long = 0,
    val info: DraftInfo = DraftInfo(),
    val chart: DraftMedia? = null,
    val music: DraftMedia? = null,
    val cover: DraftMedia? = null,
    val media: List<DraftMedia> = emptyList(),
    val folders: List<DraftFolder> = emptyList(),
    /** 自己加上去的轨道（图片 / 文字 / 音频 / 特效）。 */
    val lanes: List<DraftLane> = emptyList(),
    /** 目录绝对路径，只给界面显示用，不进 draft.json。 */
    val dir: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("created", created)
        put("updated", updated)
        put("info", info.toJson())
        put("chart", chart?.toJson() ?: JSONObject.NULL)
        put("music", music?.toJson() ?: JSONObject.NULL)
        put("cover", cover?.toJson() ?: JSONObject.NULL)
        put("media", JSONArray().apply { media.forEach { put(it.toJson()) } })
        put("folders", JSONArray().apply { folders.forEach { put(it.toJson()) } })
        put("lanes", JSONArray().apply { lanes.forEach { put(it.toJson()) } })
    }

    /** 把某一项素材放到它对应的轨道上（按 `kind` 分派），同时挂进素材库。 */
    fun withMedia(m: DraftMedia): EditorDraft {
        val next = when (m.kind) {
            KIND_CHART -> copy(chart = m)
            KIND_MUSIC -> copy(music = m)
            KIND_COVER -> copy(cover = m)
            else -> this
        }
        val library = if (media.any { it.path == m.path }) media else media + m
        return next.copy(media = library)
    }

    /** 某一类素材在草稿里已经挂上轨道的那一份（没有就是 null）。 */
    fun onTrack(kind: String): DraftMedia? = when (kind) {
        KIND_CHART -> chart
        KIND_MUSIC -> music
        KIND_COVER -> cover
        else -> null
    }

    /** 把主轨道（音乐 / 谱面 / 曲绘）换成另一份素材；传 null 就是清空这条轨。 */
    fun setMainTrack(kind: String, m: DraftMedia?): EditorDraft = when (kind) {
        KIND_MUSIC -> copy(music = m)
        KIND_CHART -> copy(chart = m)
        KIND_COVER -> copy(cover = m)
        else -> this
    }

    /** 主轨道（音乐 / 谱面 / 曲绘）对应的素材类型；自定义轨返回 null。 */
    fun mainKindOf(trackId: String): String? = when (trackId) {
        TRACK_MUSIC -> KIND_MUSIC
        TRACK_CHART -> KIND_CHART
        TRACK_COVER -> KIND_COVER
        else -> null
    }

    fun lane(id: String): DraftLane? = lanes.firstOrNull { it.id == id }

    fun replaceLane(next: DraftLane): EditorDraft =
        copy(lanes = lanes.map { if (it.id == next.id) next else it })

    fun removeLane(id: String): EditorDraft = copy(lanes = lanes.filterNot { it.id == id })

    /** 加一条自定义轨。往上加图片/文字，往下加音频 —— 和桌面端两条「＋」按钮一致。 */
    fun addLane(kind: String): EditorDraft {
        val stamp = System.currentTimeMillis().toString(36)
        val label = when (kind) {
            LANE_TEXT -> "文字 ${lanes.count { it.kind == LANE_TEXT } + 1}"
            LANE_AUDIO -> "音频 ${lanes.count { it.kind == LANE_AUDIO } + 1}"
            LANE_EFFECT -> "特效 ${lanes.count { it.kind == LANE_EFFECT } + 1}"
            else -> "轨道 ${lanes.count { it.kind == LANE_IMAGE } + 1}"
        }
        val lane = DraftLane(id = "lane-$stamp-${lanes.size}", name = label, kind = kind, start = 0.0)
        return copy(lanes = lanes + lane)
    }

    /**
     * 素材库里删掉一项。
     *
     * 如果它正挂在某条轨上，那条轨也要一起清空 —— 否则轨道会指向一份已经不存在的素材，
     * 导出时读到空路径。桌面端 `remove_media` 是同一套行为。
     */
    fun forgetMedia(path: String): EditorDraft = copy(
        chart = chart?.takeIf { it.path != path },
        music = music?.takeIf { it.path != path },
        cover = cover?.takeIf { it.path != path },
        media = media.filterNot { it.path == path },
        lanes = lanes.map { lane ->
            if (lane.media?.path == path) lane.copy(media = null) else lane
        },
    )

    companion object {
        fun from(o: JSONObject): EditorDraft {
            fun media(key: String): DraftMedia? =
                o.optJSONObject(key)?.let { DraftMedia.from(it) }?.takeIf { it.path.isNotBlank() }
            return EditorDraft(
                id = o.optString("id"),
                name = o.optString("name"),
                created = o.optLong("created"),
                updated = o.optLong("updated"),
                info = o.optJSONObject("info")?.let { DraftInfo.from(it) } ?: DraftInfo(),
                chart = media("chart"),
                music = media("music"),
                cover = media("cover"),
                media = o.optJSONArray("media")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DraftMedia::from) }
                } ?: emptyList(),
                folders = o.optJSONArray("folders")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DraftFolder::from) }
                } ?: emptyList(),
                lanes = o.optJSONArray("lanes")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DraftLane::from) }
                } ?: emptyList(),
            )
        }
    }
}

const val KIND_CHART = "chart"
const val KIND_MUSIC = "music"
const val KIND_COVER = "cover"
const val KIND_LYRIC = "lyric"

/** 按扩展名判断素材类型（对应桌面端 `drafts.rs::classify`）；不认识的返回 null。 */
fun classifyMedia(path: String): String? {
    val name = path.substringAfterLast('/').lowercase()
    val ext = name.substringAfterLast('.', "")
    // 目录型谱面：Android 侧 SAF 选的是单个文件，这里只看扩展名
    return when (ext) {
        "pez", "zip", "pezp" -> KIND_CHART
        "json", "pec" -> KIND_CHART
        "mp3", "ogg", "wav", "flac", "m4a", "aac" -> KIND_MUSIC
        "png", "jpg", "jpeg", "webp", "bmp", "gif" -> KIND_COVER
        "lrc", "txt" -> KIND_LYRIC
        else -> null
    }
}

/** 显示名取最后一段（URL 编码过的 SAF 路径也能认出来）。 */
fun mediaNameOf(path: String): String =
    android.net.Uri.parse(path).lastPathSegment?.substringAfterLast('/') ?: path.substringAfterLast('/')

/**
 * 草稿仓库：`<外部私有目录>/dpe/editor/drafts/`。
 *
 * 对应桌面端 `drafts.rs` 的读写那一半。Android 上没有「另开一个编辑窗口」这回事，
 * 草稿在这里就是「一个可以打开、继续编辑、导出的项目」。
 */
class DraftRepository(private val baseDir: File) {

    private val draftsDir: File
        get() = File(baseDir, "dpe/editor/drafts").apply { if (!exists()) mkdirs() }

    /** 全部草稿，最近改过的排前面。读坏的草稿直接跳过（一个坏 JSON 不该让列表整个空掉）。 */
    fun list(): List<Pair<EditorDraft, File>> {
        val dirs = draftsDir.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            if (!File(dir, DRAFT_FILE).isFile && !File(dir, "$DRAFT_FILE.bak").isFile) return@mapNotNull null
            runCatching {
                readDraft(dir)?.let { it to dir }
            }.getOrNull()
        }.sortedByDescending { (draft, _) -> draft.updated }
    }

    fun create(name: String? = null): EditorDraft {
        val now = System.currentTimeMillis()
        val id = now.toString(36) + "-" + UUID.randomUUID().toString().take(8)
        val dir = File(draftsDir, id).apply { mkdirs() }
        val draft = EditorDraft(
            id = id,
            name = name?.takeIf { it.isNotBlank() } ?: "草稿 ${list().size + 1}",
            created = now,
            updated = now,
            dir = dir.absolutePath,
        )
        save(draft)
        return draft
    }

    fun save(draft: EditorDraft): EditorDraft {
        val dir = File(draftsDir, draft.id).apply { mkdirs() }
        val saved = draft.copy(updated = System.currentTimeMillis(), dir = dir.absolutePath)
        val target = File(dir, DRAFT_FILE)
        val tmp = File(dir, "$DRAFT_FILE.tmp")
        val backup = File(dir, "$DRAFT_FILE.bak")
        tmp.writeText(saved.toJson().toString(2))
        // 原子替换：先留一份上一版备份，写失败时还能回退，不会留下半截 JSON（R30）。
        if (target.isFile) {
            backup.delete()
            target.renameTo(backup)
        }
        if (!tmp.renameTo(target)) {
            if (backup.isFile) backup.renameTo(target)
            tmp.delete()
            error("保存草稿失败：${dir.name}")
        }
        return saved
    }

    fun load(id: String): EditorDraft? = runCatching { readDraft(File(draftsDir, id)) }.getOrNull()

    private fun readDraft(dir: File): EditorDraft? {
        val candidates = listOf(File(dir, DRAFT_FILE), File(dir, "$DRAFT_FILE.bak"))
        for (file in candidates) {
            if (!file.isFile) continue
            runCatching {
                return EditorDraft.from(JSONObject(file.readText())).copy(dir = dir.absolutePath)
            }
        }
        return null
    }

    fun delete(id: String): Boolean = File(draftsDir, id).deleteRecursively()

    private companion object {
        const val DRAFT_FILE = "draft.json"
    }
}
