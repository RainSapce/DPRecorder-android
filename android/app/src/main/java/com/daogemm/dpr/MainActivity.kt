package com.daogemm.dpr

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.engine.EngineHost
import com.daogemm.dpr.settings.GameSettings
import com.daogemm.dpr.ui.App
import com.daogemm.dpr.ui.AppTheme
import kotlinx.coroutines.launch
import quad_native.QuadNative

/**
 * 宿主 Activity。
 *
 * 与上一版最大的区别是**界面不再由引擎绘制**：这里只准备运行环境、把 Compose 树挂起来，
 * 然后在底下挂一个常驻的 `QuadSurface` 给 Rust 渲染谱面。菜单、设置、结算全部是 Compose。
 *
 * 启动顺序有硬性要求（见 prpr-miniquad 的 `Java_quad_1native_QuadNative_activityOnCreate`）：
 * `initializeContext` → `setDataPath / setTempDir / setDpi` → `activityOnCreate`。
 * 后者会立刻 spawn 渲染线程，晚一步设置这些目录，引擎就会读到空路径。
 */
class MainActivity : ComponentActivity(), SensorEventListener {

    private var sensorManager: SensorManager? = null
    private var gyroSensor: Sensor? = null
    private var accelSensor: Sensor? = null

    /**
     * 当前是否正和编辑器并排（编辑器占右边 3/4）。
     *
     * 打开时主界面只剩 1/4 宽，标题栏、左栏那些在 200dp 里根本放不下 —— App 会用这个
     * 标志切到「窄版」版式（只留草稿列表）。值由 `SplitController.splitInfoList` 推上来，
     * 所以用户从「最近任务」把编辑器划掉、或者按返回关掉时也会自动回到正常版式。
     */
    private var embedded by mutableStateOf(false)

    /**
     * 从别的应用「用 DPR 打开」或「分享到 DPR」送进来的文件。
     *
     * 只放这儿、不在 Activity 里处理：文件要按扩展名分派（谱面包 → 渲染页，`.mc`/`.mcz` →
     * Malody 导入页），而那两件事都属于 Compose 那一层的路由。App 取走之后调
     * [consumeIncoming] 清空，避免重组时又处理一遍。
     */
    var incoming by mutableStateOf<android.net.Uri?>(null)
        private set

    /** 命令行入口与服务共用引擎宿主里的唯一导出队列。 */
    val exportQueue: com.daogemm.dpr.engine.ExportQueue
        get() = EngineHost.queue

    fun consumeIncoming() {
        incoming = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        applyPreviewFullscreen()

        // 0) 引擎宿主与导出队列（可能被 CliRenderService 提前附着，attach 幂等）。
        //    ndk-context、rustls 校验器、setDataPath、渲染线程都在 EngineHost.attach 里按顺序就绪。
        instance = this
        val queue = EngineHost.attach(this)

        // 1) 传感器（引擎侧不注册 Android 传感器，只在有事件时被喂数据）。
        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        // 3) 界面
        val repo = ChartRepository(this)
        setContent {
            AppTheme {
                App(this, repo, queue, embedded = embedded)
            }
        }

        // 4) 跟踪「是否正在和编辑器并排」。分屏状态是系统推的，不是我们记的：
        //    编辑器被系统收回 / 用户关掉时这里会收到空列表，版式自动回到正常宽度。
        lifecycleScope.launch {
            runCatching {
                androidx.window.embedding.SplitController.getInstance(this@MainActivity)
                    .splitInfoList(this@MainActivity)
                    .collect { infos -> embedded = infos.isNotEmpty() }
            }.onFailure { Log.w(TAG, "splitInfoList 不可用：${it.message}") }
        }

        // 6) 冷启动就是「用 DPR 打开某个谱面」的情形
        incoming = intentUri(intent)
    }

