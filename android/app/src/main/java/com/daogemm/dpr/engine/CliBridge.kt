package com.daogemm.dpr.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.daogemm.dpr.CliRenderService
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.storage.DprPaths
import com.daogemm.dpr.storage.StorageGate
import com.daogemm.dpr.ui.RenderConfigData
import com.daogemm.dpr.ui.RenderPresets
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 命令行渲染桥：`cli/dpr` 命令（adb shell / Termux / root / Magisk 模块均可）通过广播
 * 把一份谱面交给本应用，复用 [ExportQueue] 的完整导出链路
 * （引擎装载 → 离屏渲染 → 编码 → 混音 → 落盘），任务到达终态时把一行 JSON 写回
 * resultFile，shell 侧据此决定退出码。
 *
 * 鉴权用应用生成并写到 `/sdcard/DPRecorder/out/.dpr-cli/token` 的随机 token：
 * 只有能读到公共存储（adb shell / root / Termux）的调用者才能拿到它，
 * 避免任意第三方应用发广播触发后台渲染。
 */
object CliBridge {
    const val ACTION_RENDER = "com.daogemm.dpr.CLI_RENDER"
    const val ACTION_PING = "com.daogemm.dpr.CLI_PING"
    private const val PREFS = "dpr_cli"
    private const val KEY_TOKEN = "token"
    private const val TAG = "DPR-CLI"

    private val tokenFile: File
        get() = File(DprPaths.outDir, ".dpr-cli/token")

    /** 生成（或读取）token，并同步到公共目录供 CLI 读取。 */
    fun ensureToken(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var value = prefs.getString(KEY_TOKEN, null)
        if (value.isNullOrBlank()) {
            value = UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString(KEY_TOKEN, value).apply()
        }
        runCatching {
            tokenFile.parentFile?.mkdirs()
            tokenFile.writeText(value)
        }.onFailure { Log.w(TAG, "写 CLI token 失败（可能尚未授予存储权限）", it) }
        return value
    }

    fun token(context: Context): String = ensureToken(context)

    /**
     * 校验结果文件必须落在 `/sdcard/DPRecorder/out/.dpr-cli/` 内、且是简单 JSON 文件名。
     * 广播是 exported 的，绝不能按外部传入的任意路径写文件（R02）。
     */
    fun safeResultFile(raw: String): File? {
        if (raw.isBlank() || raw.length > 256 || raw.indexOf('\u0000') >= 0) return null
        val name = File(raw).name
        if (!Regex("""[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*\.json""").matches(name)) return null
        val parent = File(raw).absoluteFile.parentFile ?: return null
        val base = runCatching { cliDir.canonicalFile }.getOrNull() ?: return null
        val resolved = runCatching { parent.canonicalFile }.getOrNull() ?: return null
        if (resolved != base) return null
        return File(base, name)
    }

    private val cliDir: File get() = File(DprPaths.outDir, ".dpr-cli")

    /** 最近一次宿主启动失败的原因，供 [reject] 精确回报。 */
    @Volatile
    private var hostError: String = ""

