package com.daogemm.dpr.engine

import android.content.Context
import android.util.Log
import com.daogemm.dpr.CliRenderService
import com.daogemm.dpr.MainActivity
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import quad_native.QuadNative
import java.io.File

/** 引擎导出宿主：MainActivity 与 CliRenderService 共用同一套实现。 */
interface ExportHost {
    fun beginExport(
        width: Int, height: Int, fps: Int, durationSec: Float,
        output: File, mime: String, quality: Int,
        codecName: String = "", sfxWav: String = "",
    )

    fun abortExport()
}

/**
 * 引擎与导出队列的进程级宿主（R01）。
 *
 * 之前只有 [MainActivity] 持有引擎上下文与 [ExportQueue]，CLI 广播冷启动时只能尝试
 * `startActivity`，会被 Android 10+ 的后台 Activity 启动限制（BAL）拦掉。现在把宿主
 * 提到对象作用域，由 [CliRenderService] 前台服务或 Activity 附着：
 *  * CLI 冷启动 → `startForegroundService` 拉起服务，服务 attach 引擎，不弹界面；
 *  * 用户打开 App → Activity attach 同一个宿主，复用同一条导出队列；
 *  * 引擎事件由这里唯一收件并驱动队列，UI 打开与否都不影响导出推进。
 *
 * Rust 侧所有回调（`onEngineMessage` / `onExportFrame` / `onExportDone`）都通过
 * `ndk_context` 里保存的那个 Context 按方法名查找，所以 Activity 和服务都把回调
 * 原样转给这里。
 */
object EngineHost : ExportHost {
    private const val TAG = "DPR-EngineHost"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var host: Context? = null
    @Volatile
    private var initialized = false
    @Volatile
    private var collectorStarted = false
    private var encoder: VideoEncoder? = null
    private var _queue: ExportQueue? = null

    /** 供 UI 与服务访问的唯一导出队列；必须先 [attach]。 */
    val queue: ExportQueue
        get() = _queue ?: error("引擎宿主尚未 attach")

    fun queueIfReady(): ExportQueue? = _queue

    /** 还有导出任务或编码器未收尾时为 true；服务据此决定何时退出前台。 */
    fun isBusy(): Boolean = _queue?.running == true || encoder != null

    /** 当前宿主是否就是 [who]。 */
    fun isHost(who: Context): Boolean = host === who

    /**
     * 附着引擎宿主。重复调用是幂等的：已经初始化时只更新 Kotlin 侧 host 引用，
     * 不会重建 ndk_context / GL 引擎，避免打断正在跑的导出。
     */
    @Synchronized
    fun attach(context: Context): ExportQueue {
        val app = context.applicationContext
        if (!initialized) {
            NativeEngine.ensureLoaded()
            NativeEngine.warmUp()
            CliBridge.ensureToken(app)

            // 顺序与 MainActivity 原版一致：initializeContext → setDataPath/...
            // → activityOnCreate（后者会立刻 spawn 渲染线程）。
            QuadNative.initializeContext(context)
            val dataRoot = app.getExternalFilesDir(null) ?: app.filesDir
            QuadNative.setDataPath(dataRoot.absolutePath)
            QuadNative.setTempDir(app.cacheDir.absolutePath)
            QuadNative.setDpi(app.resources.displayMetrics.densityDpi)
            QuadNative.activityOnCreate(context)
            NativeEngine.startReporting()
            initialized = true
            Log.i(TAG, "引擎宿主就绪：${context.javaClass.simpleName}")
        }
        host = context
        if (_queue == null) _queue = ExportQueue(this, app)
        if (!collectorStarted) {
            collectorStarted = true
            scope.launch {
                EngineEvents.events.collect { event ->
                    val q = _queue ?: return@collect
                    when (event) {
                        is EngineEvent.Started -> q.onStarted(event.duration, event.offset)
                        is EngineEvent.Failed -> q.onLoadFailed(event.message)
                        is EngineEvent.ExportProgress -> q.onProgress(event.frame, event.total)
                        EngineEvent.ExportDone -> q.onDone("")
                        is EngineEvent.ExportError -> q.onDone(event.message)
                        else -> Unit
                    }
                }
            }
        }
        return _queue!!
    }

    /** 宿主（Activity / 服务）销毁时调用；仍有导出在跑就交给 [CliRenderService] 接管。 */
    @Synchronized
    fun detach(context: Context) {
        if (host !== context) return
        host = null
        if (isBusy()) {
            // Activity 被关时仍有导出在跑：交给前台服务保活；服务自身退出则不重启自己。
            if (context is MainActivity) CliRenderService.start(context.applicationContext)
            return
        }
        release()
    }

    @Synchronized
    private fun release() {
        if (!initialized) return
        QuadNative.libActivityOnDestroy()
        QuadNative.activityOnDestroy()
        QuadNative.releaseContext()
        initialized = false
        collectorStarted = false
        encoder = null
    }

    override fun beginExport(
        width: Int, height: Int, fps: Int, durationSec: Float,
        output: File, mime: String, quality: Int,
        codecName: String, sfxWav: String,
    ) {
        val enc = VideoEncoder(width, height, fps, output, mime, quality, codecName)
        enc.start()
        encoder = enc
        NativeEngine.startExport(width, height, fps.toFloat(), durationSec, sfxWav)
    }

    override fun abortExport() {
        NativeEngine.cancelExport()
    }

    /** 由宿主对象的 `onEngineMessage(String)` 转发（方法名是 JNI 硬约定）。 */
    fun onEngineMessage(json: String) {
        val ctx = host
        if (ctx != null && GameSettings.load(ctx).printStderr) {
            Log.i(MainActivity.TAG, "engine: ${json.take(400)}")
        }
        EngineEvents.emit(json)
    }

    /** 由宿主对象的 `onExportFrame([BII)V` 转发。 */
    fun onExportFrame(yuv: ByteArray, frame: Int, total: Int) {
        encoder?.feedFrame(yuv, frame)
    }

    /** 由宿主对象的 `onExportDone(Ljava/lang/String;)V` 转发。 */
    fun onExportDone(reason: String) {
        Log.i(MainActivity.TAG, "export done: '$reason'")
        // 不能因 encoder 为空就 return：那会让 ExportQueue 永远停在 RUNNING。
        val enc = encoder
        encoder = null
        if (enc != null) {
            if (reason.isEmpty()) enc.finish() else enc.release()
        }
        EngineEvents.emit(
            if (reason.isEmpty()) {
                JSONObject().put("type", "export_done").toString()
            } else {
                JSONObject().put("type", "export_error").put("message", reason).toString()
            },
        )
    }
}