    /** 应用已经在运行时又被送进来一个文件（分享 / 再次「打开方式」）。 */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentUri(intent)?.let { incoming = it }
    }

    /** 从 VIEW / SEND 意图里取那份文件；没有就返回 null。 */
    private fun intentUri(intent: android.content.Intent?): android.net.Uri? {
        if (intent == null) return null
        return when (intent.action) {
            android.content.Intent.ACTION_VIEW -> intent.data
            android.content.Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val stream = if (android.os.Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
                } else {
                    intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
                }
                stream
            }
            else -> null
        }
    }

    override fun onStart() {
        super.onStart()
        // 规则要在 STARTED 之后注册，见 SplitLayout 里的说明
        SplitLayout.register(this)
    }

    override fun onResume() {
        super.onResume()
        // 用户刚授予「所有文件访问权限」时补写 CLI token，让 dpr 命令不用重启即可连接。
        com.daogemm.dpr.engine.CliBridge.ensureToken(this)
        applyPreviewFullscreen()
        QuadNative.activityOnResume()
        QuadNative.libActivityOnResume()
        sensorManager?.let { sm ->
            gyroSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    override fun onPause() {
        sensorManager?.unregisterListener(this)
        // 导出是离屏渲染：切到后台要继续跑（前台服务保活、通知栏显示进度），
        // 所以这时候**不能**让引擎进暂停。普通游玩切出去照旧暂停。
        if (!com.daogemm.dpr.engine.ExportQueue.isExporting) {
            QuadNative.libActivityOnPause()
        }
        QuadNative.activityOnPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyPreviewFullscreen()
        QuadNative.libActivityOnWindowFocusChanged(hasFocus)
    }

    /** 排查用：谁会在一秒内把 Activity 关掉？把调用栈打出来。 */
    override fun finish() {
        Log.e(TAG, "finish() called", Throwable("finish caller"))
        super.finish()
    }

    override fun onDestroy() {
        Log.e(TAG, "onDestroy")
        if (instance === this) instance = null
        // 还有导出在跑时，EngineHost.detach 会拉起 CliRenderService 接管引擎，不会销毁上下文。
        EngineHost.detach(this)
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    /** 设置页「预览全屏」：关掉后显示系统栏，开着则隐藏。设置页改完立即调用。 */
    fun applyPreviewFullscreen() {
        if (GameSettings.load(this).previewFullscreen) hideSystemBars() else showSystemBars()
    }

    // ------------------------------------------------------------------
    // 引擎 → Kotlin 的回调
    // ------------------------------------------------------------------

    /**
     * 引擎状态回报。**方法名与签名不能改**：Rust 侧按 `onEngineMessage(Ljava/lang/String;)V`
     * 查方法（见 `DPS/dps-android/src/lib.rs::deliver`）。
     */
    fun onEngineMessage(json: String) = EngineHost.onEngineMessage(json)

    // ------------------------------------------------------------------
    // 视频导出回调（Rust → Kotlin）
    // ------------------------------------------------------------------

    /**
     * 引擎每渲好一帧就调这里。**方法名与签名不能改**：
     * Rust 侧按 `onExportFrame([BII)V` 查方法（见 `DPS/dps-android/src/export.rs`）。
     */
    fun onExportFrame(yuv: ByteArray, frame: Int, total: Int) = EngineHost.onExportFrame(yuv, frame, total)

    /**
     * 导出结束（正常完成 / 出错 / 取消）。`reason` 为空串表示正常完成。
     * **方法名与签名不能改**：Rust 侧按 `onExportDone(Ljava/lang/String;)V` 查方法。
     */
    fun onExportDone(reason: String) = EngineHost.onExportDone(reason)

    /**
     * 由 UI 层调用：开始导出。`output` 是**无声**视频的临时文件，音乐与打击音由导出收尾那一步
     * （`AudioMux`）混进去，最终才落相册。
     *
     * @param sfxWav 打击音轨的落地路径：引擎开渲前按谱面音头离线合成这条 wav。
     */
    fun beginExport(
        width: Int, height: Int, fps: Int, durationSec: Float,
        output: java.io.File, mime: String, quality: Int,
        codecName: String = "", sfxWav: String = "",
    ) = EngineHost.beginExport(width, height, fps, durationSec, output, mime, quality, codecName, sfxWav)

    /** 由 UI 层调用：取消导出。 */
    fun abortExport() = EngineHost.abortExport()

    /**
     * miniquad 的 `native_display.set_fullscreen` 会按 `setFullScreen(Z)V` 找这个方法。
     * 安卓上全屏就是隐系统栏，窗口本身始终是满屏的。
     */
    @Suppress("unused")
    fun setFullScreen(fullscreen: Boolean) {
        if (fullscreen) hideSystemBars() else showSystemBars()
    }

    // ------------------------------------------------------------------
    // 传感器
    // ------------------------------------------------------------------

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> QuadNative.updateGyroScope(
                event.values[0], event.values[1], event.values[2], event.timestamp,
            )

            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val roll = Math.atan2((-x).toDouble(), Math.sqrt((y * y + z * z).toDouble())).toFloat()
                val pitch = Math.atan2(y.toDouble(), Math.sqrt((x * x + z * z).toDouble())).toFloat()
                QuadNative.updateGravity(roll, pitch, 0f)
            }

            else -> Log.d(TAG, "unhandled sensor ${event.sensor.name}")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val TAG = "DPRecorder"

        /** 供 CliReceiver 在冷启动后拿到宿主与导出队列。 */
        @Volatile
        var instance: MainActivity? = null
    }
}
