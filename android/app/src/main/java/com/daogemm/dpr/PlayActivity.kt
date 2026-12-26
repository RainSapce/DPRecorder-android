package com.daogemm.dpr

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.EngineEvent
import com.daogemm.dpr.engine.EngineEvents
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.settings.GameSettings
import com.daogemm.dpr.ui.AppTheme
import com.daogemm.dpr.ui.PlayScreen
import com.daogemm.dpr.ui.PlaySession
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import quad_native.QuadNative
import java.io.File

/**
 * 游玩 / 预览页，跑在**独立进程**（manifest 里 `android:process=":play"`）。
 *
 * 为什么单独开进程：主进程的引擎实例负责离线导出（`Cmd::Export` 占着同一个 `Main` /
 * GL 上下文，导出中会拒绝再装载谱面）。独立进程各有一份 `dps_engine` 的静态状态、
 * 渲染线程和 EGL 上下文，所以导出照常跑的同时，这里能再起一份引擎进谱面游玩 / 预览 ——
 * 对应桌面端 `render` / `play` 各自 `spawn_exe()` 一个子进程的做法。
 *
 * 启动顺序与 [MainActivity] 的硬性要求一致：
 * `initializeContext` → `setDataPath / setTempDir / setDpi` → `activityOnCreate`。
 * 唯一的区别是 Activity 换成了自己，JNI 状态回报会打到本进程的 [onEngineMessage]。
 */
class PlayActivity : ComponentActivity(), SensorEventListener {

    private var sensorManager: SensorManager? = null
    private var gyroSensor: Sensor? = null
    private var accelSensor: Sensor? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        applyPreviewFullscreen()

        // 0) JNI 上下文：本进程的 ndk-context（VM + 本 Activity 全局引用）与 rustls 证书校验器。
        NativeEngine.ensureLoaded()
        NativeEngine.warmUp()
        QuadNative.initializeContext(this)

        // 1) 运行环境。数据根与主进程一致（外部私有目录：曲绘 / 谱面 / 皮肤包都在这）；
        //    临时目录用单独子目录，和主进程导出用的 cacheDir 临时文件不打架。
        val dataRoot = getExternalFilesDir(null) ?: filesDir
        QuadNative.setDataPath(dataRoot.absolutePath)
        val playTemp = File(cacheDir, "play").apply { mkdirs() }
        QuadNative.setTempDir(playTemp.absolutePath)
        QuadNative.setDpi(resources.displayMetrics.densityDpi)

        // 2) 传感器（和主进程同一套：引擎不自己注册传感器，只在有事件时被喂数据）。
        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        // 3) 界面
        val entry = entryFromIntent(intent)
        val configJson = intent?.getStringExtra(EXTRA_CONFIG_JSON)
        val preview = intent?.getBooleanExtra(EXTRA_PREVIEW, false) ?: false
        setContent {
            AppTheme {
                PlayRoot(
                    entry = entry,
                    configJson = configJson,
                    preview = preview,
                    onFinish = {
                        NativeEngine.unload()
                        this@PlayActivity.finish()
                    },
                )
            }
        }

        // 4) 引擎：本进程内部 spawn 渲染线程，等 `QuadSurface` 的 surface 建好。
        QuadNative.activityOnCreate(this)
        NativeEngine.startReporting()
    }

    private fun entryFromIntent(intent: Intent?): ChartEntry {
        val path = intent?.getStringExtra(EXTRA_PATH).orEmpty()
        return ChartEntry(
            path = path,
            name = intent?.getStringExtra(EXTRA_NAME).orEmpty(),
            charter = "",
            difficulty = "",
            level = "",
            illustrationPath = null,
            isZip = path.endsWith(".zip", ignoreCase = true),
        )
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

    override fun onDestroy() {
        QuadNative.libActivityOnDestroy()
        QuadNative.activityOnDestroy()
        QuadNative.releaseContext()
        super.onDestroy()
        // miniquad 的 `activityOnCreate` 一个进程只该跑一次：它会 spawn 本进程的 GL 渲染线程，
        // 引擎的静态状态 / 命令队列也跟着那份初始化走。PlayActivity 每次退出都会 finish，
        // 若进程被系统缓存下来，下次进来再调 `activityOnCreate` 就会在同一进程里起第二份引擎。
        // 所以结束时直接把 `:play` 进程收掉，下一次游玩拿到的是干净进程。
        android.os.Process.killProcess(android.os.Process.myPid())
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

    /** 与主进程一致：设置页「预览全屏」开着就隐系统栏。 */
    private fun applyPreviewFullscreen() {
        if (GameSettings.load(this).previewFullscreen) hideSystemBars() else showSystemBars()
    }

    /**
     * 引擎状态回报。**方法名与签名不能改**：Rust 侧按 `onEngineMessage(Ljava/lang/String;)V`
     * 在 ndk-context 里那个 Activity（也就是本 Activity）上查这个方法（见 `dps-android/src/lib.rs::deliver`）。
     */
    fun onEngineMessage(json: String) {
        if (GameSettings.load(this).printStderr) {
            Log.i(TAG, "engine: ${json.take(400)}")
        }
        EngineEvents.emit(json)
    }

    /** miniquad 的 `native_display.set_fullscreen` 按 `setFullScreen(Z)V` 找这个方法。 */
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
        private const val TAG = "DPRecorder-Play"
        private const val EXTRA_PATH = "dpr.play.path"
        private const val EXTRA_NAME = "dpr.play.name"
        private const val EXTRA_CONFIG_JSON = "dpr.play.config"
        private const val EXTRA_PREVIEW = "dpr.play.preview"

        /**
         * 由主进程（`App.kt`）构造的启动意图：谱面路径 + 已经算好的引擎配置 JSON。
         *
         * 配置在主进程按当时选中的谱面 / 设置算好再传过来（`RenderConfigData.playEngineJsonFor`），
         * 本进程不碰 SharedPreferences 里的渲染参数，免得两处逻辑走偏。
         */
        fun intent(context: Context, entry: ChartEntry, configJson: String, preview: Boolean): Intent =
            Intent(context, PlayActivity::class.java)
                .putExtra(EXTRA_PATH, entry.path)
                .putExtra(EXTRA_NAME, entry.name)
                .putExtra(EXTRA_CONFIG_JSON, configJson)
                .putExtra(EXTRA_PREVIEW, preview)
    }
}

