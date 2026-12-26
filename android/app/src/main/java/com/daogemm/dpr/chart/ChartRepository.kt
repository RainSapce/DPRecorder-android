package com.daogemm.dpr.chart

import android.content.Context
import android.net.Uri
import com.daogemm.dpr.engine.NativeEngine
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/** 一份可以被列表展示、被引擎装载的谱面。 */
data class ChartEntry(
    /** 目录或 zip 的绝对路径，直接喂给 `NativeEngine.loadChart`。 */
    val path: String,
    val name: String,
    val charter: String,
    val difficulty: String,
    val level: String,
    /** 曲绘的绝对路径（可能不存在）。 */
    val illustrationPath: String?,
    val isZip: Boolean,
    /** 引擎判定的谱面格式（probe 的 `format`，小写：rpe / pec / pgr / pbc / rizline）。 */
    val format: String = "",
    /** info 里的曲师 / 画师，加载页底部那两行用。 */
    val composer: String = "",
    val illustrator: String = "",
    /**
     * 谱面音乐文件的绝对路径（可能不存在：散装单文件谱面就没有）。
     * 导出收尾用 ffmpeg 把它混进视频 —— MediaCodec 那条路只出画面。
     */
    val musicPath: String? = null,
    /** 谱面 info 里的音频偏移（秒）。导出时音频起点 = `-offsetSec`。 */
    val offsetSec: Double = 0.0,
    /**
     * info 里的试听区间（秒）。
     *
     * 桌面端「预览」放的就是这一段（`preview.rs`），不是渲染参数里的「预览开始时间」——
     * 后者是给导出短片用的。混用会从错误的位置起播：谱面比那个数字短时，一进去就把
     * 全曲判完，直接弹结算页（1000000 分）。
     */
    val previewStart: Double = 0.0,
    /** 试听结束（秒）；null / 0 表示播到谱面结尾。 */
    val previewEnd: Double? = null,
    /** 谱面包里的谱面 / 音乐 / 曲绘文件名（谱面信息表单里那三格显示用）。 */
    val chartFile: String = "",
    val musicFile: String = "",
    val illustrationFile: String = "",
    /** 难度档位（`AT`）、定数（16）与整串难度文本（`AT Lv.16`）。 */
    val diff: String = "",
    val lvl: Float = 0f,
    /** 严格校验通过后的可用谱面数据：格式版本、判定线数、按键数、时长与警告。 */
    val formatVersion: Int? = null,
    val lines: Int = 0,
    val notes: Int = 0,
    val duration: Double = 0.0,
    val infoFile: String = "",
    val warnings: List<String> = emptyList(),
) {
    /** 列表里按「等级 + 难度名」排，和桌面端选歌页一致。 */
    val sortKey: String get() = level.padStart(4, '0')
}

/**
 * 谱面装载口。
 *
 * 这里**没有「谱面库」**：不再扫目录、不再列清单，界面上也没有一处展示「库里有哪些谱面」。
 * 用户从系统文件选择器（或从别的应用分享过来）挑一个文件，[take] 把它摊到工作目录里、
 * 交给引擎 `probeChart` 读一次信息，返回一个可以直接 `loadChart` 的 [ChartEntry]。
 *
 * 工作目录 `<外部私有目录>/charts/` 留着是有用的：`.pez` 得解开才能被引擎当目录读，
 * 而解开的这份要活过整个播放/导出过程 —— 它就是「这一次选中的谱面」，不是一份可浏览的库。
 */
class ChartRepository(private val context: Context) {

    companion object {
        private const val MAX_ZIP_ENTRIES = 2048
        private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
        private const val MAX_COMPRESS_RATIO = 500
    }

    val root: File
        get() {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            return File(base, "charts").apply { if (!exists()) mkdirs() }
        }

    /** 把显示名收敛成安全单层文件名，杜绝 `.` / `..` / 分隔符造成的越界（R04）。 */
    private fun safeDirName(raw: String): String {
        val stem = raw.substringBeforeLast('.')
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
            .trim()
            .trim('.')
            .take(120)
        return stem.ifBlank { "chart" }
    }

    /** 目标必须是谱面根目录的直接子项，canonical 校验作为纵深防御。 */
    private fun chartDir(name: String): File {
        val rootCanonical = root.canonicalFile
        val target = File(rootCanonical, name)
        if (target.name != name || target.parentFile?.canonicalFile != rootCanonical) {
            error("不合法的谱面名称：$name")
        }
        return target
    }

