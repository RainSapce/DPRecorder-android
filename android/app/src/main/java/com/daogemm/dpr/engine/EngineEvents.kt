package com.daogemm.dpr.engine

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject

/** 引擎推上来的一条状态。 */
sealed interface EngineEvent {
    /** 开始装载（解码音频、加载贴图期间画面是黑的）。 */
    data object Loading : EngineEvent

    /** 谱面信息读出来了，界面可以先把标题画上。 */
    data class Loaded(
        val name: String,
        val charter: String,
        val difficulty: String,
        val level: String,
    ) : EngineEvent

    /** 原版加载页已经压进引擎场景栈，可以开始显示引擎画面了。 */
    data object LoadingPage : EngineEvent

    /**
     * 资源加载完毕，判定开始跑。
     *
     * @param duration 谱面时长（秒）
     * @param offset   谱面偏移（秒）：视频第 0 秒对应音乐文件的第 `offset` 秒，混音轨时要拿它裁音乐
     */
    data class Started(val duration: Float = 0f, val offset: Float = 0f) : EngineEvent

    /** 每 100ms 一份的运行状态。 */
    data class Tick(val time: Float, val state: PlayState) : EngineEvent

    /** 放完了。结算界面由 Compose 画。 */
    data class Finished(val result: PlayResult) : EngineEvent

    /** 玩家在引擎的暂停界面里点了「返回」，这一局结束。 */
    data object Exited : EngineEvent

    data class Warning(val message: String) : EngineEvent

    data class Failed(val message: String) : EngineEvent

    data object Unloaded : EngineEvent

    /** 导出进度。 */
    data class ExportProgress(val frame: Int, val total: Int) : EngineEvent

    /** 导出成功完成。 */
    data object ExportDone : EngineEvent

    /** 导出失败 / 取消。 */
    data class ExportError(val message: String) : EngineEvent

    /** 无法识别的引擎事件类型；绝不能误判成 Unloaded。 */
    data class Unknown(val type: String) : EngineEvent
}

data class PlayState(
    val combo: Int = 0,
    val score: Int = 0,
    val accuracy: Double = 0.0,
    val perfect: Int = 0,
    val good: Int = 0,
    val bad: Int = 0,
    val miss: Int = 0,
)

data class PlayResult(
    val score: Int,
    val maxCombo: Int,
    val perfect: Int,
    val good: Int,
    val bad: Int,
    val miss: Int,
    val accuracy: Double,
    val notes: Int,
)

/**
 * 引擎 → 界面的事件总线。
 *
 * Rust 那边通过 JNI 调 Activity 的 `onEngineMessage(String)`，Activity 转手喂给 [emit]。
 * 用 `SharedFlow` 而不是 `StateFlow`：`Finished` 这类一次性事件如果被 StateFlow 重放，
 * 每次重组都会再弹一次结算页。
 */
object EngineEvents {

    private const val TAG = "EngineEvents"

    // replay 让 Activity/Compose 重建后仍能补到最近一次终态，避免队列停在 RUNNING（R28）。
    private val _events = MutableSharedFlow<EngineEvent>(replay = 4, extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    fun emit(raw: String) {
        runCatching { parse(raw) }.fold(
            onSuccess = { _events.tryEmit(it) },
            onFailure = { e ->
                // 解析失败绝不能静默丢弃：至少打日志，导出错误还要兜底通知队列，
                // 否则 ExportQueue.activeId 会永远停在 RUNNING，之后所有渲染任务都排队不动。
                Log.e(TAG, "引擎事件解析失败: ${raw.take(500)}", e)
                if (raw.contains("export_error")) {
                    _events.tryEmit(EngineEvent.ExportError("引擎事件解析失败: ${raw.take(300)}"))
                }
            },
        )
    }

    private fun parse(raw: String): EngineEvent {
        val o = JSONObject(raw)
        return when (o.optString("type")) {
            "loading" -> EngineEvent.Loading
            "loaded" -> EngineEvent.Loaded(
                name = o.optString("name"),
                charter = o.optString("charter"),
                difficulty = o.optString("difficulty"),
                level = o.optString("level"),
            )
            "started" -> EngineEvent.Started(
                duration = o.optDouble("duration", 0.0).toFloat(),
                offset = o.optDouble("offset", 0.0).toFloat(),
            )
            "loading_page" -> EngineEvent.LoadingPage
            "exited" -> EngineEvent.Exited
            "state" -> {
                val d = o.getJSONObject("data")
                EngineEvent.Tick(
                    time = o.optDouble("time", 0.0).toFloat(),
                    state = PlayState(
                        combo = d.optInt("combo"),
                        score = d.optInt("score"),
                        accuracy = d.optDouble("accuracy", 0.0),
                        perfect = d.optInt("perfect"),
                        good = d.optInt("good"),
                        bad = d.optInt("bad"),
                        miss = d.optInt("miss"),
                    ),
                )
            }
            "finished" -> {
                val r = o.getJSONObject("result")
                EngineEvent.Finished(
                    PlayResult(
                        score = r.optInt("score"),
                        maxCombo = r.optInt("maxCombo"),
                        perfect = r.optInt("perfect"),
                        good = r.optInt("good"),
                        bad = r.optInt("bad"),
                        miss = r.optInt("miss"),
                        accuracy = r.optDouble("accuracy", 0.0),
                        notes = r.optInt("notes"),
                    )
                )
            }
            "warning" -> EngineEvent.Warning(o.optString("message"))
            "error" -> EngineEvent.Failed(o.optString("message"))
            "export_progress" -> EngineEvent.ExportProgress(
                frame = o.optInt("frame"),
                total = o.optInt("total"),
            )
            "export_done" -> EngineEvent.ExportDone
            "export_error" -> EngineEvent.ExportError(o.optString("message"))
            else -> {
                Log.w(TAG, "未知引擎事件类型：${o.optString("type")}")
                EngineEvent.Unknown(o.optString("type"))
            }
        }
    }
}
