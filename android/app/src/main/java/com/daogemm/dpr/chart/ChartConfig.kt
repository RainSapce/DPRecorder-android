package com.daogemm.dpr.chart

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 谱面自带的渲染配置：谱面包根上的 `config.toml`。
 *
 * 对应桌面端 `DPR/src-tauri/src/chart_config.rs`。只有宿主程序读它，**引擎 `dps` 完全不认识**：
 * 装载谱面时读出来合并到当前工作配置上，于是「这张谱面自己决定怎么被渲染」，不受用户当时的
 * 配置影响。DPE「生成谱面」正是靠它把谱面修改跟着谱面一起带走 —— 谱面本体一个字节都不动。
 *
 * 与桌面端同一份白名单：只放行 [ALLOWED] 里的键，其余键忽略。注意 Android 这边的谱面一律是
 * 解压后的目录（导入 zip 时就摊平了），所以读写都是普通文件操作，不用处理 zip。
 */
object ChartConfig {

    const val CONFIG_FILE = "config.toml"
    const val INFO_FILE = "info.yml"

    /** 允许谱面强制设置的键及取值形状。 */
    enum class Kind { Bool, Number, String, Array, Strings }

    /**
     * 白名单，与桌面端 `chart_config.rs::ALLOWED` 逐条对应。
     *
     * 其中「谱面修改」那一段（`chartMod*` / `pureConfigChart*` / `fixedLane*`）是 DPE 生成
     * 新谱面时要写进去的键 —— 少了任何一条，生成的谱面读回来就等于原谱。
     */
    val ALLOWED: Map<String, Kind> = linkedMapOf(
        // 谱面侧参数
        "offset" to Kind.Number,
        "scoreTotal" to Kind.Number,
        "aspectRatio" to Kind.Number,
        "forceAspectRatio" to Kind.Bool,
        "lineLength" to Kind.Number,
        "previewStart" to Kind.Number,
        "previewEnd" to Kind.Number,
        "backgroundDim" to Kind.Number,
        "foldAnimation" to Kind.Bool,
        "noteUniformScale" to Kind.Bool,
        "holdPartialCover" to Kind.Bool,
        "negativeLengthHold" to Kind.Bool,
        "holdParticleIntervalRatio" to Kind.Number,
        // 出片尺寸：跟原视频一致
        "resolution" to Kind.Array,
        "fps" to Kind.Number,
        // 画面构成
        "renderBg" to Kind.Bool,
        "renderBgDim" to Kind.Bool,
        "renderLine" to Kind.Bool,
        "renderLineExtra" to Kind.Bool,
        "renderNote" to Kind.Bool,
        "renderDoubleHint" to Kind.Bool,
        "renderPendingNote" to Kind.Bool,
        "renderUiPause" to Kind.Bool,
        "renderUiName" to Kind.Bool,
        "renderUiLevel" to Kind.Bool,
        "renderUiDifficulty" to Kind.Bool,
        "renderUiScore" to Kind.Bool,
        "renderUiCombo" to Kind.Bool,
        "renderUiBar" to Kind.Bool,
        "flipChart" to Kind.Bool,
        "flipUi" to Kind.Bool,
        "mirrorAngle" to Kind.Number,
        // 噪域
        "renderBlockArea" to Kind.Bool,
        "blockAreaHover" to Kind.Bool,
        "blockAreaHoverRadius" to Kind.Number,
        "blockAreaReuse" to Kind.Bool,
        "blockAreaForcePosition" to Kind.Bool,
        "blockAreaAlpha" to Kind.Number,
        "blockAreaDensity" to Kind.Number,
        "blockAreaPixelScale" to Kind.Number,
        "simplifiedBlockArea" to Kind.Bool,
        "blockAreaNoiseBlotch" to Kind.Bool,
        "blockAreaSpark" to Kind.Bool,
        "blockAreaDistort" to Kind.Bool,
        "blockAreaDisplaceStrength" to Kind.Number,
        "blockAreaNoiseRadius" to Kind.Number,
        "blockAreaNoiseSmoothness" to Kind.Number,
        "blockAreaDisplaceSpeed" to Kind.Number,
        "blockAreaEdgeNoise" to Kind.Number,
        // 谱面修改
        "pureConfigChart" to Kind.Bool,
        "pureConfigChartLineY" to Kind.Number,
        "pureConfigChartSpeed" to Kind.Number,
        "pureConfigChartSideLines" to Kind.Bool,
        "pureConfigChartSideX" to Kind.Number,
        "pureConfigChartAngle" to Kind.Number,
        "pureConfigChartNoise" to Kind.Bool,
        "pureConfigChartNoiseHeight" to Kind.Number,
        "pureConfigChartNoiseWidth" to Kind.Number,
        "pureConfigChartNoiseTime" to Kind.Number,
        "pureConfigChartNoiseDelay" to Kind.Number,
        "fixedLaneChart" to Kind.Bool,
        "fixedLaneGap" to Kind.Number,
        "fixedLaneSpeed" to Kind.Number,
        "fixedLaneLineY" to Kind.Number,
        "fixedLaneInterval" to Kind.Number,
        "fixedLaneHoldLength" to Kind.Bool,
        "fixedLaneThird" to Kind.Bool,
        "chartModOrder" to Kind.Strings,
        "chartModHide" to Kind.Bool,
        "chartModArrange" to Kind.Bool,
        "chartModArrangeGap" to Kind.Number,
        "chartModArrangeLineY" to Kind.Number,
        "chartModArrangeSpeed" to Kind.Number,
        "chartModReplace" to Kind.Bool,
        "chartModReplaceTap" to Kind.String,
        "chartModReplaceDrag" to Kind.String,
        "chartModReplaceHold" to Kind.String,
        "chartModReplaceFlick" to Kind.String,
        "chartModRandom" to Kind.Bool,
        "chartModRandomSpeed" to Kind.Bool,
        "chartModRandomSpeedMin" to Kind.Number,
        "chartModRandomSpeedMax" to Kind.Number,
        "chartModFixedSpeed" to Kind.Bool,
        "chartModFixedSpeedValue" to Kind.Number,
        "chartModSpreadHold" to Kind.Bool,
        "chartModSpreadHoldNoteType" to Kind.String,
        "chartModSpreadHoldInterval" to Kind.Number,
        "chartModExtendHold" to Kind.Bool,
        "chartModExtendHoldBlank" to Kind.Number,
        "chartModCopy" to Kind.Bool,
        "chartModCopyTimes" to Kind.Number,
        "chartModCopyOffset" to Kind.Number,
        "chartModRandomPos" to Kind.Bool,
        "chartModRandomPosRange" to Kind.Number,
        // 旋转式 / 扫线式谱面（与纯配置同级的整谱重排），桌面端 chart_config.rs 同一份白名单。
        "rotaryChart" to Kind.Bool,
        "rotaryChartSpeed" to Kind.Number,
        "rotaryChartRadius" to Kind.Number,
        "rotaryChartOverlap" to Kind.Bool,
        "rotaryChartOffset" to Kind.Number,
        "rotaryChartArc" to Kind.Bool,
        "sweepChart" to Kind.Bool,
        "sweepChartSpeed" to Kind.Number,
        "sweepChartSafe" to Kind.Number,
        "sweepChartWindow" to Kind.Number,
        "sweepChartFade" to Kind.Number,
        "sweepChartEarlyAlpha" to Kind.Number,
        "sweepChartHintDirection" to Kind.Bool,
    )

