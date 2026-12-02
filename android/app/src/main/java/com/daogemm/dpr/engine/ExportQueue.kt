package com.daogemm.dpr.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.daogemm.dpr.MainActivity
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.settings.GameSettings
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/** 一条导出参数；批量任务共用同一套参数。 */
data class ExportSpec(
    val width: Int,
    val height: Int,
    val fps: Int,
    val mime: String = android.media.MediaFormat.MIMETYPE_VIDEO_AVC,
    val quality: Int = 28,
)

enum class ExportStatus { QUEUED, LOADING, RUNNING, DONE, FAILED, CANCELED }

data class ExportTask(
    val id: String,
    val chart: ChartEntry,
    val spec: ExportSpec,
    var status: ExportStatus = ExportStatus.QUEUED,
    var frame: Int = 0,
    var total: Int = 0,
    var outputUri: String = "",
    var error: String = "",
    var createdAt: Long = System.currentTimeMillis(),
    var finishedAt: Long = 0L,
)

/**
 * 单条 / 批量导出队列。
 *
 * 引擎同一时刻只能渲一份谱面，所以这里串行执行：
 * QUEUED → LOADING（loadChart）→ RUNNING（Started 后 beginExport）→ DONE/FAILED/CANCELED → 下一条。
 * 任务记录持久化到 SharedPreferences，任务页重启后仍能看到历史。
 */
class ExportQueue(private val activity: MainActivity, private val context: Context) {
    private val prefs = context.getSharedPreferences("dpr_export_tasks", Context.MODE_PRIVATE)

    val tasks = mutableStateListOf<ExportTask>()

    /** 已装载、等待引擎 Started 的任务。 */
    var pendingId by mutableStateOf<String?>(null)
        private set

    /** 正在渲染编码的任务。 */
    var activeId by mutableStateOf<String?>(null)
        private set

    /** 最近入队的一条，供单曲导出对话框显示结果。 */
    var lastId by mutableStateOf<String?>(null)
        private set

    val activeTask: ExportTask? get() = tasks.firstOrNull { it.id == activeId }
    val pendingTask: ExportTask? get() = tasks.firstOrNull { it.id == pendingId }
    val dialogTask: ExportTask? get() = activeTask ?: pendingTask ?: tasks.firstOrNull { it.id == lastId }
    val running: Boolean get() = activeId != null || pendingId != null
    val pendingCount: Int get() = tasks.count { it.status == ExportStatus.QUEUED || it.status == ExportStatus.LOADING }

    init { load() }

    // ------------------------------------------------------------------
    // 任务操作
    // ------------------------------------------------------------------

    fun enqueue(entries: List<ChartEntry>, spec: ExportSpec, clearFirst: Boolean = false) {
        if (clearFirst) {
            if (activeId != null) {
                activity.abortExport()
            } else if (pendingId != null) {
                cancelById(pendingId!!)
                pendingId = null
                NativeEngine.unload()
            }
            tasks.removeAll { it.status == ExportStatus.QUEUED || it.status == ExportStatus.LOADING }
        }
        entries.forEach { chart ->
            val task = ExportTask(
                id = "t${System.currentTimeMillis()}_${(Math.random() * 1e6).toInt()}",
                chart = chart,
                spec = spec,
            )
            tasks.add(task)
            lastId = task.id
        }
        save()
        startNext()
    }

    fun cancelActive() {
        when {
            activeId != null -> activity.abortExport()
            pendingId != null -> {
                cancelById(pendingId!!)
                pendingId = null
                NativeEngine.unload()
                save()
                startNext()
            }
        }
    }

