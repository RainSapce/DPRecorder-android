package com.daogemm.dpr.settings

import android.content.Context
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
        put("interactive", true)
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

        fun reset(context: Context) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }
}
