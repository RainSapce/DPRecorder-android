package com.daogemm.dpr.settings

import android.content.Context
import com.daogemm.dpr.ui.RenderConfigData
import org.json.JSONObject

/**
 * 应用设置 = 上游 SettingsView 的常规项 + 游玩参数。
 *
 * 存 SharedPreferences；装载谱面时转成引擎 `Config` JSON。引擎 `Config` 是
 * `#[serde(default)]`，所以未知字段会被忽略，不会拖垮整份配置。
 */
data class GameSettings(
    // ── 游玩 ──
    val musicVolume: Float = 0.8f,
    val sfxVolume: Float = 0.6f,
    /** 谱面偏移，单位毫秒（正数表示谱面提前）。 */
    val offsetMs: Float = 0f,
    val speed: Float = 1.0f,
    val showJudgeRange: Boolean = false,
    val autoplay: Boolean = false,
    val lowResolution: Boolean = false,
    val autoTweakOffset: Boolean = false,
    val doubleClickToPause: Boolean = true,

    // ── 常规（上游「设置」页）──
    val printStderr: Boolean = false,
    val printPreviewStats: Boolean = false,
    val listExpand: Boolean = true,
    val previewFullscreen: Boolean = true,
    val showFps: Boolean = false,
    val stripWidth: Int = 45,
    val enablePlayButton: Boolean = true,
    val debugEnabled: Boolean = false,
    val encoderAvc: String = "",
    val encoderHevc: String = "",
) {
    fun toConfigJson(): String = JSONObject().apply {
        put("volumeMusic", musicVolume.toDouble())
        put("volumeSfx", sfxVolume.toDouble())
        put("offset", offsetMs.toDouble() / 1000.0)
        put("speed", speed.toDouble())
        put("renderJudgeRange", showJudgeRange)
        // 纯自动渲染工具：关闭手动交互，autoplay 由 toEngineJson 统一强制打开。
        put("interactive", false)
        put("lowResolutionMode", lowResolution)
        // 引擎侧字段名是 `adjust_time_new`（serde rename），不是 autoTweakOffset。
        put("adjust_time_new", autoTweakOffset)
        put("doubleClickToPause", doubleClickToPause)
        put("renderUiCombo", true)
        put("renderUiScore", true)
        put("renderUiPause", true)
        put("renderUiName", true)
        put("renderUiDifficulty", true)
        put("renderUiLevel", true)
        put("renderUiBar", true)
        // `Mods` 是 bitflags，JSON 里写数字会反序列化失败，用兼容字段由 Config::init 折进去。
        put("autoplay", autoplay)
    }.toString()

    companion object {
        private const val FILE = "settings"

        fun load(context: Context): GameSettings {
            val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return GameSettings(
                musicVolume = p.getFloat("musicVolume", 0.8f),
                sfxVolume = p.getFloat("sfxVolume", 0.6f),
                offsetMs = p.getFloat("offsetMs", 0f),
                speed = p.getFloat("speed", 1.0f),
                showJudgeRange = p.getBoolean("showJudgeRange", false),
                autoplay = p.getBoolean("autoplay", false),
                lowResolution = p.getBoolean("lowResolution", false),
                autoTweakOffset = p.getBoolean("autoTweakOffset", false),
                doubleClickToPause = p.getBoolean("doubleClickToPause", true),
                printStderr = p.getBoolean("printStderr", false),
                printPreviewStats = p.getBoolean("printPreviewStats", false),
                listExpand = p.getBoolean("listExpand", true),
                previewFullscreen = p.getBoolean("previewFullscreen", true),
                showFps = p.getBoolean("showFps", false),
                stripWidth = p.getInt("stripWidth", 45),
                enablePlayButton = p.getBoolean("enablePlayButton", true),
                debugEnabled = p.getBoolean("debugEnabled", false),
                encoderAvc = p.getString("encoderAvc", "") ?: "",
                encoderHevc = p.getString("encoderHevc", "") ?: "",
            )
        }

        fun save(context: Context, s: GameSettings) {
            savePrefs(context, s)
            // 音量 / 速度 / 判定范围 / 偏移这几项在渲染面板里也有，且渲染面板的值会
            // 覆盖引擎 JSON。设置页改完必须同步过去，否则「开关动了但没用」。
            RenderConfigData.applySettings(
                s.musicVolume, s.sfxVolume, s.offsetMs, s.speed, s.showJudgeRange,
            )
            RenderConfigData.save(context)
        }

        private fun savePrefs(context: Context, s: GameSettings) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
                putFloat("musicVolume", s.musicVolume)
                putFloat("sfxVolume", s.sfxVolume)
                putFloat("offsetMs", s.offsetMs)
                putFloat("speed", s.speed)
                putBoolean("showJudgeRange", s.showJudgeRange)
                putBoolean("autoplay", s.autoplay)
                putBoolean("lowResolution", s.lowResolution)
                putBoolean("autoTweakOffset", s.autoTweakOffset)
                putBoolean("doubleClickToPause", s.doubleClickToPause)
                putBoolean("printStderr", s.printStderr)
                putBoolean("printPreviewStats", s.printPreviewStats)
                putBoolean("listExpand", s.listExpand)
                putBoolean("previewFullscreen", s.previewFullscreen)
                putBoolean("showFps", s.showFps)
                putInt("stripWidth", s.stripWidth)
                putBoolean("enablePlayButton", s.enablePlayButton)
                putBoolean("debugEnabled", s.debugEnabled)
                putString("encoderAvc", s.encoderAvc)
                putString("encoderHevc", s.encoderHevc)
                apply()
            }
        }

        /** 渲染面板改了重叠字段时反写设置页，保证两页永远一致（最后改的一方生效）。 */
        fun applyFromRender(context: Context) {
            val cur = load(context)
            fun num(key: String, fallback: Float) =
                RenderConfigData.get(key).toString().toFloatOrNull() ?: fallback
            savePrefs(
                context,
                cur.copy(
                    musicVolume = num("volumeMusic", cur.musicVolume),
                    sfxVolume = num("volumeSfx", cur.sfxVolume),
                    offsetMs = num("offsetMs", cur.offsetMs),
                    speed = num("speed", cur.speed),
                    showJudgeRange = RenderConfigData.get("renderJudgeRange").toString() == "true",
                ),
            )
        }

        fun reset(context: Context) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().apply()
            val d = GameSettings()
            RenderConfigData.applySettings(
                d.musicVolume, d.sfxVolume, d.offsetMs, d.speed, d.showJudgeRange,
            )
            RenderConfigData.save(context)
        }
    }
}
