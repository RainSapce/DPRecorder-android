package com.daogemm.dpr.chart

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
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
) {
    /** 列表里按「等级 + 难度名」排，和桌面端选歌页一致。 */
    val sortKey: String get() = level.padStart(4, '0')
}

/**
 * 谱面仓库。
 *
 * 目录约定（与桌面端 `data/charts` 同构）：`<外部私有目录>/charts/<谱面目录或 zip>`。
 * 每个子目录里是 `info.yml` / `info.json` + 谱面 + 音乐 + 曲绘。
 *
 * 元信息一律交给 Rust 的 `probeChart` 解析 —— 那是引擎自己的 `load_info`，
 * 与游玩时看到的完全一致；Kotlin 这边不重复实现 YAML 解析。
 */
class ChartRepository(private val context: Context) {

    val root: File
        get() {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            return File(base, "charts").apply { if (!exists()) mkdirs() }
        }

    /** 扫描全部谱面。解析失败的条目直接跳过（半个谱面放进列表只会让用户点了报错）。 */
    fun scan(): List<ChartEntry> {
        val dir = root
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { it.isDirectory || it.name.endsWith(".zip", ignoreCase = true) || it.name.endsWith(".pez", ignoreCase = true) }
            .mapNotNull { runCatching { probe(it) }.getOrNull() }
            .sortedWith(compareBy({ it.sortKey }, { it.name }))
    }

    private fun probe(file: File): ChartEntry? {
        val json = NativeEngine.probeChart(file.absolutePath)
        val o = JSONObject(json)
        if (o.has("error")) return null
        val illustration = o.optString("illustration").takeIf { it.isNotBlank() }
        return ChartEntry(
            path = file.absolutePath,
            name = o.optString("name", file.nameWithoutExtension),
            charter = o.optString("charter"),
            difficulty = o.optString("difficulty"),
            level = o.optString("level"),
            illustrationPath = illustration?.let { rel ->
                if (file.isDirectory) File(file, rel).takeIf { it.isFile }?.absolutePath
                else null
            },
            isZip = !file.isDirectory,
        )
    }

    /**
     * 把 SAF 选中的文件导入成一份谱面。
     *
     * zip / pez 会解压到 `charts/<名字>/`；解压后如果 `info.yml` 还在下一层目录里，
     * 就把那一层的内容上移 —— 不少资源包打包时多套了一层文件夹，引擎只认根目录。
     */
    fun importZip(uri: Uri): Result<ChartEntry> = runCatching {
        val displayName = queryDisplayName(uri) ?: "import_${System.currentTimeMillis()}"
        val baseName = displayName.substringBeforeLast('.').replace(Regex("""[\\/:*?"<>|]"""), "_")
        val target = File(root, baseName)
        if (target.exists()) target.deleteRecursively()
        if (!target.mkdirs()) error("无法创建目录 $target")

        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    // 防目录穿越：zip 里的 ../ 不能写到 charts/ 外面去。
                    if (!name.contains("..")) {
                        val out = File(target, name)
                        if (entry.isDirectory) {
                            out.mkdirs()
                        } else {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { zip.copyTo(it) }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } ?: error("读不到选中文件")

        flattenIfNested(target)
        probe(target) ?: error("这份资源包里没有 info.yml / info.json")
    }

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

    fun delete(entry: ChartEntry): Boolean {
        val f = File(entry.path)
        return if (f.isDirectory) f.deleteRecursively() else f.delete()
    }

    private fun queryDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        }
        return null
    }

    /** 从曲绘图里读缩略图；失败返回 null，界面画占位块。 */
    fun loadIllustration(entry: ChartEntry, maxSize: Int = 512): android.graphics.Bitmap? {
        val path = entry.illustrationPath ?: return null
        return runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while (opts.outWidth / sample > maxSize || opts.outHeight / sample > maxSize) sample *= 2
            android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }
}
