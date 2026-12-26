package com.daogemm.dpr.chart

import android.content.Context
import android.net.Uri
import com.daogemm.dpr.engine.NativeEngine
import org.json.JSONObject
import java.io.File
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

    val root: File
        get() {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            return File(base, "charts").apply { if (!exists()) mkdirs() }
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
        val base = displayName
            .substringBeforeLast('.')
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .ifBlank { "chart" }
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

    private fun unpack(uri: Uri, baseName: String): ChartEntry {
        val target = File(root, baseName.ifBlank { "chart" })
        if (target.exists()) target.deleteRecursively()
        if (!target.mkdirs()) error("无法创建目录 ${target.name}")

        var wrote = 0
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    // 防目录穿越：zip 里的 ../ 不能写到 charts/ 外面去。
                    if (!name.contains("..") && !entry.isDirectory) {
                        val out = File(target, name)
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                        wrote++
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } ?: error("读不到选中的文件")

        if (wrote == 0) {
            target.deleteRecursively()
            error("这个包里是空的")
        }
        if (target.walkTopDown().any { it.isFile && it.extension.equals("mc", ignoreCase = true) }) {
            target.deleteRecursively()
            error("这是 Malody 谱面，请到「Malody 导入」里打开")
        }
        flattenIfNested(target)
        return try {
            probe(target)
        } catch (e: IllegalArgumentException) {
            target.deleteRecursively()
            throw e
        }
    }

    private fun copySingle(uri: Uri, displayName: String): ChartEntry {
        val safe = displayName.replace(Regex("""[\\/:*?"<>|]"""), "_")
        val target = File(root, safe)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().buffered().use { input.copyTo(it) }
        } ?: error("读不到选中的文件")
        if (target.length() == 0L) {
            target.delete()
            error("这个文件是空的")
        }
        return try {
            probe(target)
        } catch (e: IllegalArgumentException) {
            target.delete()
            throw e
        }
    }

    /**
     * 交给引擎严格校验并读出元信息（和游玩时看到的一致），Kotlin 不重复实现 YAML / 谱面解析。
     * 校验不过时抛 [IllegalArgumentException]，message 是引擎给出的具体中文原因。
     */
    private fun probe(file: File): ChartEntry {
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
        inner.listFiles()?.forEach { it.renameTo(File(dir, it.name)) }
        inner.delete()
    }

    private fun hasInfo(dir: File): Boolean =
        File(dir, "info.yml").isFile || File(dir, "info.json").isFile
}
