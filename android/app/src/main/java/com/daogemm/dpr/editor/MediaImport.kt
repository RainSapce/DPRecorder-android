package com.daogemm.dpr.editor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * SAF 选中的文件 → 草稿里的一项素材。
 *
 * 桌面端 `import_editor_media` 是**只记原路径、不复制文件**。Android 上做不到：
 * `content://` 那条授权只在本次会话有效，重启后原路径就没了，草稿会指向一份读不到的东西。
 * 所以这里把文件**拷进草稿自己的目录**（`<外部私有目录>/dpe/editor/media/<草稿 id>/`），
 * 再把目标路径记进 `draft.json` —— 结构上和桌面端一模一样，只是「原文件」变成了草稿自己
 * 那份副本，草稿搬走、重启、进程被杀都不影响。
 */
object MediaImport {

    /** 素材副本的存放目录。 */
    fun mediaDir(baseDir: File, draftId: String): File =
        File(baseDir, "dpe/editor/media/$draftId").apply { mkdirs() }

    /**
     * 拷贝一个 `content://` 进 [mediaDir]，返回素材项；类型不认识时返回 null（不拷）。
     *
     * 显示名优先取 SAF 的 `DISPLAY_NAME` —— 有些 provider 给的 `lastPathSegment` 是一串
     * 数字 id，按它存会变成 `1234567.mp3`，素材库里根本认不出是哪首。
     */
    fun import(context: Context, uri: Uri, mediaDir: File): DraftMedia? {
        val display = queryDisplayName(context, uri)
        val kind = classifyMedia(display) ?: return null
        mediaDir.mkdirs()
        val target = uniqueFile(mediaDir, sanitize(display))
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().buffered().use { output -> input.copyTo(output) }
        } ?: return null
        if (target.length() == 0L) {
            target.delete()
            return null
        }
        return DraftMedia(path = target.absolutePath, name = target.name, kind = kind)
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(column)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "media"
    }

    private fun sanitize(name: String): String =
        name.map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("").ifBlank { "media" }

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

    /** 用系统解码器读音频时长（秒）；读不出来返回 0。时间轴总长靠它。 */
    fun audioDuration(path: String): Double {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val ms = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            ms / 1000.0
        } catch (_: Exception) {
            0.0
        } finally {
            runCatching { retriever.release() }
        }
    }
}
