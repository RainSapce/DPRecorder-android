package com.daogemm.dpr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import com.daogemm.dpr.MainActivity
import com.daogemm.dpr.QuadSurface
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.engine.EngineEvent
import com.daogemm.dpr.engine.EngineEvents
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportSpec
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.engine.PlayResult
import com.daogemm.dpr.engine.PlayState
import com.daogemm.dpr.settings.GameSettings
import org.json.JSONObject

/** 页面路由。用普通状态承载，不引 navigation-compose —— 层级只有四层，够用。 */
sealed interface Route {
    data object Render : Route
    data object Batch : Route
    data object Tasks : Route
    data object Home : Route
    data class Charts(val forRender: Boolean = false, val forBatch: Boolean = false) : Route
    data object Settings : Route
    data class Play(val entry: ChartEntry) : Route
    data class Result(val entry: ChartEntry, val result: PlayResult) : Route
}

/** 游玩期间由引擎推上来的实时状态，HUD 直接读它。 */
class PlaySession {
    var loading by mutableStateOf(false)
    var started by mutableStateOf(false)
    var info by mutableStateOf<EngineEvent.Loaded?>(null)
    var state by mutableStateOf(PlayState())
    var time by mutableStateOf(0f)
    var failed by mutableStateOf<String?>(null)
    /** 这次进谱面是「预览」还是「游玩」，决定要不要显示预览统计。 */
    var preview by mutableStateOf(false)

    fun reset() {
        loading = false
        started = false
        info = null
        state = PlayState()
        time = 0f
        failed = null
        preview = false
    }
}

/**
 * 应用根。
 *
 * 布局上刻意把 `QuadSurface` 放在 **Box 的最底层且常驻**：miniquad 的渲染线程绑定在
 * SurfaceView 的 Surface 上，View 一旦被移除就会收到 `surfaceDestroyed`，引擎跟着停。
 * 所以即使不在游玩页，它也一直在跑（画黑屏），Compose 界面盖在上面。
 */
