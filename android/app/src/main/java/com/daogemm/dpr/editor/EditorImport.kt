package com.daogemm.dpr.editor

import android.content.Context
import android.net.Uri
import com.daogemm.dpr.chart.IncomingFile
import com.daogemm.dpr.chart.IncomingKind
import com.daogemm.dpr.engine.NativeEngine
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 一次「把谱面包拖进来」的结果：谱面本体，加上从包里顺出来的音乐 / 曲绘 / 谱面信息。
 *
 * 桌面端是 `tauri://drag-drop` 拿到一个目录或 `.pez`，`parse_chart` 读出信息再填进草稿。
 * Android 没有拖放，也没有「目录」这种能被 SAF 选中的东西 —— 所以这里的等价物是：
 * 选一个 `.pez`/`.zip`（或散装 json/pec）→ 解压成目录 → 交给引擎 `probeChart` 读信息。
 * 用户看到的效果和桌面拖进来一样：草稿建好，三条主轨已经挂上，信息也填了。
 */
data class ImportedChart(
    val chart: DraftMedia,
    val music: DraftMedia? = null,
    val cover: DraftMedia? = null,
    val info: DraftInfo = DraftInfo(),
)

/**
 * 谱面包导入。
 *
 * 解压目标在**草稿自己的素材目录**里（`dpe/editor/media/<草稿 id>/`），不往 `charts/`
 * 里塞 —— 编辑窗口改的就是这份副本，和谱面库互不影响。
 */
object EditorImport {

    private val AUDIO = setOf("mp3", "ogg", "wav", "flac", "m4a", "aac")
    private val IMAGE = setOf("png", "jpg", "jpeg", "webp", "bmp")
    private val CHART = setOf("json", "pec", "yml", "yaml")
    private const val MAX_ZIP_ENTRIES = 2048
    private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    private const val MAX_COMPRESS_RATIO = 500

    /** 能直接当谱面用的散装文件：`yml` 是资源包的信息文件，不在其中。 */
    private val DIRECT_CHART = setOf("json", "pec")

    /**
     * 从 SAF 选中项导入。不是谱面就抛 [IllegalArgumentException]，`message` 可直接显示。
     */
    fun fromUri(context: Context, uri: Uri, mediaDir: File): ImportedChart {
        // 扩展名靠不住：分享进来的 `content://` 常常连文件名都没有，类型交给 IncomingFile
        // 按 MIME 和文件头认。只有「认出来是包」才走解压，别的都当散装谱面试一次。
        val display = IncomingFile.displayName(context, uri)
        mediaDir.mkdirs()
        return when (IncomingFile.kind(context, uri)) {
            IncomingKind.ARCHIVE -> unpack(context, uri, mediaDir, display)
            IncomingKind.MALODY -> throw IllegalArgumentException("这是 Malody 谱面，请到「Malody 导入」里转换")
            else -> single(context, uri, mediaDir, display)
        }
    }

    // ─────────────────────────── 压缩包 ───────────────────────────

