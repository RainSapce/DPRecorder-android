package com.daogemm.dpr.ui

import android.content.Context
import org.json.JSONObject

/**
 * 渲染预设（桌面端 1.4.0「预设配置」的安卓实现）：
 *
 *  - 内置「默认」预设（= 出厂配置），不可删除；
 *  - 其它预设以名字 → 配置快照存进 SharedPreferences；
 *  - 导出 / 导入走剪贴板 JSON（桌面端「导出到剪贴板 / 从剪贴板导入」的同义）。
 */
object RenderPresets {
    private const val PREFS = "dpr_render_presets"
    private const val KEY_PRESETS = "presets"
    const val DEFAULT = "默认"

    private fun read(context: Context): LinkedHashMap<String, JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PRESETS, null)
        if (raw.isNullOrBlank()) return out
        runCatching {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = root.optJSONObject(k) ?: continue
            }
        }
        return out
    }

    private fun write(context: Context, presets: Map<String, JSONObject>) {
        val root = JSONObject()
        presets.forEach { (k, v) -> root.put(k, v) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PRESETS, root.toString()).apply()
    }

    fun names(context: Context): List<String> = listOf(DEFAULT) + read(context).keys.sorted()

    /** 把当前渲染参数存成名为 [name] 的自定义预设（覆盖同名项）。 */
    fun save(context: Context, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || clean == DEFAULT) return false
        val snapshot = JSONObject()
        RenderConfigData.values.forEach { (k, v) ->
            if (k != "preset") snapshot.put(k, v)
        }
        val presets = read(context)
        presets[clean] = snapshot
        write(context, presets)
        return true
    }

    /** 把预设 [name] 的值套用到当前渲染配置（「默认」= 全部恢复出厂值）。 */
    fun apply(context: Context, name: String) {
        RenderConfigData.reset()
        if (name != DEFAULT) {
            read(context)[name]?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (RenderConfigData.values.containsKey(k)) RenderConfigData.values[k] = obj.get(k)
                }
            }
        }
        RenderConfigData.save(context)
    }

    /** 读取预设 [name] 的配置快照（不改动当前配置）；不存在返回 null。 */
    fun snapshot(context: Context, name: String): JSONObject? =
        if (name == DEFAULT) JSONObject() else read(context)[name]

    fun delete(context: Context, name: String): Boolean {
        if (name == DEFAULT) return false
        val presets = read(context)
        if (presets.remove(name) == null) return false
        write(context, presets)
        return true
    }

    /** 导出全部自定义预设为 JSON 文本（剪贴板分享用）。 */
    fun exportJson(context: Context): String {
        val root = JSONObject()
        read(context).forEach { (k, v) -> root.put(k, v) }
        return root.toString()
    }

    /** 从 JSON 文本导入预设；支持「只导出的一份（名字→配置）」或整包。返回导入/覆盖的数量。 */
    fun importJson(context: Context, text: String): Int {
        val root = runCatching { JSONObject(text.trim()) }.getOrNull() ?: return -1
        val presets = read(context)
        var count = 0
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val obj = root.optJSONObject(k) ?: continue
            if (k == DEFAULT) continue
            presets[k] = obj
            count++
        }
        if (count > 0) write(context, presets)
        return count
    }
}