    /**
     * 读出谱面根上的 `config.toml`，只保留白名单里的键。
     *
     * 没有这个文件是常态（返回空表，不算错误）；文件坏了也返回空表 —— 一份写错的配置不该
     * 挡住整张谱面，桌面端在这里是报错，Android 上没有「提示用户去改文件」的通道，静默降级更稳。
     */
    fun read(chartPath: String): JSONObject {
        val file = File(chartPath).let { if (it.isDirectory) File(it, CONFIG_FILE) else null } ?: return JSONObject()
        if (!file.isFile) return JSONObject()
        val table = runCatching { Toml.parse(file.readText()) }.getOrNull() ?: return JSONObject()
        val out = JSONObject()
        table.forEach { (key, value) ->
            val kind = ALLOWED[key] ?: return@forEach
            coerce(key, kind, value)?.let { out.put(key, it) }
        }
        return out
    }

    /** 白名单 + 类型校验：形状不对的键直接丢掉（否则渲染侧取下标会崩）。 */
    private fun coerce(key: String, kind: Kind, value: Any): Any? = when (kind) {
        Kind.Bool -> value as? Boolean
        Kind.Number -> (value as? Long)?.toDouble() ?: (value as? Double)
        Kind.String -> value as? String
        Kind.Array -> {
            val arr = value as? List<*>
            if (arr != null && arr.size == 2 && arr.all { it is Long && it >= 0 }) {
                JSONArray().put((arr[0] as Long)).put((arr[1] as Long))
            } else null
        }
        Kind.Strings -> {
            val arr = value as? List<*>
            JSONArray().apply { arr?.forEach { if (it is String) put(it) } }
        }
    }

