package com.daogemm.dpr.editor

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 把一份草稿打成一个 `.pez` 谱面包（对应桌面端 `lib.rs::export_editor_draft`）。
 *
 * 包内容：
 *  - 谱面包里的全部文件（摊在包根，条目名保持原样；目录型谱面按目录走，`.pez`/`.zip` 按条目搬）
 *  - 音乐、曲绘（按原文件名铺在包根）
 *  - `info.txt`：最后写，盖掉谱面包自带的那份
 *
 * 和桌面端的差别只有一个：Android 上没有「另开一个窗口去导」这回事，产物直接落到
 * `<外部私有目录>/dpe/editor/export/<草稿名>.pez`，返回路径给界面显示。
 */
object EditorExport {

    /** info.txt 是逐行 `Key: Value`，换行会注入额外字段并破坏解析，统一压成单行（R33）。 */
    private fun singleLine(s: String): String = s.replace(Regex("""[\r\n\u0000-\u001f]"""), " ").trim()

    /** 生成 `info.txt` 的内容（字段顺序与桌面端一致，引擎按行读）。 */
    fun infoText(draft: EditorDraft, chartName: String?, musicName: String?, coverName: String?): String {
        val info = StringBuilder("#\n")
        info.append("Name: ").append(singleLine(draft.info.name)).append('\n')
        listOf(
            "Level" to draft.info.difficulty,
            "Charter" to draft.info.charter,
            "Composer" to draft.info.composer,
        ).forEach { (key, value) ->
            val clean = singleLine(value)
            if (clean.isNotEmpty()) info.append(key).append(": ").append(clean).append('\n')
        }
        info.append("Chart: ").append(singleLine(chartName ?: FALLBACK_CHART)).append('\n')
        info.append("Music: ").append(singleLine(musicName ?: "")).append('\n')
        if (coverName != null) info.append("Image: ").append(singleLine(coverName)).append('\n')
        return info.toString()
    }

    /**
     * 执行导出。失败时抛 [IllegalStateException]，`message` 已经是能直接显示给用户的中文。
     *
     * @param outDir 产物目录（`.../dpe/editor/export`）
     * @return 生成的 `.pez` 文件
     */
    fun export(draft: EditorDraft, outDir: File): File {
        val title = draft.info.name.trim()
        check(title.isNotEmpty()) { "还没有写曲名，导出不了" }
        val music = draft.music ?: error("还没有放音乐，导出不了")
        val musicFile = File(music.path)
        check(musicFile.isFile) { "音乐文件不在了：${music.path}" }
        val musicName = musicFile.name

        outDir.mkdirs()
        val target = uniqueFile(outDir, sanitizeFileName(title) + ".pez")

        // 先收集谱面包条目：名字相对包根 → 来源（文件 / 原 zip 条目流式读取，不整包驻留内存）。
        val entries = LinkedHashMap<String, EntrySource>()
        var sourceZip: ZipFile? = null
        fun addEntry(name: String, source: EntrySource) {
            check(safeEntryName(name)) { "谱面包内存在非法条目名：$name" }
            entries[name] = source
        }
        val chart = draft.chart
        var chartName: String? = null

        try {
        if (chart != null) {
            val chartFile = File(chart.path)
            when {
                chartFile.isDirectory -> {
                    chartFile.walkTopDown().filter { it.isFile }.forEach { file ->
                        val name = file.relativeTo(chartFile).invariantSeparatorsPath
                        addEntry(name, EntrySource.FromFile(file))
                    }
                }
                chartFile.isFile && isArchive(chartFile.name) -> {
                    val zip = runCatching { ZipFile(chartFile) }
                        .getOrElse { error("读谱面包失败：${chartFile.name}（${it.message}）") }
                    sourceZip = zip
                    zip.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                        addEntry(entry.name.replace('\\', '/'), EntrySource.FromZip(zip, entry))
                    }
                }
                chartFile.isFile -> {
                    // 散装谱面（单个 json / pec）：条目名就是文件名
                    addEntry(chartFile.name, EntrySource.FromFile(chartFile))
                }
            }
        }

        // 谱面条目：优先找轨道上挂的那个文件名，其次找包里第一个像谱面的
        val wanted = chart?.name?.takeIf { it.isNotBlank() } ?: chart?.path?.substringAfterLast('/') ?: ""
        chartName = entries.keys.firstOrNull { wanted.isNotEmpty() && (it == wanted || it.endsWith("/$wanted")) }
            ?: entries.keys.firstOrNull { isChartName(it) }
        if (chartName == null) {
            addEntry(FALLBACK_CHART, EntrySource.FromBytes(EMPTY_CHART.toByteArray()))
            chartName = FALLBACK_CHART
        }

        // 音乐、曲绘铺在包根
        addEntry(musicName, EntrySource.FromFile(musicFile))
        var coverName: String? = null
        draft.cover?.let { cover ->
            val coverFile = File(cover.path)
            if (coverFile.isFile) {
                coverName = coverFile.name
                addEntry(coverFile.name, EntrySource.FromFile(coverFile))
            }
        }

        // info.txt 最后写，同名条目直接盖掉
        addEntry("info.txt", EntrySource.FromBytes(
            infoText(draft, chartName, musicName, coverName).toByteArray(),
        ))

        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            // 谱面包自带的 info.txt 要在写入时跳过（已经被我们这份替换）
            entries.forEach { (name, source) ->
                zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                when (source) {
                    is EntrySource.FromFile -> source.file.inputStream().use { it.copyTo(zip) }
                    is EntrySource.FromZip -> source.zip.getInputStream(source.entry).use { it.copyTo(zip) }
                    is EntrySource.FromBytes -> zip.write(source.bytes)
                }
                zip.closeEntry()
            }
        }
        check(target.length() > 0) { "写出来的谱面包是空的" }
        return target
        } finally {
            sourceZip?.close()
        }
    }

    /** 导出侧二次校验条目名，防止其他来源的草稿包埋 .. 或绝对路径（R19）。 */
    private fun safeEntryName(name: String): Boolean {
        if (name.isBlank() || name.length > 512 || name.contains('\u0000') || name.startsWith('/') || name.contains('\\')) return false
        return name.split('/').all { part -> part.isNotEmpty() && part != "." && part != ".." && !part.contains(':') }
    }

    private sealed interface EntrySource {
        class FromFile(val file: File) : EntrySource
        class FromZip(val zip: ZipFile, val entry: ZipEntry) : EntrySource
        class FromBytes(val bytes: ByteArray) : EntrySource
    }

    private fun isArchive(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".pez") || lower.endsWith(".zip") || lower.endsWith(".pezp")
    }

    private fun isChartName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".json") || lower.endsWith(".pec") || lower.endsWith(".yml")
    }

    /** 文件名里不能出现的字符换成下划线（Windows 那套 + 路径分隔符）。 */
    private fun sanitizeFileName(name: String): String =
        name.map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("").trim().ifBlank { "draft" }

    /** 同名文件不覆盖，加 ` (2)` 这样往后排。 */
    private fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        if (!file.exists()) return file
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var index = 2
        while (file.exists()) {
            file = File(dir, if (ext.isEmpty()) "$base ($index)" else "$base ($index).$ext")
            index++
        }
        return file
    }

    /** 谱面包里一个谱面都没有时的占位（引擎要求包里至少有一个 `Chart:` 指向的文件）。 */
    private const val FALLBACK_CHART = "editor-empty.json"
    private const val EMPTY_CHART =
        """{"formatVersion":3,"offset":0,"judgeLineList":[]}"""
}
