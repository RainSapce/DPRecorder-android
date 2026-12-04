package com.daogemm.dpr.chart

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.util.zip.ZipInputStream

/**
 * 一个 uri 背后文件的真实身份。
 *
 * **为什么不能只看扩展名**：从别的应用「分享 / 用 DPR 打开」进来的 `content://`，provider
 * 经常不给 `DISPLAY_NAME`，路径末段只剩一串数字 id（微信就是 `.../1234567`）。这时扩展名是
 * 空的，按扩展名分支就会掉进「不认识的文件类型」—— 而文件本身明明是个正常的 `.pez`。
 *
 * 所以扩展名认不出来时，改成看两样更靠得住的东西：MIME（分享时通常带着），以及文件头
 * 那几个字节（zip 的 `PK\x03\x04`、PGR 谱面的 `judgeLineList`、Malody 的 `meta`/`note`）。
 */
enum class IncomingKind {
    /** zip 包：`.pez` / `.zip` / `.mcz` / `.pezp` */
    ARCHIVE,

    /** 散装 PGR 谱面：`.json` / `.pec` */
    CHART,

    /** 单张 Malody 谱面：`.mc`（一行压紧的 JSON） */
    MALODY,

    /** 既不是包也不是认识的谱面。 */
    UNKNOWN,
}

object IncomingFile {

    private val ARCHIVE_EXT = setOf("pez", "zip", "mcz", "pezp")
    private val CHART_EXT = setOf("json", "pec")
    private val MALODY_EXT = setOf("mc")

    /** 判类型只读文件头这么多字节，够认出 `judgeLineList` / `meta` 就行。 */
    private const val HEAD_BYTES = 8192

    /** 包里找标记时最多翻这么多项：`.pez` 的 `info.yml` 一般在最前面。 */
    private const val MAX_ENTRIES = 400

    fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    /**
     * 显示名：provider 的 `DISPLAY_NAME` → uri 末段（**带点才算名字**）→ 空串。
     *
     * 末段不带点的一律丢掉：`content://…/1234567` 那种 id 当文件名用，只会让后面的
     * 扩展名判断继续错下去，不如老实地承认「没有名字」。
     */
    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val name = cursor.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
        }
        val segment = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return if (segment.contains('.')) segment else ""
    }

    /** 按扩展名 → MIME → 文件头，三级往下认。 */
    fun kind(context: Context, uri: Uri): IncomingKind {
        val name = displayName(context, uri)
        when (extOf(name)) {
            in ARCHIVE_EXT -> return IncomingKind.ARCHIVE
            in CHART_EXT -> return IncomingKind.CHART
            in MALODY_EXT -> return IncomingKind.MALODY
            // 没有扩展名、或者是个不相干的（`.txt` / `.bin`）：继续往下看内容，
            // 改过名的谱面也要能认出来
            else -> Unit
        }

        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
        if (mime.contains("zip")) return IncomingKind.ARCHIVE

        val head = headOf(context, uri) ?: return IncomingKind.UNKNOWN
        if (isZip(head)) return IncomingKind.ARCHIVE

        val text = String(head, Charsets.UTF_8)
        return when {
            // PGR / PEC 的谱面都带 formatVersion；judgeLineList 是最稳的那一个
            text.contains("\"judgeLineList\"") || text.contains("\"formatVersion\"") -> IncomingKind.CHART
            // Malody 的 .mc 是 {"meta":{…},"time":[…],"note":[…]}
            text.contains("\"meta\"") && text.contains("\"note\"") -> IncomingKind.MALODY
            else -> IncomingKind.UNKNOWN
        }
    }

    /**
     * 这份分享该不该送去「Malody 导入」。
     *
     * `.mcz` 也是 zip（和 `.pez` 同一个扩展名分支），只能进包里看：有 `.mc` 就是 Malody
     * 曲包，有 `info.yml` / `info.json` 就是 PGR 谱面包。
     */
    fun isMalody(context: Context, uri: Uri): Boolean {
        when (extOf(displayName(context, uri))) {
            "mc", "mcz" -> return true
            in CHART_EXT -> return false
        }
        return when (kind(context, uri)) {
            IncomingKind.MALODY -> true
            IncomingKind.ARCHIVE -> archiveHasMalodyChart(context, uri)
            else -> false
        }
    }

    /**
     * Malody 输入落到缓存时用的文件名。
     *
     * 原生那边靠扩展名分岔（`.mc` 按「旁边还有别的难度」打开，其余按包打开），
     * 所以名字丢了的分享必须补一个 —— 按内容补，别瞎猜。
     */
    fun malodyName(context: Context, uri: Uri): String {
        val name = displayName(context, uri)
        val ext = extOf(name)
        if (ext == "mc" || ext == "mcz") return name
        val stem = name.substringBeforeLast('.').ifBlank { "malody_${System.currentTimeMillis()}" }
        val realExt = if (kind(context, uri) == IncomingKind.ARCHIVE) "mcz" else "mc"
        return "$stem.$realExt"
    }

    // ─────────────────────────── 内部 ───────────────────────────

    private fun isZip(head: ByteArray): Boolean =
        head.size >= 4 &&
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            (head[2] == 0x03.toByte() || head[2] == 0x05.toByte())

    private fun headOf(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(HEAD_BYTES)
            var filled = 0
            while (filled < buffer.size) {
                val read = input.read(buffer, filled, buffer.size - filled)
                if (read <= 0) break
                filled += read
            }
            buffer.copyOf(filled)
        }
    }.getOrNull()

    /** 包里有没有 `.mc`（有 `info.*` 就立刻判否，`.pez` 的第一个条目通常就是它）。 */
    private fun archiveHasMalodyChart(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            // 两个 use 套在一起，`return@use` 会撞名，给内层一个显式标签
            ZipInputStream(input.buffered()).use entries@{ zip ->
                var entry = zip.nextEntry
                var seen = 0
                while (entry != null && seen < MAX_ENTRIES) {
                    val name = entry.name.lowercase()
                    if (name.endsWith("info.yml") || name.endsWith("info.json") || name.endsWith("info.txt")) {
                        return@entries false
                    }
                    if (!entry.isDirectory && name.endsWith(".mc")) return@entries true
                    seen++
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
                false
            }
        } ?: false
    }.getOrDefault(false)
}
