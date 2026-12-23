package com.daogemm.dpr.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.zip.ZipFile

/**
 * 「附带资源包」（`<外部私有目录>/appendant`）的发现、识别与导入。
 *
 * 与引擎侧 `dps::core::appendant` 一一对应：那边按固定包名找 `appendant/<包名>.zip`
 * （或同名目录），这里负责把目录里的东西列出来、判断是皮肤包还是演出包、缺哪些文件，
 * 并支持从系统文件选择器把 zip 拷进来。
 *
 * 命名是硬约定 —— `appendant.official`、`appendant.lava` … 少一个字引擎就找不到这个包，
 * 所以导入时只做「去掉可能的重复后缀」，不去改包名的前半段。
 */
object AppendantStore {

    private const val DIR_NAME = "appendant"

    /** 皮肤包的必需文件，与 `appendant::SKIN_FILES` / `ResourcePack::load` 对齐。 */
    val SKIN_FILES = listOf(
        "info.yml",
        "click.png", "click_mh.png",
        "drag.png", "drag_mh.png",
        "flick.png", "flick_mh.png",
        "hold.png", "hold_mh.png",
        "hit_fx.png",
    )

    enum class Kind(val label: String) {
        Skin("皮肤"),
        Effect("演出"),
        Unknown("未知"),
    }

    /**
     * 一个包。
     *
     * [missing] 非空说明包不完整：皮肤包缺一个文件 `ResourcePack::load` 就会整包失败，
     * 所以在界面上直接点名缺什么，而不是等演出时静默不生效。
     */
    data class Pack(
        val name: String,
        val path: String,
        val isZip: Boolean,
        val sizeBytes: Long,
        val fileCount: Int,
        val kind: Kind,
        val title: String,
        val missing: List<String>,
    ) {
        val complete: Boolean get() = missing.isEmpty()
        val display: String get() = if (title.isNotBlank()) title else name
    }

    /** 已知包的中文说明（名字对不上时后退成包名）。 */
    private val TITLES = mapOf(
        "appendant.outline" to "描边材质",
        "appendant.official" to "官方材质",
        "appendant.old" to "旧版材质",
        "appendant.retri" to "报应 SP",
        "appendant.rr" to "Rr",
        "appendant.lava" to "岩浆噪域",
        "appendant.spas" to "痉挛 SP",
        "appendant.qzk" to "QZKAGO",
        "appendant.cp" to "Clock Paradox",
        "appendant.message" to "Message SP",
    )

    /** 演出包的必需文件；引擎里按固定包名读，缺文件时对应效果静默不画。 */
    private val EFFECT_FILES = mapOf(
        "appendant.lava" to listOf("netherrock.png", "lava.gif"),
        "appendant.spas" to listOf("spasmodic_chan.png", "mopemope.png", "guang.png"),
        "appendant.qzk" to listOf("qzk_0.png", "qzk_1.png", "qzk_2.png", "qzk_3.png", "qzk_4.png", "qzk_5.png", "qzk_6.png"),
        "appendant.cp" to listOf("clock.png"),
        "appendant.message" to listOf(
            "KaleidoCol.png", "KaleidoNormal.png", "Glitch4in1.png", "Cube_ch0.png", "Cube_ch1.png",
        ),
    )

    /** 资源包目录。目录不存在时顺手建出来，省得用户自己摸路径。 */
    fun dir(context: Context): File {
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        return File(root, DIR_NAME).also { if (!it.exists()) it.mkdirs() }
    }