@Composable
fun App(activity: MainActivity, repo: ChartRepository) {
    var route by remember { mutableStateOf<Route>(Route.Render) }
    val session = remember { PlaySession() }
    val context = LocalContext.current

    // DPR 渲染面板：工作配置与当前选中的谱面（对应桌面端 RenderView 的 workingConfig / chartPath）。
    var renderEntry by remember { mutableStateOf<ChartEntry?>(null) }
    LaunchedEffect(Unit) { RenderConfigData.load(context) }

    // 视频导出队列：单曲与批量共用，引擎同一时刻只渲一份谱面。
    val exportQueue = remember { ExportQueue(activity, context) }
    var exportEntry by remember { mutableStateOf<ChartEntry?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    /** 批量页选中的谱面，进谱面选择器时暂存。 */
    var batchSelection by remember { mutableStateOf<List<ChartEntry>>(emptyList()) }

    // 引擎事件：全局只收一份，按当前路由决定怎么处理。
    LaunchedEffect(Unit) {
        EngineEvents.events.collect { event ->
            when (event) {
                is EngineEvent.Loading -> session.loading = true
                is EngineEvent.Loaded -> session.info = event
                is EngineEvent.Started -> {
                    session.loading = false
                    session.started = true
                    exportQueue.onStarted(event.duration)
                }
                is EngineEvent.Tick -> {
                    session.time = event.time
                    session.state = event.state
                }
                is EngineEvent.Finished -> {
                    val playing = route as? Route.Play
                    if (playing != null) route = Route.Result(playing.entry, event.result)
                }
                // 引擎的暂停界面里点了「返回」：卸载谱面、回选歌页。
                is EngineEvent.Exited -> {
                    NativeEngine.unload()
                    session.reset()
                    if (route is Route.Play) route = Route.Charts(false)
                }
                is EngineEvent.Failed -> {
                    session.failed = event.message
                    exportQueue.onLoadFailed(event.message)
                }
                is EngineEvent.Warning -> Unit
                EngineEvent.Unloaded -> Unit
                is EngineEvent.ExportProgress -> exportQueue.onProgress(event.frame, event.total)
                EngineEvent.ExportDone -> exportQueue.onDone("")
                is EngineEvent.ExportError -> exportQueue.onDone(event.message)
            }
        }
    }

    BackHandler(enabled = route !is Route.Render && route !is Route.Home) {
        route = when (val r = route) {
            is Route.Play -> {
                NativeEngine.unload()
                session.reset()
                Route.Charts(false)
            }
            else -> Route.Render
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { QuadSurface(it) },
        )

        // 界面层。游玩页只叠 HUD，其余页整屏覆盖。
        AnimatedVisibility(
            visible = route !is Route.Play,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(Modifier.fillMaxSize().background(MaterialBackground)) {
                when (val r = route) {
                    Route.Render -> RenderPanelScreen(
                        chartName = renderEntry?.name,
                        activeTab = "渲染",
                        onTab = { tab ->
                            route = when (tab) {
                                "设置" -> Route.Settings
                                "批量" -> Route.Batch
                                "任务" -> Route.Tasks
                                else -> Route.Render
                            }
                        },
                        onPickChart = { route = Route.Charts(true) },
                        onPlay = { route = Route.Charts(false) },
                        onPreview = {
                            renderEntry?.let { entry ->
                                session.reset()
                                session.loading = true
                                session.preview = true
                                val ps = RenderConfigData.parseTime("previewStart")
                                val pe = RenderConfigData.parseTime("previewEnd")
                                NativeEngine.loadChart(
                                    entry.path,
                                    NativeEngine.GameMode.NORMAL,
                                    RenderConfigData.toEngineJson(JSONObject(GameSettings.load(context).toConfigJson())),
                                    if (ps == 0f) Float.NaN else ps,
                                    if (pe > ps) pe else Float.NaN,
                                )
                                route = Route.Play(entry)
                            } ?: run { route = Route.Charts(false) }
                        },
                        onRender = {
                            renderEntry?.let { entry ->
                                RenderConfigData.save(context)
                                exportEntry = entry
                                showExportDialog = true
                            } ?: run { route = Route.Charts(true) }
                        },
                        onTweakOffset = { route = Route.Settings },
                        showPlayButton = GameSettings.load(context).enablePlayButton,
                    )
                    Route.Batch -> BatchScreen(
                        selected = batchSelection,
                        onPick = { route = Route.Charts(forBatch = true) },
                        onRemove = { batchSelection = batchSelection - it },
                        onClear = { batchSelection = emptyList() },
                        onStart = { spec ->
                            RenderConfigData.save(context)
                            exportQueue.enqueue(batchSelection, spec, clearFirst = true)
                            route = Route.Tasks
                        },
                        onConfig = { route = Route.Render },
                        onTab = { tab -> route = when (tab) { "设置" -> Route.Settings; "任务" -> Route.Tasks; else -> Route.Render } },
                    )
                    Route.Tasks -> TasksScreen(
                        queue = exportQueue,
                        onTab = { tab -> route = when (tab) { "设置" -> Route.Settings; "批量" -> Route.Batch; else -> Route.Render } },
                        onBatch = { route = Route.Batch },
                    )
                    Route.Home -> HomeScreen(
                        onPlay = { route = Route.Charts(false) },
                        onSettings = { route = Route.Settings },
                    )
                    is Route.Charts -> ChartListScreen(
                        repo = repo,
                        multiSelect = r.forBatch,
                        selected = batchSelection,
                        onSelectionChange = { batchSelection = it },
                        onConfirm = { route = Route.Batch },
                        onBack = { route = if (r.forBatch) Route.Batch else Route.Render },
                        onPick = { entry ->
                            if (r.forRender) {
                                renderEntry = entry
                                route = Route.Render
                            } else {
                                session.reset()
                                session.loading = true
                                NativeEngine.loadChart(
                                    entry.path,
                                    NativeEngine.GameMode.NORMAL,
                                    RenderConfigData.toEngineJson(JSONObject(GameSettings.load(context).toConfigJson())),
                                    Float.NaN,
                                    Float.NaN,
                                )
                                route = Route.Play(entry)
                            }
                        },
                        onExport = { entry ->
                            exportEntry = entry
                            showExportDialog = true
                        },
                    )
                    Route.Settings -> SettingsScreen(
                        onBack = { route = Route.Render },
                        onTab = { tab -> route = when (tab) { "批量" -> Route.Batch; "任务" -> Route.Tasks; else -> Route.Render } },
                    )
                    is Route.Result -> ResultScreen(
                        entry = r.entry,
                        result = r.result,
                        onRetry = {
                            session.reset()
                            NativeEngine.restart()
                            route = Route.Play(r.entry)
                        },
                        onExit = {
                            NativeEngine.unload()
                            session.reset()
                            route = Route.Charts(false)
                        },
                    )
                    is Route.Play -> Unit
                }
            }
        }

        if (route is Route.Play) {
            val playing = route as Route.Play
            PlayScreen(
                entry = playing.entry,
                session = session,
                onBack = {
                    NativeEngine.unload()
                    session.reset()
                    route = Route.Charts(false)
                },
            )
        }
    }

    // 引擎失败时把信息挂到会话上，由游玩页显示；这里只保证异常不会静默丢掉。
    LaunchedEffect(session.failed) {
        session.failed?.let { android.util.Log.e("DPRecorder", "engine: $it") }
    }

    // 导出对话框：单曲导出走同一条队列
    if (showExportDialog && exportEntry != null) {
        ExportDialog(
            entry = exportEntry!!,
            queue = exportQueue,
            onStart = { spec ->
                RenderConfigData.save(context)
                exportQueue.enqueue(listOf(exportEntry!!), spec, clearFirst = true)
            },
            onDismiss = {
                if (exportQueue.running) exportQueue.cancelActive()
                showExportDialog = false
                exportEntry = null
                NativeEngine.unload()
                session.reset()
            },
        )
    }
}

/** 除游玩页之外的通用底色（与引擎主题同一份 `--phi-bg-page`）。 */
val MaterialBackground = Phi.BgPage