/**
 * 游玩页宿主：`QuadSurface` 常驻最底层（引擎往它上面画加载页 / 谱面 / 结算页），
 * Compose 只叠 HUD 和装载遮罩 —— 和以前主进程里的 `App` 一样，只是现在独占本进程的引擎。
 */
@Composable
private fun PlayRoot(
    entry: ChartEntry,
    configJson: String?,
    preview: Boolean,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val session = remember { PlaySession().also { it.preview = preview } }

    // 先订阅再装载：`loading` / `loaded` / `loading_page` 可能在 `loadChart` 之后马上回报，
    // 订阅晚一步就会丢掉（SharedFlow 没有 replay），界面永远停在「正在加载谱面…」。
    // 用 UNDISPATCHED 让收集协程在调用 loadChart 之前就完成订阅。
    LaunchedEffect(Unit) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            EngineEvents.events.collect { event ->
                when (event) {
                    is EngineEvent.Loading -> session.loading = true
                    is EngineEvent.Loaded -> session.info = event
                    // 引擎自己的加载页（原版 LoadingScene）已经压进场景栈：撤掉 Compose
                    // 这层不透明遮罩，后面加载页 / 谱面 / 结算页全部由引擎绘制。
                    is EngineEvent.LoadingPage -> {
                        session.loading = false
                        session.shell = true
                    }
                    // 交互游玩走原版场景栈，引擎不会报离线导出专用的 `started`（时长事件）；
                    // 第一条 `state`（每 100ms 一次）只会在 GameScene 建好后发出，拿它当
                    // 「谱面已经进到游玩阶段」：撤掉遮罩，并让返回键改为唤出暂停界面。
                    is EngineEvent.Started -> {
                        session.loading = false
                        session.started = true
                    }
                    is EngineEvent.Tick -> {
                        session.started = true
                        session.time = event.time
                        session.state = event.state
                    }
                    is EngineEvent.Finished -> session.finished = true
                    // 暂停界面里点了「返回」，或结算页点了「继续」：卸载谱面、关掉本页。
                    is EngineEvent.Exited -> onFinish()
                    is EngineEvent.Failed -> {
                        session.loading = false
                        session.failed = event.message
                        // 已经在谱面里出错（不是装载阶段）：引擎画面不可用，提示后直接退出；
                        // 装载阶段的失败留在 `session.failed`，由 PlayScreen 的遮罩显示「返回」。
                        if (session.shell || session.started) {
                            android.widget.Toast.makeText(
                                context,
                                "加载失败：${event.message.take(120)}",
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                            onFinish()
                        }
                    }
                    is EngineEvent.Warning -> Unit
                    EngineEvent.Unloaded -> Unit
                    else -> Unit
                }
            }
        }
        NativeEngine.loadChart(
            entry.path,
            NativeEngine.GameMode.NORMAL,
            configJson,
            Float.NaN,
            Float.NaN,
            nativeUi = true,
        )
    }

    // 返回键：游玩中唤出引擎自己的暂停界面；结算页 / 装载未完成时按返回等于退出。
    BackHandler(enabled = true) {
        when {
            session.finished || !session.started -> onFinish()
            else -> NativeEngine.pause()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { QuadSurface(it) },
        )
        PlayScreen(entry = entry, session = session, onBack = onFinish)
    }
}