    private fun unpack(context: Context, uri: Uri, mediaDir: File, display: String): ImportedChart {
        val base = sanitize(display.substringBeforeLast('.').ifBlank { "chart" })
        val target = uniqueDir(mediaDir, base)
        if (!target.mkdirs()) throw IllegalArgumentException("无法创建目录 ${target.name}")

        try {
            var wrote = 0
            var totalBytes = 0L
            val prefix = target.canonicalPath + File.separator
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        // 防目录穿越与 ZIP 炸弹（条目数 / 单条目 / 总量 / 压缩比）。
                        if (!entry.isDirectory && safeZipEntry(name)) {
                            if (entry.size > MAX_ENTRY_BYTES) throw IllegalArgumentException("压缩包内单个文件过大：${entry.name}")
                            if (entry.size > 0 && entry.compressedSize > 0 && entry.size > 1024 * 1024 &&
                                entry.size.toDouble() / entry.compressedSize > MAX_COMPRESS_RATIO
                            ) {
                                throw IllegalArgumentException("压缩包压缩比异常：${entry.name}，疑似压缩炸弹")
                            }
                            wrote++
                            if (wrote > MAX_ZIP_ENTRIES) throw IllegalArgumentException("压缩包条目过多（上限 $MAX_ZIP_ENTRIES 个）")
                            val out = File(target, name)
                            if (!out.canonicalPath.startsWith(prefix)) throw IllegalArgumentException("压缩包包含越界路径：$name")
                            out.parentFile?.mkdirs()
                            val buf = ByteArray(64 * 1024)
                            var written = 0L
                            val limit = minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - totalBytes)
                            out.outputStream().buffered().use { sink ->
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n < 0) break
                                    written += n
                                    if (written > limit) throw IllegalArgumentException("压缩包解压体积超出上限（上限 ${MAX_TOTAL_BYTES / 1024 / 1024} MiB），疑似压缩炸弹")
                                    sink.write(buf, 0, n)
                                }
                            }
                            totalBytes += written
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: throw IllegalArgumentException("读不到选中的文件")

            if (wrote == 0) throw IllegalArgumentException("这个包里是空的")
            flattenIfNested(target)

            // 严格校验：不是谱面包 / 信息或谱面文件坏了 / 没有按键都明确拒绝，别在素材库里留垃圾
            val info = readInfo(target, target.name)