    /**
     * 把 SAF uri（或分享进来的 uri）变成一份能直接用的谱面。
     *
     * - `.pez` / `.zip` / `.mcz` 这类包：解到 `charts/<名字>/`，单层嵌套会摊平
     * - 散装谱面（`.json` / `.pec`）：拷成 `charts/<名字>`
     *
     * 类型判断交给 [IncomingFile]：分享进来的文件名常常没有扩展名（`content://…/1234567`），
     * 只按名字分岔会误报「不认识的文件类型」。
     *
     * 失败抛异常，`message` 已经是能显示给用户的中文。
     */
    fun take(uri: Uri): ChartEntry {
        val displayName = IncomingFile.displayName(context, uri)
        val base = safeDirName(displayName)
        return when (IncomingFile.kind(context, uri)) {
            IncomingKind.ARCHIVE -> unpack(uri, base)
            IncomingKind.CHART -> copySingle(uri, chartFileName(displayName))
            IncomingKind.MALODY -> error("这是 Malody 谱面，请到「Malody 导入」里打开")
            IncomingKind.UNKNOWN -> error(
                if (displayName.isBlank()) "不认识的文件（读不到文件名，也可能不是谱面）"
                else "不认识的文件类型：$displayName"
            )
        }
    }

    /** 散装谱面的落地文件名：名字丢了就补一个 `.json`，否则引擎那边按单文件读会认不出来。 */
    private fun chartFileName(displayName: String): String {
        val safe = displayName.replace(Regex("""[\\/:*?"<>|]"""), "_")
        return when {
            safe.isBlank() -> "chart_${System.currentTimeMillis()}.json"
            IncomingFile.extOf(safe) in setOf("json", "pec") -> safe
            else -> "$safe.json"
        }
    }

    private fun isSafeZipEntry(name: String): Boolean {
        if (name.isBlank() || name.contains('\u0000') || name.startsWith('/') || name.contains('\\')) return false
        return name.split('/').all { part -> part.isNotEmpty() && part != "." && part != ".." && !part.contains(':') }
    }

