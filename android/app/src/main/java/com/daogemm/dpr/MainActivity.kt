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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.engine.EngineEvents
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.settings.GameSettings
import com.daogemm.dpr.ui.App
import com.daogemm.dpr.ui.AppTheme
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        applyPreviewFullscreen()

        // 0) JNI 上下文：ndk-context（VM + Activity 全局引用）与 rustls 的证书校验器都在这步
        //    初始化，`setDataPath` 内部就会用到，必须先于其他 native 调用。
        NativeEngine.ensureLoaded()
        NativeEngine.warmUp()
        Log.i(TAG, "initializeContext ->")
        QuadNative.initializeContext(this)
        Log.i(TAG, "initializeContext <-")

        // 1) 运行环境。数据根用**外部**私有目录：appendant/ 皮肤包要用户自己往里放，
        //    内部目录 adb 也够不着。
        val dataRoot = getExternalFilesDir(null) ?: filesDir
        QuadNative.setDataPath(dataRoot.absolutePath)
        QuadNative.setTempDir(cacheDir.absolutePath)
        QuadNative.setDpi(resources.displayMetrics.densityDpi)

        // 2) 传感器（引擎侧不注册 Android 传感器，只在有事件时被喂数据）。
        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        // 3) 界面
        val repo = ChartRepository(this)
        setContent {
            AppTheme {
                App(this, repo)
            }
        }

        // 4) 引擎：内部 spawn 渲染线程，本调用很快返回。画面等 SurfaceView 建好 surface。
        QuadNative.activityOnCreate(this)
        NativeEngine.startReporting()
    }

    override fun onResume() {
        super.onResume()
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
        QuadNative.libActivityOnPause()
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
        QuadNative.libActivityOnDestroy()
        QuadNative.activityOnDestroy()
        QuadNative.releaseContext()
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
    fun onEngineMessage(json: String) {
        // 「打印错误到日志」开关：关掉后不在 logcat 里刷每一帧状态。
        if (com.daogemm.dpr.settings.GameSettings.load(this).printStderr) {
            Log.i(TAG, "engine: ${json.take(400)}")
        }
        EngineEvents.emit(json)
    }

    // ------------------------------------------------------------------
    // 视频导出回调（Rust → Kotlin）
    // ------------------------------------------------------------------

    /** 当前正在工作的编码器；导出结束 / 取消后置 null。 */
    private var videoEncoder: com.daogemm.dpr.engine.VideoEncoder? = null

    /**
     * 引擎每渲好一帧就调这里。**方法名与签名不能改**：
     * Rust 侧按 `onExportFrame([BII)V` 查方法（见 `DPS/dps-android/src/export.rs`）。
     */
    fun onExportFrame(yuv: ByteArray, frame: Int, total: Int) {
        val enc = videoEncoder ?: return
        enc.feedFrame(yuv, frame)
    }

    /**
     * 导出结束（正常完成 / 出错 / 取消）。`reason` 为空串表示正常完成。
     * **方法名与签名不能改**：Rust 侧按 `onExportDone(Ljava/lang/String;)V` 查方法。
     */
    fun onExportDone(reason: String) {
        Log.i(TAG, "export done: '$reason'")
        val enc = videoEncoder ?: return
        videoEncoder = null
        if (reason.isEmpty()) {
            enc.finish()
        } else {
            enc.release()
        }
        // 通知 UI 层
        com.daogemm.dpr.engine.EngineEvents.emit(
            if (reason.isEmpty()) """{"type":"export_done"}"""
            else """{"type":"export_error","message":"$reason"}"""
        )
    }

    /** 由 UI 层调用：开始导出。`pfd` 是 MediaStore 的写入句柄。 */
    fun beginExport(
        width: Int, height: Int, fps: Int, durationSec: Float,
        pfd: android.os.ParcelFileDescriptor, mime: String, quality: Int,
        codecName: String = "",
    ) {
        val enc = com.daogemm.dpr.engine.VideoEncoder(width, height, fps, pfd.fileDescriptor, mime, quality, codecName)
        enc.start()
        videoEncoder = enc
        com.daogemm.dpr.engine.NativeEngine.startExport(width, height, fps.toFloat(), durationSec)
    }

    /** 由 UI 层调用：取消导出。 */
    fun abortExport() {
        com.daogemm.dpr.engine.NativeEngine.cancelExport()
    }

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

    private companion object {
        const val TAG = "DPRecorder"
    }
}