    fun cancel(id: String) {
        if (id == activeId || id == pendingId) {
            cancelActive()
            return
        }
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0 && tasks[i].status in setOf(ExportStatus.QUEUED, ExportStatus.LOADING)) {
            tasks[i] = tasks[i].copy(status = ExportStatus.CANCELED, error = "已取消", finishedAt = System.currentTimeMillis())
            save()
        }
    }

    fun cancelAll() {
        tasks.indices.forEach { i ->
            val t = tasks[i]
            if (t.status in setOf(ExportStatus.QUEUED, ExportStatus.LOADING)) {
                tasks[i] = t.copy(status = ExportStatus.CANCELED, error = "已取消", finishedAt = System.currentTimeMillis())
            }
        }
        cancelActive()
        save()
    }

    fun retry(id: String) {
        if (running) return
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0 && tasks[i].status in setOf(ExportStatus.FAILED, ExportStatus.CANCELED)) {
            tasks[i] = tasks[i].copy(status = ExportStatus.QUEUED, error = "", frame = 0, total = 0, outputUri = "", finishedAt = 0)
            save()
            startNext()
        }
    }

    fun remove(id: String) {
        if (id == activeId || id == pendingId) return
        tasks.removeAll { it.id == id }
        save()
    }

    fun clearFinished() {
        tasks.removeAll {
            it.status in setOf(ExportStatus.DONE, ExportStatus.FAILED, ExportStatus.CANCELED) && it.id != lastId
        }
        save()
    }

    // ------------------------------------------------------------------
    // 引擎事件
    // ------------------------------------------------------------------

    /** loadChart 后引擎回调 Started；此时才知道真实时长，才能开编码器。 */
    fun onStarted(durationSec: Float) {
        val id = pendingId ?: return
        val i = tasks.indexOfFirst { it.id == id }
        if (i < 0) {
            pendingId = null
            return
        }
        pendingId = null
        val task = tasks[i]
        val (uri, pfd) = createOutput(task)
        if (uri == null || pfd == null) {
            fail(id, "无法创建输出文件（MediaStore）")
            startNext()
            return
        }
        tasks[i] = task.copy(status = ExportStatus.RUNNING, outputUri = uri.toString())
        activeId = id
        save()
        val settings = GameSettings.load(context)
        val codecName = when (task.spec.mime) {
            android.media.MediaFormat.MIMETYPE_VIDEO_HEVC -> settings.encoderHevc
            android.media.MediaFormat.MIMETYPE_VIDEO_AVC -> settings.encoderAvc
            else -> ""
        }
        activity.beginExport(
            task.spec.width, task.spec.height, task.spec.fps, durationSec, pfd,
            task.spec.mime, task.spec.quality, codecName,
        )
    }

    fun onProgress(frame: Int, total: Int) {
        val id = activeId ?: return
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0 && (frame != tasks[i].frame || total != tasks[i].total)) {
            tasks[i] = tasks[i].copy(frame = frame, total = total)
        }
    }

    /** reason 为空表示成功。 */
    fun onDone(reason: String) {
        val id = activeId
        if (id == null) {
            // 装载阶段失败（未进入 RUNNING）
            pendingId?.let { fail(it, reason.ifBlank { "导出失败" }) }
            pendingId = null
            return
        }
        val i = tasks.indexOfFirst { it.id == id }
        if (i < 0) {
            activeId = null
            return
        }
        val task = tasks[i]
        val status = when {
            reason.isEmpty() -> ExportStatus.DONE
            reason == "cancelled" -> ExportStatus.CANCELED
            else -> ExportStatus.FAILED
        }
        if (status == ExportStatus.DONE && task.outputUri.isNotBlank()) {
            clearPendingFlag(Uri.parse(task.outputUri))
        } else if (status != ExportStatus.DONE && task.outputUri.isNotBlank()) {
            // 失败/取消：删掉半成品，相册里不留隐藏垃圾。
            runCatching { context.contentResolver.delete(Uri.parse(task.outputUri), null, null) }
        }
        tasks[i] = task.copy(
            status = status,
            error = if (status == ExportStatus.FAILED) reason else "",
            outputUri = if (status == ExportStatus.DONE) task.outputUri else "",
            finishedAt = System.currentTimeMillis(),
        )
        activeId = null
        NativeEngine.unload()
        save()
        startNext()
    }

    /** 引擎装载失败时调用，避免任务一直卡在 LOADING。 */
    fun onLoadFailed(message: String) {
        pendingId?.let { fail(it, message) }
        pendingId = null
        save()
        startNext()
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private fun startNext() {
        if (activeId != null || pendingId != null) return
        val i = tasks.indexOfFirst { it.status == ExportStatus.QUEUED }
        if (i < 0) return
        val task = tasks[i]
        pendingId = task.id
        tasks[i] = task.copy(status = ExportStatus.LOADING, frame = 0, total = 0, error = "")
        val json = com.daogemm.dpr.ui.RenderConfigData.exportEngineJson()
        val cfg = com.daogemm.dpr.ui.RenderConfigData
        val start = cfg.parseTime("playStartTime")
        val end = cfg.parseTime("playEndTime")
        if (start == 0f && end == 0f) {
            NativeEngine.loadChart(task.chart.path, NativeEngine.GameMode.NORMAL, json, Float.NaN, Float.NaN)
        } else {
            NativeEngine.loadChart(
                task.chart.path, NativeEngine.GameMode.NORMAL, json,
                start, if (end > start) end else Float.NaN,
            )
        }
    }

    private fun cancelById(id: String) {
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0) {
            val t = tasks[i]
            if (t.outputUri.isNotBlank()) runCatching { context.contentResolver.delete(Uri.parse(t.outputUri), null, null) }
            tasks[i] = t.copy(
                status = ExportStatus.CANCELED,
                error = "",
                finishedAt = System.currentTimeMillis(),
            )
        }
    }

    private fun fail(id: String, message: String) {
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0) {
            val t = tasks[i]
            if (t.outputUri.isNotBlank()) runCatching { context.contentResolver.delete(Uri.parse(t.outputUri), null, null) }
            tasks[i] = t.copy(status = ExportStatus.FAILED, error = message, finishedAt = System.currentTimeMillis())
        }
    }

    private fun clearPendingFlag(uri: Uri) {
        runCatching {
            context.contentResolver.update(uri, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null)
        }
    }

    private fun createOutput(task: ExportTask): Pair<Uri?, ParcelFileDescriptor?> {
        val name = formatFileName(task)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DPRecorder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null to null
        val pfd = context.contentResolver.openFileDescriptor(uri, "w")
        return uri to pfd
    }

    private fun formatFileName(task: ExportTask): String {
        val pattern = com.daogemm.dpr.ui.RenderConfigData.get("fileNameFormat").toString()
        val now = System.currentTimeMillis()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val time = SimpleDateFormat("HH-MM-SS", Locale.US).format(now)
        var raw = pattern
            .replace("%date%", date)
            .replace("%time%", time)
            .replace("%file%", task.chart.name)
            .replace("%level_prefix%", task.chart.difficulty)
            .replace("%difficulty%", task.chart.difficulty)
            .replace("%level%", task.chart.level)
            .replace("%info.name%", task.chart.name)
            .replace("%info.composer%", "")
            .replace("%info.charter%", task.chart.charter)
            .replace(Regex("%config\\.[A-Za-z0-9_]+%"), "")
        val safe = raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim()
        return safe.ifBlank { "DPRecorder_${date}_$time" }
    }

    private fun save() {
        val arr = JSONArray()
        tasks.forEach { t ->
            val c = t.chart
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("path", c.path)
                put("name", c.name)
                put("charter", c.charter)
                put("difficulty", c.difficulty)
                put("level", c.level)
                put("illustrationPath", c.illustrationPath)
                put("isZip", c.isZip)
                put("width", t.spec.width)
                put("height", t.spec.height)
                put("fps", t.spec.fps)
                put("mime", t.spec.mime)
                put("quality", t.spec.quality)
                put("status", t.status.name)
                put("frame", t.frame)
                put("total", t.total)
                put("outputUri", t.outputUri)
                put("error", t.error)
                put("createdAt", t.createdAt)
                put("finishedAt", t.finishedAt)
            })
        }
        prefs.edit().putString("tasks", arr.toString()).putString("lastId", lastId).apply()
    }

    private fun load() {
        val raw = prefs.getString("tasks", null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                // 重启后未完成的条目一律标为失败，不能假设引擎还在跑。
                val status = runCatching { ExportStatus.valueOf(o.optString("status")) }
                    .getOrDefault(ExportStatus.FAILED)
                val normalized = if (status == ExportStatus.QUEUED || status == ExportStatus.LOADING || status == ExportStatus.RUNNING) {
                    val partial = o.optString("outputUri")
                    if (partial.isNotBlank()) runCatching { context.contentResolver.delete(Uri.parse(partial), null, null) }
                    ExportStatus.FAILED
                } else status
                tasks.add(
                    ExportTask(
                        id = o.optString("id"),
                        chart = ChartEntry(
                            path = o.optString("path"),
                            name = o.optString("name"),
                            charter = o.optString("charter"),
                            difficulty = o.optString("difficulty"),
                            level = o.optString("level"),
                            illustrationPath = o.optString("illustrationPath").ifBlank { null },
                            isZip = o.optBoolean("isZip"),
                        ),
                        spec = ExportSpec(
                            o.optInt("width", 1920), o.optInt("height", 1080), o.optInt("fps", 60),
                            o.optString("mime", android.media.MediaFormat.MIMETYPE_VIDEO_AVC),
                            o.optInt("quality", 28),
                        ),
                        status = normalized,
                        frame = o.optInt("frame"),
                        total = o.optInt("total"),
                        outputUri = o.optString("outputUri"),
                        error = if (normalized == ExportStatus.FAILED && o.optString("error").isBlank()) "应用重启，任务中断" else o.optString("error"),
                        createdAt = o.optLong("createdAt"),
                        finishedAt = o.optLong("finishedAt"),
                    )
                )
            }
            lastId = prefs.getString("lastId", null)
        }
    }
}
