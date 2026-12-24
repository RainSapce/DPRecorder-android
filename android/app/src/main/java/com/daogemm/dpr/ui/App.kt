package com.daogemm.dpr.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.daogemm.dpr.MainActivity
import com.daogemm.dpr.QuadSurface
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.chart.ChartRepository
import com.daogemm.dpr.chart.IncomingFile
import com.daogemm.dpr.engine.EngineEvent
import com.daogemm.dpr.engine.EngineEvents
import com.daogemm.dpr.engine.ExportQueue
import com.daogemm.dpr.engine.ExportSpec
import com.daogemm.dpr.engine.NativeEngine
import com.daogemm.dpr.engine.PlayResult
import com.daogemm.dpr.engine.PlayState
import com.daogemm.dpr.settings.GameSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 这次点系统文件选择器，是为了「配渲染」还是「直接开玩」。 */
private enum class PickFor { Render, Play }

/** 页面路由。用普通状态承载，不引 navigation-compose —— 层级只有四层，够用。 */
sealed interface Route {
    data object Render : Route
    data object Batch : Route
    data object Tasks : Route
    data object Home : Route
    data object Settings : Route
    data class Play(val entry: ChartEntry) : Route

    // ── Editor（DPE）那一条线，与桌面端 `router/index.ts` 的四条路由一一对应 ──
    /** 编辑窗口：草稿列表。 */
    data object ChartEdit : Route
    /** 谱面修改：勾谱面 + 选修改类别，生成新谱面。 */
    data object ChartMod : Route
    /** 噪域播放器：按噪域网格把视频重画一遍。 */
    data object NoisePlayer : Route
    /** Malody 导入：`.mc` / `.pez` 转成 Phira 谱面。 */
    data object MalodyImport : Route
    /** 分数计算器：按目标分数反推判定策略，写成新谱面包（1.4.0）。 */
    data object ScoreCalc : Route
    /** Berry Melody 转谱（1.4.0）。 */
    data object BerryImport : Route
    /** Project SEKAI 转谱（1.4.0）。 */
    data object PjskImport : Route
    /** Riztime 合并：把 Rizline 的挑战时段与主题色写进 Phigros 谱面（上游 2026-12）。 */
    data object RiztimeMerge : Route
}

/** 游玩期间由引擎推上来的实时状态，HUD 直接读它。 */
class PlaySession {
    var loading by mutableStateOf(false)
    var started by mutableStateOf(false)
    var info by mutableStateOf<EngineEvent.Loaded?>(null)
    var state by mutableStateOf(PlayState())
    var time by mutableStateOf(0f)
    var failed by mutableStateOf<String?>(null)
    /** 这一局已经跑完、引擎压着结算页。此时按返回没有再可暂停的东西，直接退出。 */
    var finished by mutableStateOf(false)
    /** 这次进谱面是「预览」还是「游玩」，决定要不要显示预览统计。 */
    var preview by mutableStateOf(false)