    /** 按实际字节数限额复制，杜绝「声明大小不可信」的 ZIP 炸弹。 */
    private fun copyBounded(zip: ZipInputStream, out: File, maxBytes: Long): Long {
        val buf = ByteArray(64 * 1024)
        var written = 0L
        out.outputStream().buffered().use { sink ->
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                written += n
                if (written > maxBytes) error("压缩包解压体积超出上限（上限 ${MAX_TOTAL_BYTES / 1024 / 1024} MiB），疑似压缩炸弹")
                sink.write(buf, 0, n)
            }
        }
        return written
    }

    private fun unpack(uri: Uri, baseName: String): ChartEntry {
        val target = chartDir(baseName.ifBlank { "chart" })
        val staging = chartDir(".staging_${UUID.randomUUID().toString().replace("-", "")}")
        var backup: File? = null
        var committed = false
        try {
            if (!staging.mkdirs()) error("无法创建临时目录 ${staging.name}")
            var wrote = 0
            var totalBytes = 0L
            val stagingPrefix = staging.canonicalPath + File.separator
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        if (!entry.isDirectory && isSafeZipEntry(name)) {
                            if (entry.size > MAX_ENTRY_BYTES) error("压缩包内单个文件过大：${entry.name}")
                            if (entry.size > 0 && entry.compressedSize > 0 && entry.size > 1024 * 1024 &&
                                entry.size.toDouble() / entry.compressedSize > MAX_COMPRESS_RATIO
                            ) {
                                error("压缩包压缩比异常：${entry.name}，疑似压缩炸弹")
                            }
                            wrote++
                            if (wrote > MAX_ZIP_ENTRIES) error("压缩包条目过多（上限 $MAX_ZIP_ENTRIES 个）")
                            val out = File(staging, name)
                            if (!out.canonicalPath.startsWith(stagingPrefix)) error("压缩包包含越界路径：$name")
                            out.parentFile?.mkdirs()
                            totalBytes += copyBounded(zip, out, minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - totalBytes))
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: error("读不到选中的文件")

            if (wrote == 0) error("这个包里是空的")
            if (staging.walkTopDown().any { it.isFile && it.extension.equals("mc", ignoreCase = true) }) {
                error("这是 Malody 谱面，请到「Malody 导入」里打开")
            }
            flattenIfNested(staging)
            // 校验通过后才替换旧目录；失败时旧谱面保持原样，且临时目录一定被清理（R18）。
            try {
                probe(staging)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("谱面校验失败：${e.message ?: "不是有效的谱面"}")
            }
            if (target.exists()) {
                val old = chartDir(".old_${UUID.randomUUID().toString().replace("-", "")}")
                if (!target.renameTo(old)) error("旧谱面正在使用，暂时无法替换；请稍后重试")
                backup = old
            }
            if (!staging.renameTo(target)) {
                backup?.renameTo(target)
                backup = null
                error("无法将校验通过的谱面放到目标目录")
            }
            committed = true
            return probe(target)
        } finally {
            staging.deleteRecursively()
            if (!committed) backup?.deleteRecursively()
        }
    }

    private fun copySingle(uri: Uri, displayName: String): ChartEntry {
        val safe = chartFileName(displayName)
        val target = chartDir(safe)
        val tmp = chartDir(".tmp_${UUID.randomUUID().toString().replace("-", "")}")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().buffered().use { sink ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ENTRY_BYTES) error("谱面文件过大（上限 ${MAX_ENTRY_BYTES / 1024 / 1024} MiB）")
                        sink.write(buf, 0, n)
                    }
                }
            } ?: error("读不到选中的文件")
            if (tmp.length() == 0L) error("这个文件是空的")
            probe(tmp)
            if (target.exists() && !target.delete()) error("旧谱面正在使用，暂时无法替换；请稍后重试")
            if (!tmp.renameTo(target)) error("无法写入谱面文件：${target.name}")
            return probe(target)
        } finally {
            tmp.delete()
        }
    }

    /**
     * 交给引擎严格校验并读出元信息（和游玩时看到的一致），Kotlin 不重复实现 YAML / 谱面解析。
     * 校验不过时抛 [IllegalArgumentException]，message 是引擎给出的具体中文原因。
     */
    fun probe(file: File): ChartEntry {
        val json = NativeEngine.probeChart(file.absolutePath)
        val o = runCatching { JSONObject(json) }.getOrElse { throw IllegalArgumentException("读不出谱面校验结果：$json") }
        if (o.has("error")) throw IllegalArgumentException(o.optString("error").ifBlank { "不是有效的谱面" })
        val info = o.optJSONObject("info") ?: o
        val illustration = info.optString("illustration").takeIf { it.isNotBlank() }
        val music = info.optString("music").takeIf { it.isNotBlank() }
        val warnings = mutableListOf<String>()
        o.optJSONArray("warnings")?.let { arr ->
            for (i in 0 until arr.length()) warnings += arr.optString(i)
        }
        return ChartEntry(
            path = file.absolutePath,
            name = info.optString("name", file.nameWithoutExtension),
            charter = info.optString("charter"),
            difficulty = info.optString("difficulty"),
            level = info.optString("level"),
            illustrationPath = illustration?.let { rel ->
                if (file.isDirectory) File(file, rel).takeIf { it.isFile }?.absolutePath
                else null
            },
            isZip = !file.isDirectory,
            format = o.optString("format", info.optString("format")).lowercase(),
            composer = info.optString("composer"),
            illustrator = info.optString("illustrator"),
            // info 里的路径是相对谱面根目录的；单文件谱面（.json / .pec）旁边就算有同名音频
            // 也不一定对得上，直接不给，导出走无声视频。
            musicPath = music?.let { rel ->
                val root = if (file.isDirectory) file else file.parentFile
                root?.let { File(it, rel).takeIf { f -> f.isFile }?.absolutePath }
            },
            offsetSec = info.optDouble("offset", 0.0).takeIf { it.isFinite() } ?: 0.0,
            // probeChart 的 JSON 是 camelCase（ChartInfo 上标了 rename_all）
            previewStart = info.optDouble("previewStart", 0.0).takeIf { it.isFinite() && it > 0 } ?: 0.0,
            previewEnd = info.optDouble("previewEnd", Double.NaN).takeIf { it.isFinite() && it > 0 },
            chartFile = o.optString("chartFile", info.optString("chart")).orEmpty(),
            musicFile = music.orEmpty(),
            illustrationFile = illustration.orEmpty(),
            diff = info.optString("diff").orEmpty(),
            lvl = info.optDouble("lvl", 0.0).takeIf { it.isFinite() }?.toFloat() ?: 0f,
            formatVersion = o.optTake("formatVersion")?.takeIf { it.isFinite() }?.toInt(),
            lines = o.optInt("lines", 0),
            notes = o.optInt("notes", 0),
            duration = o.optDouble("duration", 0.0).takeIf { it.isFinite() } ?: 0.0,
            infoFile = o.optString("infoFile").orEmpty(),
            warnings = warnings,
        )
    }

    private fun JSONObject.optTake(key: String): Double? =
        if (isNull(key)) null else optDouble(key, Double.NaN).takeIf { it.isFinite() }

    /** 解压后只有一层子目录且里面才有 info.*，就把内容上移一层。 */
    private fun flattenIfNested(dir: File) {
        if (hasInfo(dir)) return
        val children = dir.listFiles()?.filter { it.isDirectory } ?: return
        if (children.size != 1) return
        val inner = children.first()
        if (!hasInfo(inner)) return
        inner.listFiles()?.forEach { child ->
            val dest = File(dir, child.name)
            if (dest.exists()) error("压缩包内存在重名文件：${child.name}")
            if (!child.renameTo(dest)) error("无法整理压缩包目录：${child.name}")
        }
        if (!inner.delete()) error("无法清理嵌套目录：${inner.name}")
    }

    private fun hasInfo(dir: File): Boolean =
        File(dir, "info.yml").isFile || File(dir, "info.json").isFile
}
