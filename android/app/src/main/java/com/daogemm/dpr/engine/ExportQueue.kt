package com.daogemm.dpr.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.daogemm.dpr.MainActivity
import com.daogemm.dpr.RenderService
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    /** 编码器写的**无声**临时文件（`<外部私有目录>/export/<id>.mp4`）。 */
    var tempVideo: String = "",
    /** 引擎离线合成的打击音轨（`<id>.sfx.wav`）；没有按键音时是空串。 */
    var tempSfx: String = "",
    /** 引擎报上来的视频时长（秒），收尾混音频时用来裁齐。 */
    var durationSec: Double = 0.0,
    /** 谱面偏移（秒）：视频第 0 秒对应音乐文件的第几秒，混音乐时用。 */
    var audioOffsetSec: Double = 0.0,
    /** 画面编完、正在用 ffmpeg 混音轨。仍然算「导出中」，只是不再出帧。 */
    var muxing: Boolean = false,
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

    /**
     * 收尾（混音频 + 落相册）跑在这里。
     *
     * 不能在引擎线程上做：`onDone` 是 Rust 帧循环里回调过来的，ffmpeg 一跑几秒，
     * 会把引擎连同 UI 一起钉住。所以主线程只负责改状态，活儿丢给 IO。
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 临时文件目录：编码器写这里，混完音再拷进相册。 */
    val exportDir: java.io.File
        get() = java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "export")

    /** 通知节流：上次推给通知栏的帧号与总帧数。 */
    private var lastNotifiedFrame = -1
    private var lastNotifiedTotal = -1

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

    /**
     * 入队计数。单曲导出对话框打开时记下当时的值，只有这之后新入队的任务才归它显示。
     *
     * 没有这个门闩的话，第二次点「渲染」时 `dialogTask` 会命中上一次同谱面的
     * DONE 任务，对话框一打开就直接跳到「导出完成」，参数页永远出不来 ——
     * 表现就是「渲染一次之后再也不能渲染」。
     */
    var epoch by mutableStateOf(0)
        private set

    val activeTask: ExportTask? get() = tasks.firstOrNull { it.id == activeId }
    val pendingTask: ExportTask? get() = tasks.firstOrNull { it.id == pendingId }
    val dialogTask: ExportTask? get() = activeTask ?: pendingTask ?: tasks.firstOrNull { it.id == lastId }
    val running: Boolean get() = activeId != null || pendingId != null
    val pendingCount: Int get() = tasks.count { it.status == ExportStatus.QUEUED || it.status == ExportStatus.LOADING }

    init {
        load()
        // 上次进程被杀时留下的临时视频（几百 MB，不清会一直堆着）。
        // 正在导出的队列由 Activity 重建时 `isExporting` 还是 true，这时绝不能用旧队列去删别人的文件。
        if (!isExporting) {
            runCatching { exportDir.listFiles()?.forEach { it.delete() } }
        }
    }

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
        if (entries.isNotEmpty()) epoch += 1
        save()
        startNext()
    }

    fun cancelActive() {
        when {
            activeId != null -> {
                val task = activeTask
                if (task != null && task.muxing) {
                    // 画面已经编完、正在混音频：引擎那边早就结束了，abortExport 没东西可停。
                    // 把任务标成取消，成品出来时 completeTask 会把它删掉。
                    val i = tasks.indexOfFirst { it.id == task.id }
                    if (i >= 0) tasks[i] = tasks[i].copy(status = ExportStatus.CANCELED, error = "已取消")
                    save()
                } else {
                    activity.abortExport()
                }
            }
            pendingId != null -> {
                val id = pendingId!!
                pendingId = null
                cancelById(id)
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

    /** 重试一条失败 / 取消的任务：重新排进队列（队列正忙时排在后面，渲完当前任务自动接上）。 */
    fun retry(id: String) {
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0 && tasks[i].status in setOf(ExportStatus.FAILED, ExportStatus.CANCELED)) {
            tasks[i] = tasks[i].copy(status = ExportStatus.QUEUED, error = "", frame = 0, total = 0, outputUri = "", finishedAt = 0)
            save()
            startNext()
        }
    }

    fun remove(id: String, deleteOutput: Boolean = false) {
        if (id == activeId || id == pendingId) return
        val task = tasks.firstOrNull { it.id == id }
        if (deleteOutput && task != null) deleteOutput(task)
        tasks.removeAll { it.id == id }
        save()
    }

    /** 删除某条任务已经落到相册里的成品（「移除任务并删除文件」/「删除残缺输出」用）。 */
    fun deleteOutput(id: String) {
        tasks.firstOrNull { it.id == id }?.let { deleteOutput(it) }
    }

    private fun deleteOutput(task: ExportTask) {
        if (task.outputUri.isNotBlank()) {
            runCatching { context.contentResolver.delete(Uri.parse(task.outputUri), null, null) }
        }
        cleanupTemp(task)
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
    fun onStarted(durationSec: Float, offsetSec: Float = 0f) {
        val id = pendingId ?: return
        val i = tasks.indexOfFirst { it.id == id }
        if (i < 0) {
            pendingId = null
            return
        }
        pendingId = null
        val task = tasks[i]
        // 先写临时文件，不直接写相册：画面编完之后还要把声音混进去，
        // 最终成品才落到 MediaStore（失败/取消也不会在相册里留半截垃圾）。
        val dir = exportDir.apply { mkdirs() }
        val video = java.io.File(dir, "${task.id}.mp4")
        // 打击音轨由引擎在开渲前按谱面音头离线合成（见 `Cmd::Export`），这里只给它一个落点。
        val sfx = java.io.File(dir, "${task.id}.sfx.wav")
        tasks[i] = task.copy(
            status = ExportStatus.RUNNING,
            tempVideo = video.absolutePath,
            tempSfx = sfx.absolutePath,
            durationSec = durationSec.toDouble(),
            audioOffsetSec = offsetSec.toDouble(),
            muxing = false,
        )
        activeId = id
        save()
        val settings = GameSettings.load(context)
        val codecName = when (task.spec.mime) {
            android.media.MediaFormat.MIMETYPE_VIDEO_HEVC -> settings.encoderHevc
            android.media.MediaFormat.MIMETYPE_VIDEO_AVC -> settings.encoderAvc
            else -> ""
        }
        // 编码器初始化可能抛 IllegalStateException（编码器被占满 / 分辨率不支持）。
        // 不接住的话异常会掀掉回调线程，activeId 永远挂着，后续渲染全部卡死在排队状态。
        runCatching {
            activity.beginExport(
                task.spec.width, task.spec.height, task.spec.fps, durationSec, video,
                task.spec.mime, task.spec.quality, codecName, sfx.absolutePath,
            )
        }.onFailure { err ->
            Log.e("ExportQueue", "beginExport failed", err)
            activeId = null
            fail(id, "编码器启动失败：${err.message ?: err.javaClass.simpleName}")
            save()
            NativeEngine.unload()
            startNext()
        }.onSuccess {
            // 提成前台服务：用户切出去时进程不会被回收，通知栏能看到进度、能取消
            isExporting = true
            lastNotifiedFrame = -1
            RenderService.begin(context, renderTitle(task))
        }
    }

    fun onProgress(frame: Int, total: Int) {
        val id = activeId ?: return
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0 && (frame != tasks[i].frame || total != tasks[i].total)) {
            tasks[i] = tasks[i].copy(frame = frame, total = total)
        }
        // 逐帧刷通知会把通知栏刷爆：每 15 帧（或总帧数变了）才更新一次
        val task = tasks.getOrNull(i) ?: return
        if (frame - lastNotifiedFrame >= NOTIFY_STEP || total != lastNotifiedTotal) {
            lastNotifiedFrame = frame
            lastNotifiedTotal = total
            RenderService.progress(context, renderTitle(task), frame, total)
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
        // 引擎这边已经结束了，谱面可以卸掉；后面混音频不再需要它。
        NativeEngine.unload()

        if (status == ExportStatus.DONE) {
            // 画面编完了，但**没有音轨**。收尾这步交给后台线程：混音频 → 落相册。
            tasks[i] = task.copy(muxing = true)
            save()
            RenderService.message(context, renderTitle(task), "正在合并音频…")
            scope.launch {
                val result = withContext(Dispatchers.IO) { finishOutput(task) }
                completeTask(id, result.uri, result.error)
            }
            return
        }

        // 失败 / 取消：临时文件别留着（大文件，几秒就几十 MB）
        cleanupTemp(task)
        tasks[i] = task.copy(
            status = status,
            error = if (status == ExportStatus.FAILED) reason else "",
            outputUri = "",
            muxing = false,
            finishedAt = System.currentTimeMillis(),
        )
        activeId = null
        save()
        notifyFinished(task, status, reason)
        startNext()
    }

    /**
     * 收尾：把谱面音乐混进无声视频，再写进相册。
     *
     * 全程在 IO 线程上跑（ffmpeg 子进程 + 一次整文件拷贝）。
     */
    private fun finishOutput(task: ExportTask): OutputResult {
        val video = task.tempVideo.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
        if (video == null || !video.isFile || video.length() == 0L) {
            return OutputResult(null, "视频临时文件不见了")
        }
        val finalFile = java.io.File(video.parentFile, "${task.id}.final.mp4")
        val music = task.chart.musicPath?.let { java.io.File(it) }
        // 引擎离线合成的打击音轨（`Cmd::Export` 写的 wav）；缺失就当没有按键音。
        val sfx = task.tempSfx.takeIf { it.isNotBlank() }?.let { java.io.File(it) }?.takeIf { it.isFile && it.length() > 44 }
        // 音乐音量与播放时听到的一致（设置页「音乐音量」）。
        val volume = com.daogemm.dpr.ui.RenderConfigData.get("volumeMusic")
            ?.toString()?.toFloatOrNull() ?: 1f
        // 混音这一层的参数全打出来：一旦成片又没声音，先看这行就知道是
        // 音乐路径丢了、打击音没写出来，还是 offset/时长不对。
        Log.i(
            "ExportQueue",
            "finish: offset=${task.audioOffsetSec}s dur=${task.durationSec}s vol=$volume " +
                "music=${music?.absolutePath}(${music?.length()}) sfx=${sfx?.absolutePath}(${sfx?.length()})",
        )
        val err = AudioMux.mux(
            context = context,
            video = video,
            music = music,
            sfx = sfx,
            // 视频第 0 秒 = 音乐文件的第 `audioOffsetSec` 秒（引擎 `res.time = tm.now() - offset`）。
            startSec = task.audioOffsetSec,
            durationSec = task.durationSec,
            volume = volume,
            out = finalFile,
        )
        if (err != null) {
            cleanupTemp(task)
            return OutputResult(null, err)
        }
        val created = createOutput(task)
        if (created == null) {
            finalFile.delete()
            cleanupTemp(task)
            return OutputResult(null, "无法创建输出文件（MediaStore）")
        }
        val (uri, pfd) = created
        runCatching {
            java.io.FileOutputStream(pfd.fileDescriptor).use { output ->
                finalFile.inputStream().buffered().use { it.copyTo(output) }
            }
        }.onFailure {
            runCatching { pfd.close() }
            runCatching { context.contentResolver.delete(uri, null, null) }
            finalFile.delete()
            cleanupTemp(task)
            return OutputResult(null, "写入相册失败：${it.message ?: it.javaClass.simpleName}")
        }
        runCatching { pfd.close() }
        clearPendingFlag(uri)
        finalFile.delete()
        video.delete()
        if (task.tempSfx.isNotBlank()) runCatching { java.io.File(task.tempSfx).delete() }
        return OutputResult(uri, null)
    }

    /** 混音频结束：更新任务状态、收通知、接着跑下一条。 */
    private fun completeTask(id: String, uri: Uri?, error: String?) {
        val i = tasks.indexOfFirst { it.id == id }
        if (i < 0) {
            if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
            activeId = null
            startNext()
            return
        }
        val task = tasks[i]
        // 混音频期间被取消：成品扔掉，别留在相册里。
        if (task.status == ExportStatus.CANCELED) {
            if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
            cleanupTemp(task)
            activeId = null
            save()
            notifyFinished(task, ExportStatus.CANCELED, "")
            startNext()
            return
        }
        val status = if (error == null) ExportStatus.DONE else ExportStatus.FAILED
        tasks[i] = task.copy(
            status = status,
            error = error ?: "",
            outputUri = uri?.toString() ?: "",
            muxing = false,
            finishedAt = System.currentTimeMillis(),
        )
        activeId = null
        save()
        notifyFinished(tasks[i], status, error ?: "")
        startNext()
    }

    /** 收尾通知：队列空了才收，否则留给下一条 begin 覆盖。 */
    private fun notifyFinished(task: ExportTask, status: ExportStatus, reason: String) {
        val hasNext = tasks.any { it.status == ExportStatus.QUEUED }
        if (hasNext) return
        isExporting = false
        val title = when (status) {
            ExportStatus.DONE -> "「${task.chart.name}」渲染完成"
            ExportStatus.CANCELED -> "「${task.chart.name}」已取消"
            else -> "「${task.chart.name}」渲染失败"
        }
        val text = when (status) {
            ExportStatus.DONE -> "已保存到相册（${task.total} 帧）"
            ExportStatus.CANCELED -> "已取消，未保存"
            else -> reason.take(80).ifBlank { "未知错误" }
        }
        RenderService.end(context, title, text)
    }

    private fun cleanupTemp(task: ExportTask) {
        if (task.tempVideo.isNotBlank()) {
            runCatching { java.io.File(task.tempVideo).delete() }
        }
        exportDir.listFiles()?.forEach { f ->
            if (f.name.startsWith("${task.id}.")) runCatching { f.delete() }
        }
    }

    private data class OutputResult(val uri: Uri?, val error: String?)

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
        val json = com.daogemm.dpr.ui.RenderConfigData.engineJsonFor(task.chart.path, forExport = true)
        val cfg = com.daogemm.dpr.ui.RenderConfigData
        val start = cfg.parseTime("playStartTime")
        val end = cfg.parseTime("playEndTime")
        if (start == 0f && end == 0f) {
            // 导出不要任何界面：只建 GameScene，引擎逐帧渲染。
            NativeEngine.loadChart(task.chart.path, NativeEngine.GameMode.NORMAL, json, Float.NaN, Float.NaN, nativeUi = false)
        } else {
            NativeEngine.loadChart(
                task.chart.path, NativeEngine.GameMode.NORMAL, json,
                start, if (end > start) end else Float.NaN, nativeUi = false,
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

    private fun createOutput(task: ExportTask): Pair<Uri, ParcelFileDescriptor>? {
        val name = formatFileName(task)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DPRecorder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        val pfd = context.contentResolver.openFileDescriptor(uri, "w") ?: return null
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
                put("illustrationPath", t.chart.illustrationPath)
                put("isZip", t.chart.isZip)
                put("musicPath", t.chart.musicPath ?: "")
                put("offsetSec", t.chart.offsetSec)
                put("composer", t.chart.composer)
                put("illustrator", t.chart.illustrator)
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
                put("tempVideo", t.tempVideo)
                put("durationSec", t.durationSec)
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
                    // 编码器的临时文件也别留着（重启时视频必然是废的）
                    val temp = o.optString("tempVideo")
                    if (temp.isNotBlank()) runCatching { java.io.File(temp).delete() }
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
                            composer = o.optString("composer"),
                            illustrator = o.optString("illustrator"),
                            musicPath = o.optString("musicPath").ifBlank { null },
                            offsetSec = o.optDouble("offsetSec", 0.0),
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
                        tempVideo = o.optString("tempVideo"),
                        durationSec = o.optDouble("durationSec", 0.0),
                    )
                )
            }
            lastId = prefs.getString("lastId", null)
        }
    }

    private fun renderTitle(task: ExportTask): String = "正在渲染「${task.chart.name}」"

    companion object {
        /**
         * 是否有导出正在进行。
         *
         * `MainActivity.onPause` 靠它决定要不要把引擎暂停：导出是离屏渲染，切到后台
         * 也必须继续跑；普通游玩时切出去该暂停还是暂停（省电、别在后台响）。
         */
        @Volatile
        var isExporting: Boolean = false
            private set

        /** 通知进度更新间隔（帧）。逐帧刷会把通知栏刷爆。 */
        private const val NOTIFY_STEP = 15
    }
}