    /**
     * 把谱面自带的配置合并到工作配置上：谱面说了算。
     *
     * 桌面端 `RenderView` 导入谱面时做的就是这个 —— 谱面根上的 `config.toml` 覆盖用户当前
     * 的渲染参数。返回新的 JSON（不改入参），调用方直接发给引擎。
     */
    fun merge(engineJson: String, chartPath: String): String {
        val chartCfg = read(chartPath)
        if (chartCfg.length() == 0) return engineJson
        return runCatching {
            val out = JSONObject(engineJson)
            chartCfg.keys().forEach { key ->
                // 谱面侧参数在引擎里有自己的落点（`offset` 等），原样盖上去即可。
                out.put(key, chartCfg.get(key))
            }
            out.toString()
        }.getOrElse { engineJson }
    }

    // ─────────────────────────── 写出 ───────────────────────────

    /**
     * 「生成谱面」：复制源谱面目录，把这次的修改写成它自己的 `config.toml`。
     *
     * 与桌面端 `dpe_generate_modified` 同一个做法：源包原样复制（曲绘、音频、谱面本体都不动），
     * 只额外写一份 `config.toml`。渲染这张谱面时 [merge] 会把配置合并进去，于是修改生效。
     *
     * @param labels 生效的修改名（按落地顺序），用来拼文件名后缀与难度文本。
     * @return 新谱面目录。
     */
    fun generateModified(source: String, destDir: File, labels: List<String>, entries: JSONObject): File {
        val src = File(source)
        require(src.isDirectory) { "谱面必须是解压后的目录：$source" }
        destDir.mkdirs()

        val names = labels.map { it.trim() }.filter { it.isNotEmpty() }
        val stem = stripOldMarker(src.name, names)
        val suffix = if (names.isEmpty()) "修改" else "(${names.joinToString("→")})"
        val dest = uniqueDir(destDir, "$stem.$suffix")

        src.copyRecursively(dest, overwrite = true)
        // 复制过来的旧配置先删掉：桌面端也是「跳过原包的 config.toml，重写一份」。
        File(dest, CONFIG_FILE).delete()
        File(dest, CONFIG_FILE).writeText(renderToml(entries))
        // 难度文本带上这一串修改名，方便在列表里一眼看出来是改过的哪一份。
        rewriteDifficulty(dest, names)
        return dest
    }

    /** 输出目录里不重名：`名字` → `名字 (2)` → `名字 (3)`…… */
    private fun uniqueDir(dir: File, base: String): File {
        var target = File(dir, base)
        var i = 2
        while (target.exists()) {
            target = File(dir, "$base ($i)")
            i++
        }
        return target
    }