        val media = DraftMedia(path = target.absolutePath, name = target.name, kind = KIND_CHART)
        return ImportedChart(
            chart = media,
            music = pickAudio(target)?.let { DraftMedia(it.absolutePath, it.name, KIND_MUSIC) },
            cover = pickCover(target)?.let { DraftMedia(it.absolutePath, it.name, KIND_COVER) },
            info = info,
        )
        } catch (e: Exception) {
            // 任何失败路径（ZIP 损坏、写满、校验不过）都不留半成品目录（R18）。
            target.deleteRecursively()
            throw e
        }
    }

    private fun safeZipEntry(name: String): Boolean {
        if (name.isBlank() || name.contains('\u0000') || name.startsWith('/') || name.contains('\\')) return false
        return name.split('/').all { part -> part.isNotEmpty() && part != "." && part != ".." && !part.contains(':') }
    }

    /** 解压后只有一层子目录、且谱面在那一层里，就把内容上移一层（资源包常见多套一层）。 */
    private fun flattenIfNested(dir: File) {
        if (findChartFile(dir) != null) return
        val children = dir.listFiles()?.filter { it.isDirectory } ?: return
        if (children.size != 1) return
        val inner = children.first()
        if (findChartFile(inner) == null) return
        inner.listFiles()?.forEach { child ->
            val dest = File(dir, child.name)
            if (dest.exists()) throw IllegalArgumentException("压缩包内存在重名文件：${child.name}")
            if (!child.renameTo(dest)) throw IllegalArgumentException("无法整理压缩包目录：${child.name}")
        }
        if (!inner.delete()) throw IllegalArgumentException("无法清理嵌套目录：${inner.name}")
    }

    // ─────────────────────────── 单个文件 ───────────────────────────

    private fun single(context: Context, uri: Uri, mediaDir: File, display: String): ImportedChart {
        // 名字里带扩展名时先按扩展名挡一道（音乐、图片之类明显不是谱面的，直接说清楚）；
        // 名字丢了就相信 IncomingFile 按内容认出来的结果。
        val classified = classifyMedia(display)
        if (classified != null && classified != KIND_CHART) {
            throw IllegalArgumentException("这不是谱面：${display.ifBlank { "（无文件名）" }}")
        }

        val ext = IncomingFile.extOf(display)
        // 散装谱面只有 json / pec 能直接当谱面用；yml 是资源包的信息文件，不认
        if (ext.isNotEmpty() && ext !in DIRECT_CHART) {
            throw IllegalArgumentException("请选 .pez / .zip 谱面包，或 .json / .pec 谱面")
        }

        val name = if (ext in DIRECT_CHART) display else "chart_${System.currentTimeMillis()}.json"
        val target = uniqueFile(mediaDir, sanitize(name))
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().buffered().use { sink ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ENTRY_BYTES) throw IllegalArgumentException("谱面文件过大（上限 ${MAX_ENTRY_BYTES / 1024 / 1024} MiB）")
                        sink.write(buf, 0, n)
                    }
                }
            } ?: throw IllegalArgumentException("读不到选中的文件")
            if (target.length() == 0L) {
                throw IllegalArgumentException("这个文件是空的：${display.ifBlank { target.name }}")
            }
            readInfo(target, target.name)
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        return ImportedChart(chart = DraftMedia(target.absolutePath, target.name, KIND_CHART))
    }

    // ─────────────────────────── 识别 ───────────────────────────

    /** 目录里第一个像谱面的文件（按大小排，谱面通常比 info 大得多，避免抓到 yml）。 */
    private fun findChartFile(dir: File): File? =
        dir.walkTopDown()
            .filter { it.isFile && !it.name.startsWith(".") }
            .filter { it.extension.lowercase() in CHART }
            .filter { it.extension.lowercase() != "yml" && it.extension.lowercase() != "yaml" }
            .maxByOrNull { it.length() }

    private fun pickAudio(dir: File): File? =
        dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in AUDIO }.maxByOrNull { it.length() }

    /** 曲绘优先挑名字里带 bg / illustration / jacket 的，否则退到最大的那张图。 */
    private fun pickCover(dir: File): File? {
        val images = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in IMAGE }.toList()
        if (images.isEmpty()) return null
        val named = images.firstOrNull { f ->
            val n = f.nameWithoutExtension.lowercase()
            n.contains("bg") || n.contains("illustration") || n.contains("jacket") || n.contains("cover")
        }
        return named ?: images.maxByOrNull { it.length() }
    }

    /**
     * 用引擎的 `probeChart` 严格校验并读信息 —— 和游玩时看到的完全一致，Kotlin 这边不重复实现 YAML 解析。
     * 校验不过直接抛 [IllegalArgumentException]，message 是具体中文原因，绝不把任意文件当谱面导入。
     */
    private fun readInfo(dir: File, fallbackName: String): DraftInfo {
        val json = runCatching { NativeEngine.probeChart(dir.absolutePath) }
            .getOrElse { throw IllegalArgumentException("读不出谱面校验结果：${it.message.orEmpty()}") }
        val o = runCatching { JSONObject(json) }
            .getOrElse { throw IllegalArgumentException("读不出谱面校验结果：$json") }
        if (o.has("error")) throw IllegalArgumentException(o.optString("error").ifBlank { "不是有效的谱面" })
        val info = o.optJSONObject("info") ?: o
        val diff = info.optString("difficulty").trim()
        val level = info.optString("level").trim()
        // 草稿里的难度写成一整串（`IN Lv.15`），引擎导出时按这串拆标签和定数
        val difficulty = when {
            diff.isBlank() -> level
            level.isBlank() -> diff
            level.startsWith("Lv", ignoreCase = true) -> "$diff $level"
            else -> "$diff Lv.$level"
        }
        return DraftInfo(
            name = info.optString("name").ifBlank { fallbackName },
            difficulty = difficulty,
            charter = info.optString("charter"),
            composer = info.optString("composer"),
        )
    }

    // ─────────────────────────── 小工具 ───────────────────────────

    private fun sanitize(name: String): String =
        name.map { if (it in "\\/:*?\"<>|\u0000-\u001f") '_' else it }
            .joinToString("").trim().trim('.').take(120).ifBlank { "chart" }

    private fun uniqueDir(dir: File, name: String): File {
        var target = File(dir, name)
        var index = 2
        while (target.exists()) {
            target = File(dir, "$name ($index)")
            index++
        }
        return target
    }

    private fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var index = 2
        while (file.exists()) {
            file = File(dir, if (ext.isEmpty()) "$base ($index)" else "$base ($index).$ext")
            index++
        }
        return file
    }
}
