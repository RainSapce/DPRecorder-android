package com.daogemm.dpr.engine

/**
 * 引擎控制面（Rust 侧 `DPS/dps-android`）。
 *
 * 这一层只做三件事：装载/卸载谱面、播放控制、读状态。所有界面都在 Compose 里，
 * 引擎不再负责画任何 UI —— 它只往 `QuadSurface` 上画谱面和判定线。
 *
 * 线程约定：这些方法都可以从任意线程调；Rust 侧只把指令塞进队列，真正的动作发生在
 * 渲染线程上。**不要**在 UI 线程等它们的返回值（`currentTime` 之类是读原子变量，安全）。
 */
object NativeEngine {

    private var loaded = false

    /**
     * 加载 Rust 动态库。必须在任何 `QuadNative.*` 调用之前执行一次 ——
     * miniquad 的窗口/触摸符号和这里的引擎符号在同一个 `.so` 里。
     */
    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        System.loadLibrary("dps_engine")
        // 安卓上 native 的 stderr 是 /dev/null，Rust 的 panic 默认看不见；而 panic 越过
        // `extern "C"` 边界会直接 abort。抢在任何 native 调用之前把输出改道到 logcat。
        installPanicHook()
        loaded = true
    }

    /** 把 Rust 的 panic 输出重定向到 logcat（tag `DPS`）。[ensureLoaded] 已调用。 */
    external fun installPanicHook()

    // ── 谱面 ──────────────────────────────────────────────────────────

    /**
     * 把 [VideoDecoder] 的类交给 native。
     *
     * 原生线程上 `FindClass` 走的是 bootstrap classloader，找不到这个类，所以创建
     * MediaCodec 解码器之前必须先调一次。`warmUp()` 里已经带了。
     */
    external fun cacheVideoClass(clazz: Class<*>)

    /** 启动时调一次：把需要提前交给原生的类登记好。 */
    fun warmUp() {
        cacheVideoClass(VideoDecoder::class.java)
    }

    /**
     * 装载一份谱面。[path] 是**目录或 zip 的绝对路径**（引擎只认文件路径，不认 content URI）。
     * [mode] 见 [GameMode]。[configJson] 传 `null` 用引擎默认配置。
     * [start] 传 `Float.NaN` 表示按谱面自带的试听区间；[end] 同理。
     *
     * [nativeUi] = `true`（默认）：引擎按原版流程压入 `LoadingScene` → `GameScene` →
     * `EndingScene`，加载页与结算页都由引擎自己画，Compose 这层不要盖东西。
     * `false`：只建 `GameScene`，给离线导出用。
     */
    external fun loadChart(path: String, mode: Int, configJson: String?, start: Float, end: Float, nativeUi: Boolean = true)

    external fun unload()

    /**
     * 严格校验一份谱面并返回可使用的谱面数据：`{"info": ChartInfo, "format": ..., "formatVersion": ...,
     * "lines": ..., "notes": ..., "duration": ..., "infoFile": ..., "chartFile": ..., "warnings": [...]}`。
     * 空文件、损坏文件、非谱面、字段缺失、格式版本不兼容等一律拒绝，返回 `{"error":"具体中文原因"}`。
     */
    external fun probeChart(path: String): String

    // ── DPE 工具：Malody 转谱 ──────────────────────────────────────────
    //
    // 转换规则在 Rust 侧（`dps-android/src/dpe/malody.rs`，从桌面端原样搬来），
    // 所以手机上转出来的谱面与电脑上完全一致。两条都是同步调用，放 IO 线程跑。

    /**
     * 探明一份 Malody 输入（`.mc` / `.mcz` / 谱面文件夹）里能转什么。
     *
     * 返回 `{"charts":[{...}],"audio":[...],"illustration":[...],"root":"..."}`；
     * 失败返回 `{"error":"..."}`。
     */
    external fun probeMalody(path: String): String

    /**
     * 转换第 [chart] 张谱面，产物写成 `<outputDir>/<名字>.pez`。
     *
     * @param chart probe 返回列表里的下标
     * @param lineY 判定线高度（0 底 / 1 顶）
     * @param gap   轨道间距（屏宽的几成）
     * @param speed 按键流速
     * @param width 按键宽度倍率（只有 Slide 用得上）
     * @return `{"name":..,"notes":..,"path":..}` 或 `{"error":".."}`
     */
    external fun convertMalody(
        path: String,
        chart: Int,
        outputDir: String,
        lineY: Float,
        gap: Float,
        speed: Float,
        width: Float,
    ): String

    // ── DPE 工具：Berry Melody / Project SEKAI 转谱（1.4.0） ─────────────

    /** 探明一份 Berry Melody 输入（`.txt` / 谱面文件夹 / zip）里能转什么。 */
    external fun probeBerry(path: String): String

    /** 转换 Berry 第 [chart] 张谱面，产物写成 `<outputDir>/<名字>.pez`。 */
    external fun convertBerry(
        path: String,
        chart: Int,
        outputDir: String,
        lineY: Float,
        speed: Float,
        width: Float,
        level: Float,
        delay: Float,
    ): String

    /** 探明一份 PJSK 谱面包（`manifest.json` + `score.json`）里能转什么。 */
    external fun probePjsk(path: String): String

    /** 转换 PJSK 第 [chart] 张谱面，产物写成 `<outputDir>/<名字>.pez`。 */
    external fun convertPjsk(
        path: String,
        chart: Int,
        outputDir: String,
        lineY: Float,
        speed: Float,
        width: Float,
        dragWidth: Float,
        level: Float,
        delay: Float,
    ): String

    // ── DPE 工具：分数计算器（1.4.0） ──────────────────────────────────

    /** 读谱面：返回谱面信息 + 各键型数量（`ScoreChartInfo` JSON）。 */
    external fun scoreCalcProbe(path: String): String

    /** 按目标分算候选策略：返回 `StrategyOption[]` JSON 数组或 `{"error":".."}`。 */
    external fun scoreCalcPlan(path: String, scoreTotal: Int, targetScore: Int, limit: Int): String

    /** 把选中的策略写进 `<outputDir>/<名字>.pez`，返回 JSON 字符串（路径）或 `{"error":".."}`。 */
    external fun scoreCalcWrite(
        source: String,
        name: String,
        noteCount: Int,
        perfect: Int,
        good: Int,
        bad: Int,
        miss: Int,
        maxCombo: Int,
        notesJson: String,
        scoreTotal: Int,
        targetScore: Int,
        outputDir: String,
    ): String

    // ── DPE 工具：Riztime 合并（上游 2026-12 更新） ─────────────────────

    /** 按内容判断是 Rizline 还是 Phigros 谱面：返回 `ImportProbe` JSON 或 `{"error":".."}`。 */
    external fun riztimeProbe(path: String): String

    /** 合并 Riztime 到 Phigros 谱面，产物写到 `outputDir/<曲名>.Riztime.pez`。 */
    external fun riztimeMerge(
        rizlinePath: String,
        phigrosPath: String,
        offset: Float,
        nonRiztimeBg: Boolean,
        noteOutline: Boolean,
        outputDir: String,
    ): String

    // ── DPE 工具：噪域播放器 ──────────────────────────────────────────
    //
    // 取色与谱面生成在 Rust 侧（`dpe/noise_player.rs`，桌面端原样搬来）；抽帧也回到
    // ffmpeg 子进程（`dpe/ffmpeg_source.rs`），可执行文件由 [Ffmpeg.ensure] 从 APK 解出来。

    /** 读视频信息：`{"duration":..,"width":..,"height":..,"fps":..,"hasAudio":..}`。 */
    external fun probeVideo(path: String, ffmpeg: String): String

    /**
     * 生成噪域谱面。这是一条**长任务**（抽帧 + 写几十 MB 谱面），必须放后台线程。
     *
     * @return `{"file":..,"dir":..,"entries":..,"cols":..,"rows":..,"frames":..,"duration":..}`
     *         或 `{"error":".."}`
     */
    external fun convertVideoNoise(
        video: String,
        outputDir: String,
        cols: Int,
        rows: Int,
        rate: Float,
        start: Float,
        end: Float,
        tolerance: Int,
        keepAudio: Boolean,
        aspect: Float,
        name: String,
        ffmpeg: String,
    ): String

    /** 生成进度：`{"running":..,"stage":"..","frame":..,"frames":..}`。 */
    external fun noiseProgress(): String

    // ── 播放控制 ──────────────────────────────────────────────────────

    external fun seek(t: Float)
    external fun pause()
    external fun resume()

    /** 静默冻结：加载页退场期间用，停时间轴与音乐但不弹暂停界面。 */
    external fun setHold(hold: Boolean)
    external fun restart()

    /** [music] / [sfx] 都是 0~1。 */
    external fun setVolume(music: Float, sfx: Float)

    external fun currentTime(): Float
    external fun isRunning(): Boolean

    /** 打开状态回报：之后引擎会持续调 Activity 的 `onEngineMessage(String)`。 */
    external fun startReporting()

    // ── 视频导出 ──────────────────────────────────────────────────────

    /**
     * 开始离线视频导出。谱面须已加载；引擎会以 autoplay 逐帧渲染，
     * 每帧通过 `onExportFrame(byte[], int, int)` 回调送到 [VideoEncoder]。
     *
     * @param width   输出宽（偶数，360P~4K）
     * @param height  输出高（偶数）
     * @param fps     输出帧率（24~144）
     * @param duration 谱面总时长（秒），引擎用它算总帧数
     * @param sfxWav  打击音轨的落地路径（wav）。引擎在开渲之前按谱面音头离线合成，
     *                收尾时由 [AudioMux] 和音乐一起混进成片。传空串表示不要按键音。
     */
    external fun startExport(width: Int, height: Int, fps: Float, duration: Float, sfxWav: String)

    /** 中止正在进行的导出。 */
    external fun cancelExport()

    /** 与 Rust 侧 `GameMode` 的 `i32` 映射一一对应。 */
    object GameMode {
        const val NORMAL = 0
        const val TWEAK_OFFSET = 1
        const val EXERCISE = 2
        const val NO_RETRY = 3
        const val VIEW = 4
    }
}