    /**
     * 把源文件名里上一次生成的「(修改链)」裁掉，免得同一个标识叠两遍。
     *
     * `曲名.谱师.0.SP.(陈列按键)` 再改一次时，如果直接往后接就成了
     * `...(陈列按键).(陈列按键→随机位置)`。规则与桌面端 `strip_old_marker` 一致：只有末尾
     * 括号里的内容确实是这次新链的开头时才裁，谱面自带的括号说明（`Song (Live)`）不动。
     */
    private fun stripOldMarker(stem: String, names: List<String>): String {
        if (names.isEmpty()) return stem
        val chain = names.flatMap { it.split('→') }.map { it.trim() }.filter { it.isNotEmpty() }
        if (chain.isEmpty()) return stem

        val open = stem.lastIndexOf('(')
        if (open < 0 || !stem.endsWith(")")) return stem
        val inner = stem.substring(open + 1, stem.length - 1).trim()
        val innerParts = inner.split('→').map { it.trim() }.filter { it.isNotEmpty() }
        if (innerParts.isEmpty()) return stem
        // 旧链的每一段都要能在新链里按顺序认出来（新链通常是旧链的超集）
        var cursor = 0
        for (part in innerParts) {
            val found = (cursor until chain.size).firstOrNull { chain[it] == part } ?: return stem
            cursor = found + 1
        }
        val head = stem.substring(0, open)
        return head.trimEnd('.', '-', '_', ' ').ifEmpty { stem }
    }

    /**
     * 把难度文本改成 `（修改链）`，与桌面端 `modified_info` 一致。
     *
     * 引擎的 `info.diff` / `info.level` / `info.difficulty` 三处都可能是难度标识，三处一起写，
     * 免得加载页显示的还是原难度。只改 `info.yml`（引擎 `load_info` 优先读它），
     * 谱面本体与其它文件一个字节都不动。
     */
    private fun rewriteDifficulty(chartDir: File, names: List<String>) {
        if (names.isEmpty()) return
        val info = File(chartDir, INFO_FILE)
        if (!info.isFile) return
        val chain = "（${names.joinToString(" → ")}）"
        val text = info.readText()
        // `info.yml` 是扁平的 key: value，逐行替换这三个键即可，不引 YAML 依赖。
        val keys = listOf("diff", "level", "difficulty")
        val lines = text.lines().toMutableList()
        val replaced = mutableSetOf<String>()
        for (i in lines.indices) {
            val line = lines[i]
            val key = keys.firstOrNull { line.startsWith("$it:") } ?: continue
            lines[i] = "$key: $chain"
            replaced += key
        }
        // 原来没有的键追加到末尾（缺哪个补哪个）。
        keys.filter { it !in replaced }.forEach { lines.add("$it: $chain") }
        info.writeText(lines.joinToString("\n"))
    }

    /** JSON → TOML。只写白名单里的键，并按声明类型落字（数字写成数字、开关写成 true）。 */
    private fun renderToml(entries: JSONObject): String {
        val sb = StringBuilder()
        entries.keys().forEach { key ->
            val kind = ALLOWED[key] ?: return@forEach
            val value = entries.opt(key) ?: return@forEach
            val line = when (kind) {
                Kind.Bool -> (value as? Boolean)?.let { "$key = $it" }
                    ?: (value as? String)?.let { s ->
                        when (s.trim().lowercase()) {
                            "true", "1" -> "$key = true"
                            "false", "0" -> "$key = false"
                            else -> null
                        }
                    }
                Kind.Number -> numberText(value)?.let { "$key = $it" }
                Kind.String -> (value as? String)?.let { "$key = ${tomlString(it)}" }
                Kind.Array -> (value as? JSONArray)?.let { arr ->
                    if (arr.length() == 2) {
                        val a = numberText(arr.opt(0)) ?: return@let
                        val b = numberText(arr.opt(1)) ?: return@let
                        "$key = [$a, $b]"
                    } else null
                }
                Kind.Strings -> (value as? JSONArray)?.let { arr ->
                    val items = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
                    "$key = [${items.joinToString(", ") { tomlString(it) }}]"
                }
            }
            line?.let { sb.append(it).append('\n') }
        }
        return sb.toString()
    }