    /**
     * 拿到进程级导出队列：已就绪直接复用，冷启动时以前台服务承载引擎宿主（R01）。
     * 返回 null 时 [hostError] 写明具体失败原因。
     */
    private fun ensureHost(app: Context): ExportQueue? {
        EngineHost.queueIfReady()?.let {
            hostError = ""
            return it
        }
        hostError = ""
        val started = runCatching { CliRenderService.start(app) }
        if (started.isFailure) {
            val detail = started.exceptionOrNull()?.message ?: "被系统限制"
            hostError = "无法从后台启动渲染服务（$detail）"
            return null
        }
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            EngineHost.queueIfReady()?.let { return it }
            Thread.sleep(150)
        }
        hostError = "渲染服务启动超时（可能被系统或厂商后台限制）"
        return null
    }

    /** 原子写结果 JSON，避免 shell 侧读到半截内容；路径先经 [safeResultFile] 白名单校验。 */
    fun writeResult(
        resultFile: String, jobId: String, status: String,
        chart: String, output: String, error: String,
    ) {
        val target = safeResultFile(resultFile)
        if (target == null) {
            Log.e(TAG, "拒绝写 CLI 结果：非法路径 $resultFile")
            return
        }
        runCatching {
            target.parentFile?.mkdirs()
            val json = JSONObject().apply {
                put("jobId", jobId)
                put("status", status)
                put("chart", chart)
                put("output", output)
                put("error", error)
            }.toString()
            val tmp = File(target.absolutePath + ".tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(target)) {
                target.writeText(json)
                tmp.delete()
            }
        }.onFailure { Log.e(TAG, "写 CLI 结果失败：$resultFile", it) }
    }

    /** 广播接收后放到后台线程处理，避免 onReceive 超时 ANR。 */
    fun handle(app: Context, intent: Intent) {
        val rawResultFile = intent.getStringExtra("resultFile").orEmpty()
        val jobId = intent.getStringExtra("jobId").orEmpty()
        // token 校验通过前绝不按广播输入写任何文件（R02）。
        fun reject(message: String) {
            Log.e(TAG, "CLI 拒绝：$message")
            writeResult(rawResultFile, jobId, "error", "", "", message)
        }
        val resultFile = safeResultFile(rawResultFile)?.absolutePath
        if (resultFile == null) {
            Log.e(TAG, "CLI 请求缺少或非法 resultFile：$rawResultFile")
            return
        }
        if (intent.getStringExtra("token").orEmpty() != token(app)) {
            Log.e(TAG, "CLI token 无效，拒绝请求且不写结果文件")
            return
        }

        // 冷启动用前台服务承载引擎宿主，不弹 Activity（避开 Android 10+ BAL / MIUI 后台弹窗）。
        // 若系统/厂商连前台服务也禁止，明确给出原因而不是笼统「启动超时」（R01）。
        val queue = ensureHost(app) ?: run {
            reject("$hostError：请先手动打开一次 DPRecorder，再重试本命令")
            return
        }
        if (!StorageGate(app) { _, _ -> }.hasAccess()) {
            reject("请先在 DPRecorder 内授予「所有文件访问权限」，才能读写谱面与输出目录")
            return
        }

        val input = intent.getStringExtra("input").orEmpty()
        val file = File(input)
        if (input.isBlank() || !file.exists()) {
            reject("谱面不存在：$input")
            return
        }
        val output = intent.getStringExtra("output").orEmpty()
        val skipExisting = intent.getBooleanExtra("skipExisting", false)

        val entry = try {
            val repo = ChartRepository(app)
            if (file.isDirectory) repo.probe(file) else repo.take(Uri.fromFile(file))
        } catch (err: Exception) {
            reject("谱面校验失败：${err.message ?: err.javaClass.simpleName}")
            return
        }
        val width = intent.getIntExtra("width", 0)
        val height = intent.getIntExtra("height", 0)
        val fps = intent.getIntExtra("fps", 0)
        val quality = intent.getIntExtra("quality", 0)
        val mime = intent.getStringExtra("mime").orEmpty()
        val configRaw = intent.getStringExtra("config").orEmpty()
        val preset = intent.getStringExtra("preset").orEmpty()

        // ExportQueue 操作 Compose 状态与引擎装载，必须在主线程。
        Handler(Looper.getMainLooper()).post {
            try {
                RenderConfigData.load(app)
                val fmt = RenderConfigData.exportFormat()
                val w = if (width > 0) width else fmt.width
                val h = if (height > 0) height else fmt.height
                val f = if (fps > 0) fps else fmt.fps
                if (w < 64 || h < 64 || w > RenderConfigData.MAX_EXPORT_WIDTH || h > RenderConfigData.MAX_EXPORT_HEIGHT) {
                    error("分辨率超出范围：$w x $h")
                }
                if (f !in 1..RenderConfigData.MAX_EXPORT_FPS) error("帧率超出范围：$f")
                val baseSpec = RenderConfigData.exportSpec(w, h, f)
                val spec = baseSpec.copy(
                    mime = when (mime.lowercase()) {
                        "", "avc", "h264" -> android.media.MediaFormat.MIMETYPE_VIDEO_AVC
                        "hevc", "h265" -> android.media.MediaFormat.MIMETYPE_VIDEO_HEVC
                        "mpeg4" -> android.media.MediaFormat.MIMETYPE_VIDEO_MPEG4
                        else -> error("不支持的编码器：$mime")
                    },
                    quality = if (quality > 0) quality else baseSpec.quality,
                )

                val override = JSONObject()
                if (preset.isNotBlank()) {
                    val presetEngine = presetEngineJson(app, preset, entry.path)
                    val keys = presetEngine.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        override.put(k, presetEngine.get(k))
                    }
                }
                if (configRaw.isNotBlank()) {
                    val cfg = JSONObject(configRaw)
                    val keys = cfg.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        override.put(k, cfg.get(k))
                    }
                }

                val task = ExportTask(
                    id = "cli_${System.currentTimeMillis()}_${(Math.random() * 1e6).toInt()}",
                    chart = entry,
                    spec = spec,
                    cliOutputPath = output,
                    cliConfigOverride = override.toString().takeIf { override.length() > 2 }.orEmpty(),
                    cliResultFile = resultFile,
                    cliJobId = jobId,
                    cliSkipExisting = skipExisting,
                )
                queue.enqueueTask(task)
                Log.i(TAG, "CLI 入队：$jobId ${entry.path} -> ${spec.width}x${spec.height}@${spec.fps}")
            } catch (err: Exception) {
                reject("参数或配置错误：${err.message ?: err.javaClass.simpleName}")
            }
        }
    }

    /**
     * 把预设快照（UI 键）换算成引擎配置 JSON，不改动用户当前配置与磁盘设置。
     */
    private fun presetEngineJson(context: Context, name: String, chartPath: String): JSONObject {
        if (RenderPresets.snapshot(context, name) == null) error("找不到预设：$name")
        val backup = HashMap(RenderConfigData.values)
        try {
            RenderConfigData.reset()
            val snap = RenderPresets.snapshot(context, name) ?: JSONObject()
            val keys = snap.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (RenderConfigData.values.containsKey(k)) RenderConfigData.values[k] = snap.get(k)
            }
            return JSONObject(RenderConfigData.engineJsonFor(chartPath, forExport = true))
        } finally {
            RenderConfigData.values.clear()
            RenderConfigData.values.putAll(backup)
        }
    }
}

/** 静态注册的广播入口，供 `am broadcast` 从 shell / Termux 触发。 */
class CliReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            // 只让应用把随机 token 同步到公共目录，不需要启动 Activity 或 root。
            CliBridge.ACTION_PING -> Thread { CliBridge.ensureToken(app) }.start()
            CliBridge.ACTION_RENDER -> Thread { CliBridge.handle(app, intent) }.start()
        }
    }
}