    fun reset() {
        loading = false
        started = false
        info = null
        state = PlayState()
        time = 0f
        failed = null
        finished = false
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
fun App(activity: MainActivity, repo: ChartRepository, embedded: Boolean = false) {
    var route by remember { mutableStateOf<Route>(Route.Render) }
    val session = remember { PlaySession() }
    val context = LocalContext.current

    // 编辑器开在右边 3/4 时，左边这 1/4 应该就是「正在编哪份草稿」的列表 ——
    // 不管用户之前停在哪一页，第一次并排就切过去（之后他自己点别处不再强行拽回来）。
    LaunchedEffect(embedded) {
        if (embedded) route = Route.ChartEdit
    }

    // DPR 渲染面板：工作配置与当前选中的谱面（对应桌面端 RenderView 的 workingConfig / chartPath）。
    var renderEntry by remember { mutableStateOf<ChartEntry?>(null) }
    // 必须同步加载：渲染页各字段用 remember 在首次组合时取值，若用 LaunchedEffect 异步
    // 加载，控件会先显示默认值，用户看到的开关状态与真正发给引擎的值不一致（像「关不掉」）。
    remember { RenderConfigData.load(context) }
    // 排查用：把真正发给引擎的那份 JSON 打出来（logcat 过滤 DPR-CFG）。
    remember {
        runCatching {
            android.util.Log.i(
                "DPR-CFG",
                RenderConfigData.toEngineJson(JSONObject(GameSettings.load(context).toConfigJson())),
            )
        }
    }

    // 视频导出队列：单曲与批量共用，引擎同一时刻只渲一份谱面。
    val exportQueue = remember { ExportQueue(activity, context) }

    // 通知栏的「取消」直接落到当前队列上（队列是 per-composition 的，所以在这里挂）
    androidx.compose.runtime.DisposableEffect(exportQueue) {
        com.daogemm.dpr.RenderService.onCancel = { exportQueue.cancelActive() }
        onDispose { com.daogemm.dpr.RenderService.onCancel = null }
    }
    /**
     * 已经投给引擎、等它把「加载页」压进场景栈的那张谱面。
     *
     * 和旧的「点一下就切到 Play」不同：曲绘解码要几百毫秒，那段时间画面本来是黑的。
     * 原版是选歌页一直挂着，等加载页准备好了才盖上，所以这里等引擎回报后再切路由。
     */
    var pendingPlay by remember { mutableStateOf<ChartEntry?>(null) }
    /** 批量页选中的谱面。 */
    var batchSelection by remember { mutableStateOf<List<ChartEntry>>(emptyList()) }

    val scope = rememberCoroutineScope()
    // 系统的文件选择器是唯一入口：没有谱面库列表，选完即用
    var pickFor by remember { mutableStateOf(PickFor.Render) }

    /** 把一张谱面交给引擎，等它把加载页压进场景栈后才切到游玩页。 */
    fun startPlay(entry: ChartEntry) {
        session.reset()
        session.loading = true
        session.preview = false
        pendingPlay = entry
        NativeEngine.loadChart(
            entry.path,
            NativeEngine.GameMode.NORMAL,
            RenderConfigData.playEngineJsonFor(entry.path, autoplay = false, settings = GameSettings.load(context)),
            Float.NaN,
            Float.NaN,
        )
    }

    fun toast(message: String) {
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
    }

    val chartPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { repo.take(uri) } }
            result.fold(
                onSuccess = { entry ->
                    if (pickFor == PickFor.Render) {
                        renderEntry = entry
                        route = Route.Render
                    } else {
                        startPlay(entry)
                    }
                },
                onFailure = { toast(it.message ?: "读不出这份谱面") },
            )
        }
    }

    fun pickOne(forRender: Boolean) {
        // 导出和游玩共用同一个引擎实例；导出中打开谱面（文件选择器 → 装载 → 曲绘解码）
        // 会和批量渲染抢 CPU/内存，实测能把 launcher3 卡爆。直接拦在这里，等渲染完再选。
        if (exportQueue.running) {
            toast("正在渲染，请等渲染完成后再打开谱面")
            return
        }
        pickFor = if (forRender) PickFor.Render else PickFor.Play
        chartPicker.launch(arrayOf("*/*"))
    }

    val batchPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val taken = withContext(Dispatchers.IO) {
                uris.mapNotNull { runCatching { repo.take(it) }.getOrNull() }
            }
            if (taken.isEmpty()) {
                toast("这些文件里没有能读的谱面")
                return@launch
            }
            batchSelection = (batchSelection + taken).distinctBy { it.path }
            route = Route.Batch
        }
    }

    /**
     * 别的应用「用 DPR 打开 / 分享到 DPR」进来的文件。
     *
     * 谱面包（.zip/.pez）直接当这次要用的谱面；`.mc` / `.mcz` 是 Malody 格式，送去转换页。
     * 判类型不看扩展名（分享过来的 `content://` 经常连文件名都没有），交给 [IncomingFile]
     * 按 MIME 和文件头认 —— 否则改过名或名字丢了的包会被判成「不认识的文件类型」。
     */
    var malodyUri by remember { mutableStateOf<android.net.Uri?>(null) }
    LaunchedEffect(activity.incoming) {
        val uri = activity.incoming ?: return@LaunchedEffect
        try {
            val malody = withContext(Dispatchers.IO) { IncomingFile.isMalody(context, uri) }
            if (malody) {
                malodyUri = uri
                route = Route.MalodyImport
            } else {
                val result = withContext(Dispatchers.IO) { runCatching { repo.take(uri) } }
                result.fold(
                    onSuccess = { entry ->
                        renderEntry = entry
                        route = Route.Render
                    },
                    onFailure = { toast(it.message ?: "读不出这份谱面") },
                )
            }
        } finally {
            // 必须在最后清：`incoming` 本身就是这个 effect 的 key，提前清会让重组把它取消，
            // 结果是包解开了、界面却没切过去（或者 toast 都来不及弹）。
            activity.consumeIncoming()
        }
    }

    // 引擎事件：全局只收一份，按当前路由决定怎么处理。
    LaunchedEffect(Unit) {
        EngineEvents.events.collect { event ->
            when (event) {
                is EngineEvent.Loading -> session.loading = true
                is EngineEvent.Loaded -> session.info = event
                is EngineEvent.Started -> {
                    session.loading = false
                    session.started = true
                    exportQueue.onStarted(event.duration, event.offset)
                }
                is EngineEvent.Tick -> {
                    session.time = event.time
                    session.state = event.state
                }
                is EngineEvent.Finished -> {
                    // 结算页现在由引擎自己画（`EndingScene`），这里不切路由；
                    // 只有玩家在结算页点「继续」、栈弹回栈底时才会收到 Exited。
                    session.finished = true
                }
                // 原版加载页已经压进场景栈：这时才把 Compose 那层让开，
                // 免得曲绘解码那段时间里先黑一帧。
                is EngineEvent.LoadingPage -> {
                    pendingPlay?.let { route = Route.Play(it) }
                    pendingPlay = null
                }
                // 引擎的暂停界面里点了「返回」，或结算页点了「继续」：卸载谱面、回选歌页。
                is EngineEvent.Exited -> {
                    NativeEngine.unload()
                    session.reset()
                    pendingPlay = null
                    if (route is Route.Play) route = Route.Render
                }
                is EngineEvent.Failed -> {
                    session.failed = event.message
                    exportQueue.onLoadFailed(event.message)
                    // 装载失败时画面已经交给引擎了（黑屏），必须主动退回选歌页。
                    val pending = pendingPlay
                    if (route is Route.Play || pending != null) {
                        android.widget.Toast.makeText(
                            context,
                            "加载失败：${event.message.take(120)}",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                        NativeEngine.unload()
                        session.reset()
                        pendingPlay = null
                        route = Route.Render
                    }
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
        // 游玩中按返回（键 / 手势）：**不退出谱面**，唤出引擎自己的暂停界面 ——
        // 与桌面端 DPR 一致，那里这一层就是 `GameScene` 的 overlay（返回 / 重试 / 继续）。
        // 真正退出要走暂停界面左边那个「返回」图标（`should_exit` → Exited）。
        if (route is Route.Play) {
            when {
                // 结算页没有可暂停的东西，返回就等于「退出」。
                session.finished -> {
                    NativeEngine.unload()
                    session.reset()
                    route = Route.Render
                }
                // 加载页还没退场（`started` 之前）：暂停界面还画不出来，
                // 这时候按返回就是放弃这次装载，直接收摊。
                !session.started -> {
                    NativeEngine.unload()
                    session.reset()
                    route = Route.Render
                }
                else -> NativeEngine.pause()
            }
            return@BackHandler
        }
        // 装载途中按返回：引擎那边还挂着一半的场景栈，一起清掉。
        if (pendingPlay != null) {
            NativeEngine.unload()
            session.reset()
            pendingPlay = null
        }
        route = Route.Render
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { QuadSurface(it) },
        )

        // 界面层。游玩页只叠 HUD，其余页整屏覆盖。
        AnimatedVisibility(
            visible = route !is Route.Play,
            enter = fadeIn(tween(PhiDurMs, easing = PhiEaseOut)),
            exit = fadeOut(tween(PhiDurMs, easing = PhiEaseIn)),
        ) {
            Box(Modifier.fillMaxSize().background(MaterialBackground)) {
                androidx.compose.runtime.CompositionLocalProvider(LocalDprEmbedded provides embedded) {
                when (val r = route) {
                    Route.Render -> RenderPanelScreen(
                        chartEntry = renderEntry,
                        activeTab = "渲染",
                        onTab = { tab -> route = routeForTab(tab) },
                        onPart = { part -> route = routeForTab(part.home) },
                        onPickChart = { pickOne(forRender = true) },
                        onPlay = {
                            // 已经挑过谱面就直接玩；没有就先挑一个
                            renderEntry?.let { startPlay(it) } ?: pickOne(forRender = false)
                        },
                        onPreview = {
                            renderEntry?.let { entry ->
                                session.reset()
                                session.loading = true
                                session.preview = true
                                pendingPlay = entry
                                // 预览播完整谱面，不用谱面 info 里的 preview_start / preview_end。
                                // 那两个时间是选歌列表的试听片段（约 10~20 秒），DPR 桌面端
                                // preview.rs 把它当试玩区间用是个 bug —— 移植过来后预览几秒就
                                // 弹结算页。这里传 NaN 表示不设区间，从 0 播到谱面结尾。
                                NativeEngine.loadChart(
                                    entry.path,
                                    NativeEngine.GameMode.NORMAL,
                                    RenderConfigData.playEngineJsonFor(entry.path),
                                    Float.NaN,
                                    Float.NaN,
                                )
                            } ?: pickOne(forRender = true)
                        },
                        onRender = {
                            renderEntry?.let { entry ->
                                // 照桌面端：点「渲染」直接入队，没有参数确认弹窗；
                                // 导出进行中也不拦 —— 新任务排在后面，等当前渲完自动接着渲。
                                RenderConfigData.save(context)
                                val spec = RenderConfigData.exportSpec(1920, 1080, 60)
                                exportQueue.enqueue(listOf(entry), spec, clearFirst = false)
                                toast("已加入渲染队列（${exportQueue.pendingCount} 份待渲染）")
                            } ?: pickOne(forRender = true)
                        },
                        onTweakOffset = { route = Route.Settings },
                        showPlayButton = GameSettings.load(context).enablePlayButton,
                        busy = exportQueue.running,
                    )
                    Route.Batch -> BatchScreen(
                        selected = batchSelection,
                        onPick = { batchPicker.launch(arrayOf("*/*")) },
                        onRemove = { batchSelection = batchSelection - it },
                        onClear = { batchSelection = emptyList() },
                        onStart = { spec ->
                            RenderConfigData.save(context)
                            exportQueue.enqueue(batchSelection, spec, clearFirst = true)
                            route = Route.Tasks
                        },
                        onConfig = { route = Route.Render },
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    Route.Tasks -> TasksScreen(
                        queue = exportQueue,
                        onTab = { tab -> route = routeForTab(tab) },
                        onBatch = { route = Route.Batch },
                        onOpenInRender = { task ->
                            renderEntry = task.chart
                            route = Route.Render
                        },
                    )
                    Route.Home -> HomeScreen(
                        onPlay = { pickOne(forRender = false) },
                        onSettings = { route = Route.Settings },
                    )
                    Route.Settings -> SettingsScreen(
                        onBack = { route = Route.Render },
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    // ── Editor（DPE）那一条线 ──
                    Route.ChartEdit -> ChartEditScreen(
                        repo = repo,
                        onTab = { tab -> route = routeForTab(tab) },
                        compact = embedded,
                        // 点开草稿 = 开编辑器 Activity；靠 Activity Embedding 落到右边 3/4
                        onOpen = { draft -> com.daogemm.dpr.EditorActivity.start(context, draft.id) },
                    )
                    Route.ChartMod -> ChartModScreen(
                        repo = repo,
                        onTab = { tab -> route = routeForTab(tab) },
                        onPreview = { entry ->
                            session.reset()
                            session.loading = true
                            session.preview = true
                            pendingPlay = entry
                            NativeEngine.loadChart(
                                entry.path,
                                NativeEngine.GameMode.NORMAL,
                                RenderConfigData.playEngineJsonFor(entry.path),
                                Float.NaN,
                                Float.NaN,
                            )
                        },
                    )
                    Route.NoisePlayer -> NoisePlayerScreen(
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    Route.MalodyImport -> MalodyImportScreen(
                        onTab = { tab -> route = routeForTab(tab) },
                        initialUri = malodyUri,
                    )
                    Route.ScoreCalc -> ScoreCalcScreen(
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    Route.BerryImport -> BerryImportScreen(
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    Route.PjskImport -> PjskImportScreen(
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    Route.RiztimeMerge -> RiztimeMergeScreen(
                        onTab = { tab -> route = routeForTab(tab) },
                    )
                    is Route.Play -> Unit
                }

                // 浮动渲染任务条：和页面同处一层，右下角 align。不额外盖全屏 Box，
                // 否则那层会参与命中测试、吃掉整个内容区的触摸（列表滑不动 / 点不动）。
                RenderTaskStrip(
                    queue = exportQueue,
                    widthFraction = GameSettings.load(context).stripWidth / 100f,
                    onOpenTasks = { route = Route.Tasks },
                    modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd),
                )
                }
            }
        }

        // 游玩页 / 加载页 / 结算页全都由引擎画（原版 `LoadingScene`、`EndingScene`），
        // Compose 这层在 `Route.Play` 期间不盖任何东西。
    }

    // 引擎失败时把信息挂到会话上，由游玩页显示；这里只保证异常不会静默丢掉。
    LaunchedEffect(session.failed) {
        session.failed?.let { android.util.Log.e("DPRecorder", "engine: $it") }
    }

}

/** 除游玩页之外的通用底色（与引擎主题同一份 `--phi-bg-page`）。 */
val MaterialBackground = Phi.BgPage

/**
 * 一级导航标签 → 路由。
 *
 * 两个部分的标签放在同一张表里查：`Render` 那组是渲染/批量/任务，`Editor` 那组是编辑窗口/
 * 谱面修改/噪域播放器/Malody 导入，设置页两边共用。切页只在左栏与顶栏的切换器上发生，
 * 所以一张表就够，不用给每页单独写一遍 `when`（漏一个就会点不动）。
 */
fun routeForTab(tab: String): Route = when (tab) {
    "批量" -> Route.Batch
    "任务" -> Route.Tasks
    "设置" -> Route.Settings
    "编辑窗口" -> Route.ChartEdit
    "谱面修改" -> Route.ChartMod
    "噪域播放器" -> Route.NoisePlayer
    "Malody 导入" -> Route.MalodyImport
    "分数计算器" -> Route.ScoreCalc
    "Berry 导入" -> Route.BerryImport
    "Pjsk 导入" -> Route.PjskImport
    "Riztime 合并" -> Route.RiztimeMerge
    else -> Route.Render
}