    /** 目录里现有的包，按名字排序。坏 zip 只会显示成「未知」，不会让列表挂掉。 */
    fun list(context: Context): List<Pack> {
        val files = dir(context).listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) || it.isDirectory }
            .mapNotNull { file ->
                runCatching { read(file) }.getOrNull()
            }
            .sortedBy { it.name }
    }

    /** 只列能用、而且确实是皮肤包的（渲染页「资源包路径」下拉里要的）。 */
    fun skins(context: Context): List<Pack> = list(context).filter { it.kind == Kind.Skin }

    /** 某个包在不在且完整（`appendant.outline` 等按包显隐 / 可用的配置项用）。 */
    fun available(context: Context, name: String): Boolean =
        list(context).any { it.name == name && it.complete }

    /** 把某个路径还原成展示名：`[默认]`、或包名（去掉 `.zip`）。 */
    fun displayName(path: String?): String {
        val raw = path?.trim().orEmpty()
        if (raw.isEmpty() || raw == "[默认]" || raw == "默认") return "[默认]"
        return File(raw).name.removeSuffix(".zip")
    }

    /** 包名（`appendant.xxx`）→ 绝对路径，给渲染配置存用。 */
    fun pathOf(context: Context, pack: Pack): String = File(dir(context), pack.name + if (pack.isZip) ".zip" else "").absolutePath

    /**
     * 从系统文件选择器拿到的 uri 拷进资源包目录。
     *
     * 文件名优先用 `OpenableDocuments` 的显示名（下载目录里常见的 `appendant.xx (1).zip`
     * 会保留原样，用户自己改名即可）；没有显示名就用 uri 的最后一段。返回成功拷入的个数。
     */
    fun import(context: Context, uris: List<Uri>): Int {
        val target = dir(context)
        var ok = 0
        uris.forEach { uri ->
            runCatching {
                val name = queryName(context, uri) ?: uri.lastPathSegment ?: return@runCatching
                var file = File(target, sanitize(name))
                if (file.exists()) {
                    // 同名就覆盖：用户重复导入同一个包时不该越堆越多。
                    file.delete()
                }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                } ?: return@runCatching
                if (file.length() > 0) ok++
            }
        }
        return ok
    }

    /** 目录里已经有的同名包直接删掉（设置页「删除」用）。 */
    fun remove(context: Context, pack: Pack): Boolean =
        runCatching { File(pack.path).delete() }.getOrDefault(false)

    private fun queryName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    /** 只留文件名，去掉路径分隔符与 Windows 上常见的非法字符。 */
    private fun sanitize(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[:*?\"<>|]"), "_").trim()

    private fun read(file: File): Pack {
        val names = if (file.isDirectory) walk(file, "") else zipEntries(file)
        val bare = names.map { it.removeSuffix("/") }.filter { it.isNotEmpty() }
        val set = bare.toSet()
        val skinMissing = SKIN_FILES.filter { it !in set }
        val effectMissing = EFFECT_FILES[file.name.removeSuffix(".zip")]?.filter { it !in set }
        val kind = when {
            skinMissing.isEmpty() -> Kind.Skin
            effectMissing != null -> Kind.Effect
            else -> Kind.Unknown
        }
        val missing = when (kind) {
            Kind.Skin -> skinMissing
            Kind.Effect -> effectMissing.orEmpty()
            Kind.Unknown -> skinMissing
        }
        return Pack(
            name = file.name.removeSuffix(".zip"),
            path = file.absolutePath,
            isZip = !file.isDirectory,
            sizeBytes = if (file.isDirectory) bare.size.toLong() else file.length(),
            fileCount = bare.size,
            kind = kind,
            title = TITLES[file.name.removeSuffix(".zip")].orEmpty(),
            missing = missing,
        )
    }

    /** zip 里的条目名；解压时多套一层公共目录的（`appendant.spas/xxx`）统一削掉。 */
    private fun zipEntries(file: File): List<String> {
        return runCatching {
            ZipFile(file).use { zip ->
                val names = zip.entries().asSequence()
                    .filter { !it.isDirectory }
                    .map { it.name }
                    .filter { it.isNotBlank() }
                    .toMutableList()
                stripCommonDir(names)
                names
            }
        }.getOrDefault(emptyList())
    }

    private fun stripCommonDir(names: MutableList<String>) {
        val first = names.firstOrNull() ?: return
        val slash = first.indexOf('/')
        if (slash <= 0) return
        val prefix = first.substring(0, slash + 1)
        if (names.all { it.startsWith(prefix) && it.length > prefix.length }) {
            for (i in names.indices) names[i] = names[i].removePrefix(prefix)
        }
    }

    private fun walk(root: File, prefix: String): List<String> {
        val out = mutableListOf<String>()
        root.listFiles()?.forEach { child ->
            val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDirectory) out += walk(child, path) else out += path
        }
        return out
    }
}