    private fun numberText(v: Any?): String? = when (v) {
        is Number -> {
            val d = v.toDouble()
            // 与桌面端同一套浮点口径：整数不带小数点，其余最多 6 位小数并去掉尾零
            if (d == d.toLong().toDouble()) d.toLong().toString()
            // 固定 Locale.US：某些本地化环境会用逗号做小数点，写出非法 TOML（R25）。
            else String.format(java.util.Locale.US, "%.6f", d).trimEnd('0').trimEnd('.')
        }
        is String -> v.trim().toDoubleOrNull()?.let { numberText(it) }
        else -> null
    }

    private fun tomlString(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(java.util.Locale.US, c.code)) else append(c)
            }
        }
        append('"')
    }

    /** 极简 TOML 解析：只处理顶层 `key = value`，够读谱面配置用（不含表与数组表）。 */
    private object Toml {
        fun parse(text: String): Map<String, Any> {
            val out = linkedMapOf<String, Any>()
            var inSection = false
            text.lineSequence().forEach { raw ->
                // 进入 [section] 后所有键都属于该表，不能误当顶层配置（R25）。
                if (inSection) return@forEach
                val line = stripInlineComment(raw).trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                if (line.startsWith("[")) {
                    inSection = true
                    return@forEach
                }
                val eq = line.indexOf('=')
                if (eq <= 0) return@forEach
                val key = line.substring(0, eq).trim().trim('"')
                val rest = line.substring(eq + 1).trim().removeSuffix(",").trim()
                parseValue(rest)?.let { out[key] = it }
            }
            return out
        }

        /** 去掉字符串之外的 `#` 行内注释，使 `offset = 0.5 # comment` 合法。 */
        private fun stripInlineComment(line: String): String {
            var quoted = false
            var escaped = false
            for (i in line.indices) {
                val c = line[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (c == '\\' && quoted) {
                    escaped = true
                    continue
                }
                if (c == '"') {
                    quoted = !quoted
                    continue
                }
                if (c == '#' && !quoted) return line.substring(0, i)
            }
            return line
        }

        private fun parseValue(text: String): Any? {
            if (text.isEmpty()) return null
            if (text.startsWith("\"")) {
                val end = text.lastIndexOf('"')
                if (end <= 0) return null
                return text.substring(1, end).replace("\\\"", "\"").replace("\\\\", "\\")
            }
            if (text.startsWith("[")) {
                val end = text.lastIndexOf(']')
                if (end < 0) return null
                val body = text.substring(1, end).trim()
                if (body.isEmpty()) return emptyList<Any>()
                return splitTopLevel(body).mapNotNull { parseValue(it.trim()) }
            }
            if (text == "true") return true
            if (text == "false") return false
            text.toLongOrNull()?.let { return it }
            text.toDoubleOrNull()?.let { return it }
            return null
        }

        /** 按逗号切，但跳过字符串里的逗号。 */
        private fun splitTopLevel(body: String): List<String> {
            val parts = mutableListOf<String>()
            val cur = StringBuilder()
            var inString = false
            var escaped = false
            body.forEach { c ->
                when {
                    escaped -> { cur.append(c); escaped = false }
                    c == '\\' && inString -> { cur.append(c); escaped = true }
                    c == '"' -> { cur.append(c); inString = !inString }
                    c == ',' && !inString -> { parts += cur.toString(); cur.clear() }
                    else -> cur.append(c)
                }
            }
            if (cur.isNotEmpty()) parts += cur.toString()
            return parts
        }
    }
}
