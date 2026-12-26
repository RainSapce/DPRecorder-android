package com.daogemm.dpr.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.daogemm.dpr.chart.ChartConfig
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.chart.ChartRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一类修改：`flag` 是它的开关，`entries` 是它要写进 `config.toml` 的键。
 *
 * 与桌面端 `ChartModView.vue` 的 `MOD_SPECS` 一一对应。这几项**共用一套状态机**：
 * 它们不改谱面文件，只往新谱面的 `config.toml` 里写一组开关，引擎装载时按这些开关
 * 在内存里重排判定线与按键（`dps::core::chart_mod`）。
 */
private data class ModSpec(
    val key: String,
    val label: String,
    val flag: String,
    val params: List<ParamSpec> = emptyList(),
)

/** 一个参数：`key` 是 config.toml 里的键名。 */
private data class ParamSpec(
    val key: String,
    val label: String,
    val default: Any,
    val options: List<String>? = null,
    /** true = 用 ✅/❌ 开关（布尔参数），否则用数字/下拉输入框。 */
    val isBool: Boolean = false,
)

/** 按键类型。注意必须定义在 [MOD_SPECS] 之前：顶层属性按文件顺序初始化。 */
private val noteTypes = listOf("tap", "drag", "hold", "flick")

/**
 * 按键那一层的六个功能。它们**可以同时开**，落地顺序就是勾选的先后 —— 配置里的
 * `chartModOrder` 记着这张表，引擎按同一个次序逐个落地。
 */
private val MOD_SPECS = listOf(
    ModSpec(
        "replace", "按键替换", "chartModReplace",
        listOf(
            ParamSpec("chartModReplaceTap", "TAP →", "tap", noteTypes),
            ParamSpec("chartModReplaceDrag", "DRAG →", "drag", noteTypes),
            ParamSpec("chartModReplaceHold", "HOLD →", "hold", noteTypes),
            ParamSpec("chartModReplaceFlick", "FLICK →", "flick", noteTypes),
        ),
    ),
    ModSpec("random", "随机按键", "chartModRandom"),
    ModSpec(
        "random_speed", "随机流速", "chartModRandomSpeed",
        listOf(
            ParamSpec("chartModRandomSpeedMin", "最小倍率", 0.8),
            ParamSpec("chartModRandomSpeedMax", "最大倍率", 1.2),
        ),
    ),
    ModSpec(
        "random_pos", "随机位置", "chartModRandomPos",
        listOf(ParamSpec("chartModRandomPosRange", "位置范围", 0.5)),
    ),
    ModSpec(
        "spread", "长条填充", "chartModSpreadHold",
        listOf(
            ParamSpec("chartModSpreadHoldNoteType", "填充键型", "tap", noteTypes),
            ParamSpec("chartModSpreadHoldInterval", "间隔（拍）", 0.25),
        ),
    ),
    ModSpec(
        "extend", "长条延长", "chartModExtendHold",
        listOf(ParamSpec("chartModExtendHoldBlank", "尾部留白（秒）", 0.5)),
    ),
    ModSpec(
        "copy", "复制音符", "chartModCopy",
        listOf(
            ParamSpec("chartModCopyTimes", "复制次数", 2),
            ParamSpec("chartModCopyOffset", "间隔（秒）", 0.5),
        ),
    ),
)

/**
 * DPE「谱面修改」页（桌面端 `ChartModView.vue`）。
 *
 * 页面分三段，与桌面端一致：
 *   1. **谱面**：勾选源谱面 —— 勾几张就一次生成几张；
 *   2. **配置**：七类互斥的修改 + 按键那一层的六个功能；
 *   3. **输出**：`dpe/modify` 里已经生成过的谱面。
 *
 * 互斥规则与桌面端 `config/chartModOrder` 相同：纯配置谱面 / 隐藏按键 / 陈列按键 / 谱面融合 /
 * 采音对比 / 按键那一类，同一时刻只有一类生效 —— 勾上哪一类，另外几类整个关掉。原因是它们
 * 各自都把整张谱面重排一遍，叠在一起只会互相覆盖。
 */
@Composable
fun ChartModScreen(
    repo: ChartRepository,
    onTab: (String) -> Unit,
    onPreview: (ChartEntry) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // ── 谱面列表与勾选 ──
    var charts by remember { mutableStateOf<List<ChartEntry>>(emptyList()) }
    val selected = remember { mutableStateListOf<String>() }
    var listOpen by remember { mutableStateOf(true) }

    // ── 互斥的几大类 ──
    var pureConfig by remember { mutableStateOf(false) }
    var hide by remember { mutableStateOf(false) }
    var rotary by remember { mutableStateOf(false) }
    var sweep by remember { mutableStateOf(false) }
    var arrange by remember { mutableStateOf(false) }
    var merge by remember { mutableStateOf(false) }

    // ── 按键那一层：开关 + 落地顺序 ──
    val modOn = remember { mutableStateMapOf<String, Boolean>() }
    val order = remember { mutableStateListOf<String>() }
    val params = remember { mutableStateMapOf<String, Any>() }

    // 参数默认值
    remember { MOD_SPECS.forEach { s -> s.params.forEach { params[it.key] = it.default } } }
    remember {
        params["pureConfigChartLineY"] = 0.1
        params["pureConfigChartSpeed"] = 3.0
        params["pureConfigChartSideLines"] = false
        params["pureConfigChartSideX"] = 0.4
        params["pureConfigChartAngle"] = 60.0
        params["pureConfigChartNoise"] = false
        params["pureConfigChartNoiseHeight"] = 0.2
        params["pureConfigChartNoiseWidth"] = 1.9
        params["pureConfigChartNoiseTime"] = 3.0
        params["pureConfigChartNoiseDelay"] = 0.3
        params["chartModArrangeGap"] = 0.1
        params["chartModArrangeLineY"] = 0.1
        params["chartModArrangeSpeed"] = 3.0
        // 旋转式谱面（与纯配置同级的整谱重排）
        params["rotaryChartSpeed"] = 150.0
        params["rotaryChartRadius"] = 0.35
        params["rotaryChartOverlap"] = true
        params["rotaryChartOffset"] = 0.06
        params["rotaryChartArc"] = true
        // 扫线式谱面
        params["sweepChartSpeed"] = 0.55
        params["sweepChartSafe"] = 0.28
        params["sweepChartWindow"] = 0.4
        params["sweepChartFade"] = 0.5
        params["sweepChartEarlyAlpha"] = 1.0
        params["sweepChartHintDirection"] = true
    }

    // ── 输出 ──
    var outputs by remember { mutableStateOf<List<File>>(emptyList()) }
    var info by remember { mutableStateOf<String?>(null) }

    // 产物落到公共 Downloads：与桌面端「打开输出目录」一致，用户能直接在文件管理器里找到。
    // targetSdk 28 走 legacy 外部存储，需 WRITE_EXTERNAL_STORAGE（生成前申请）。
    val outputDir = remember {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DPRecorder/修改铺面")
    }

    // 没有谱面库了：要改哪张谱面就从系统文件选择器里挑（可多选，一次改一批）
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val rejected = mutableListOf<String>()
            val taken = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching { repo.take(uri) }.getOrElse {
                        val name = com.daogemm.dpr.chart.IncomingFile.displayName(context, uri).ifBlank { "未命名文件" }
                        rejected += "$name：${it.message.orEmpty()}"
                        null
                    }
                }
            }
            if (taken.isEmpty()) {
                info = rejected.firstOrNull() ?: "这些文件里没有能读的谱面"
                return@launch
            }
            val merged = (charts + taken).distinctBy { it.path }
            charts = merged
            // 新挑进来的自动勾上，省一次点击
            taken.forEach { if (it.path !in selected) selected.add(it.path) }
            info = if (rejected.isEmpty()) "已加入 ${taken.size} 张"
            else "已加入 ${taken.size} 张，拒绝 ${rejected.size} 张：${rejected.first()}"
        }
    }

    suspend fun refreshOutputs() {
        outputs = withContext(Dispatchers.IO) {
            outputDir.listFiles()?.filter { it.isDirectory }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        refreshOutputs()
    }

    /** 开关互斥：打开 [which]，把同组的其它几类关掉。 */
    fun exclusive(which: String) {
        when (which) {
            "pure" -> { hide = false; rotary = false; sweep = false; arrange = false; merge = false; modOn.clear(); order.clear() }
            "hide" -> { pureConfig = false; rotary = false; sweep = false; arrange = false; merge = false; modOn.clear(); order.clear() }
            "rotary" -> { pureConfig = false; hide = false; sweep = false; arrange = false; merge = false; modOn.clear(); order.clear() }
            "sweep" -> { pureConfig = false; hide = false; rotary = false; arrange = false; merge = false; modOn.clear(); order.clear() }
            "arrange" -> { pureConfig = false; hide = false; rotary = false; sweep = false; merge = false; modOn.clear(); order.clear() }
            "merge" -> { pureConfig = false; hide = false; rotary = false; sweep = false; arrange = false; modOn.clear(); order.clear() }
            else -> {
                // 按键那一类：一旦开了其中任何一项，上面几个整张重排的都得关掉
                pureConfig = false; hide = false; rotary = false; sweep = false; arrange = false; merge = false
            }
        }
    }

    fun toggleMod(spec: ModSpec, on: Boolean) {
        if (on) {
            exclusive("mod")
            modOn[spec.key] = true
            if (spec.key !in order) order.add(spec.key)
        } else {
            modOn[spec.key] = false
            order.remove(spec.key)
        }
    }

    /** 当前生效的按键类修改，按落地顺序。 */
    fun activeKeys(): List<String> {
        val enabled = MOD_SPECS.filter { modOn[it.key] == true }.map { it.key }
        return order.filter { it in enabled } + enabled.filter { it !in order }
    }

    fun canGenerate(): Boolean =
        selected.isNotEmpty() && (pureConfig || hide || rotary || sweep || arrange || merge || activeKeys().isNotEmpty())

    fun buildLabels(): List<String> = when {
        pureConfig -> listOf("纯配置谱面")
        merge -> listOf("谱面融合")
        hide -> listOf("隐藏按键")
        rotary -> listOf("旋转式谱面")
        sweep -> listOf("扫线式谱面")
        arrange -> listOf("陈列按键")
        else -> activeKeys().mapNotNull { key -> MOD_SPECS.firstOrNull { it.key == key }?.label }
    }

    fun buildEntries(): JSONObject {
        val o = JSONObject()
        if (pureConfig) {
            o.put("pureConfigChart", true)
            PARAMS_PURE.forEach { o.put(it, params[it]) }
            return o
        }
        if (hide) { o.put("chartModHide", true); return o }
        if (rotary) {
            o.put("rotaryChart", true)
            listOf("rotaryChartSpeed", "rotaryChartRadius", "rotaryChartOverlap", "rotaryChartOffset", "rotaryChartArc")
                .forEach { o.put(it, params[it]) }
            return o
        }
        if (sweep) {
            o.put("sweepChart", true)
            listOf("sweepChartSpeed", "sweepChartSafe", "sweepChartWindow", "sweepChartFade", "sweepChartEarlyAlpha", "sweepChartHintDirection")
                .forEach { o.put(it, params[it]) }
            return o
        }
        if (arrange) {
            o.put("chartModArrange", true)
            o.put("chartModArrangeGap", params["chartModArrangeGap"])
            o.put("chartModArrangeLineY", params["chartModArrangeLineY"])
            o.put("chartModArrangeSpeed", params["chartModArrangeSpeed"])
            return o
        }
        // 按键那一类：开关 + 各自参数 + 落地顺序
        activeKeys().forEach { key ->
            val spec = MOD_SPECS.first { it.key == key }
            o.put(spec.flag, true)
            spec.params.forEach { o.put(it.key, params[it.key]) }
        }
        o.put("chartModOrder", JSONArray(activeKeys()))
        return o
    }

    fun doGenerate() {
        info = null
        scope.launch {
            val made = mutableListOf<String>()
            var firstError: String? = null
            val labels = buildLabels()
            val entries = buildEntries()

            withContext(Dispatchers.IO) {
                selected.toList().forEach { path ->
                    runCatching {
                        val dest = ChartConfig.generateModified(path, outputDir, labels, entries)
                        made += dest.name
                    }.onFailure { firstError = it.message }
                }
            }
            refreshOutputs()
            info = when {
                made.isNotEmpty() -> "已生成 ${made.size} 份到 Downloads/DPRecorder/修改铺面：${made.joinToString("、")}"
                firstError != null -> "生成失败：$firstError"
                else -> "没有生成任何文件"
            }
        }
    }

    // 产物写公共 Downloads 需要存储权限（targetSdk 28）。拿到结果后再真正生成。
    val writePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) doGenerate()
        else info = "需要存储权限才能把谱面写到 Downloads"
    }

    fun generate() {
        if (!canGenerate()) {
            info = "先勾谱面，再选至少一类修改"
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) doGenerate() else writePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }


    DprScaffold(
        part = Part.Editor,
        activeTab = "谱面修改",
        onTab = onTab,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Phi.BgPage)) {
                DprHairline(Modifier.background(Phi.Border3))
                Row(
                    Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("已选 ${selected.size} 张", color = Phi.TextTertiary, fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    DprButton("生成谱面", { generate() }, accent = true, enabled = canGenerate())
                }
            }
        },
    ) { compact ->
        // ── 内容区 ──
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
                // 1) 谱面
                SectionHeader("谱面${if (charts.isEmpty()) "" else "（${charts.size}）"}", listOpen) { listOpen = !listOpen }
                if (listOpen) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DprButton("选择谱面", {
                            picker.launch(arrayOf("*/*"))
                        }, accent = charts.isEmpty())
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (charts.isEmpty()) "选 .pez / .zip，可多选" else "已勾 ${selected.size} / ${charts.size}",
                            color = Phi.TextCaption, fontSize = 12.sp,
                        )
                    }
                    if (charts.isNotEmpty()) {
                        ChartPickList(
                            charts = charts,
                            selected = selected,
                            onToggle = { p -> if (p in selected) selected.remove(p) else selected.add(p) },
                            onAll = {
                                if (selected.size == charts.size) selected.clear()
                                else { selected.clear(); selected.addAll(charts.map { it.path }) }
                            },
                        )
                    }
                }

                // 2) 配置
                SectionHeader("配置", true) {}
                SubHeader("谱面修改")

                // 纯配置谱面（带参数）
                ModRow(
                    label = "纯配置谱面",
                    on = pureConfig,
                    badge = null,
                    expandable = true,
                    params = PARAMS_PURE.map {
                        ParamSpec(it, pureLabel(it), 0.0)
                    },
                    paramValues = params,
                    onToggle = { on -> if (on) exclusive("pure"); pureConfig = on },
                    onParam = { k, v -> params[k] = v },
                    disabledParams = {
                        when (it) {
                            "pureConfigChartSideX", "pureConfigChartAngle" -> params["pureConfigChartSideLines"] != true
                            in PARAMS_PURE_NOISE -> params["pureConfigChartNoise"] != true
                            else -> false
                        }
                    },
                )
                ModRow("隐藏按键", hide, null, false, emptyList(), params,
                    onToggle = { on -> if (on) exclusive("hide"); hide = on }, onParam = { _, _ -> })
                ModRow("旋转式谱面", rotary, null, true, PARAMS_ROTARY, params,
                    onToggle = { on -> if (on) exclusive("rotary"); rotary = on },
                    onParam = { k, v -> params[k] = v })
                ModRow("扫线式谱面", sweep, null, true, PARAMS_SWEEP, params,
                    onToggle = { on -> if (on) exclusive("sweep"); sweep = on },
                    onParam = { k, v -> params[k] = v })
                ModRow("陈列按键", arrange, null, true,
                    listOf(
                        ParamSpec("chartModArrangeGap", "间距", 0.1),
                        ParamSpec("chartModArrangeLineY", "基准线", 0.1),
                        ParamSpec("chartModArrangeSpeed", "流速", 3.0),
                    ),
                    params,
                    onToggle = { on -> if (on) exclusive("arrange"); arrange = on },
                    onParam = { k, v -> params[k] = v })
                ModRow("谱面融合", merge, null, false, emptyList(), params,
                    onToggle = { on -> if (on) exclusive("merge"); merge = on }, onParam = { _, _ -> })

                Spacer(Modifier.height(2.dp))

                // 按键那一层：六个功能，各自一个开关 + 可展开的参数
                MOD_SPECS.forEach { spec ->
                    val idx = activeKeys().indexOf(spec.key)
                    ModRow(
                        label = spec.label,
                        on = modOn[spec.key] == true,
                        badge = if (idx >= 0) idx + 1 else null,
                        expandable = spec.params.isNotEmpty(),
                        params = spec.params,
                        paramValues = params,
                        onToggle = { on -> toggleMod(spec, on) },
                        onParam = { k, v -> params[k] = v },
                    )
                }

                // 3) 输出
                Spacer(Modifier.height(6.dp))
                SectionHeader("输出", true) {}
                if (outputs.isEmpty()) {
                    Text(
                        "生成过的谱面会出现在这里",
                        color = Phi.TextTertiary, fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                } else {
                    outputs.forEach { dir ->
                        OutputRow(dir) {
                            outputs = outputs - dir
                            info = "已删除 ${dir.name}"
                        }
                    }
                }

                info?.let {
                    Text(it, color = Phi.Accent, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                }
                Spacer(Modifier.height(10.dp))
            }
    }
}

private val PARAMS_PURE = listOf(
    "pureConfigChartLineY", "pureConfigChartSpeed",
    "pureConfigChartSideLines", "pureConfigChartSideX", "pureConfigChartAngle",
    "pureConfigChartNoise", "pureConfigChartNoiseHeight", "pureConfigChartNoiseWidth",
    "pureConfigChartNoiseTime", "pureConfigChartNoiseDelay",
)

/** 旋转式谱面参数：开关与默认值同桌面端 defaults.json。 */
private val PARAMS_ROTARY = listOf(
    ParamSpec("rotaryChartSpeed", "角速度", 150.0),
    ParamSpec("rotaryChartRadius", "圆半径", 0.35),
    ParamSpec("rotaryChartOverlap", "重叠按键", true, isBool = true),
    ParamSpec("rotaryChartOffset", "多押偏移", 0.06),
    ParamSpec("rotaryChartArc", "弧线长条", true, isBool = true),
)

/** 扫线式谱面参数。 */
private val PARAMS_SWEEP = listOf(
    ParamSpec("sweepChartSpeed", "扫动速度", 0.55),
    ParamSpec("sweepChartSafe", "安全区", 0.28),
    ParamSpec("sweepChartWindow", "浮现结束", 0.4),
    ParamSpec("sweepChartFade", "浮现开始", 0.5),
    ParamSpec("sweepChartEarlyAlpha", "未轮到透明度", 1.0),
    ParamSpec("sweepChartHintDirection", "双押提示方向", true, isBool = true),
)

private val PARAMS_PURE_NOISE = setOf(
    "pureConfigChartNoiseHeight", "pureConfigChartNoiseWidth",
    "pureConfigChartNoiseTime", "pureConfigChartNoiseDelay",
)

private fun pureLabel(key: String): String = when (key) {
    "pureConfigChartLineY" -> "判定线高度"
    "pureConfigChartSpeed" -> "按键流速"
    "pureConfigChartSideLines" -> "竖判定线"
    "pureConfigChartSideX" -> "竖线 X"
    "pureConfigChartAngle" -> "竖线角度"
    "pureConfigChartNoise" -> "按键噪域"
    "pureConfigChartNoiseHeight" -> "噪域高度"
    "pureConfigChartNoiseWidth" -> "噪域宽度"
    "pureConfigChartNoiseTime" -> "时间窗"
    else -> "延后视窗"
}

// ───────────────────────── 小部件 ─────────────────────────

@Composable
private fun RailRow(label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(30.dp)
            .background(if (active) Phi.BgLayer2 else Color.Transparent)
            .clickable { onClick() }
            .padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(2.dp).height(14.dp).background(if (active) Phi.Accent else Color.Transparent))
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = if (active) Phi.Text else Phi.TextTertiary,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun SectionHeader(title: String, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp).clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).height(18.dp).background(Phi.Accent))
        Spacer(Modifier.width(8.dp))
        Text(title, color = Phi.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(if (open) "▴" else "▾", color = Phi.TextDimmed, fontSize = 10.sp)
    }
}

@Composable
private fun SubHeader(title: String) {
    Row(
        Modifier.fillMaxWidth().height(38.dp).background(Phi.BgRaised)
            .border(1.dp, Phi.Border2, RectangleShape).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = Phi.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * 一行修改：左侧开关，中间名字与序号，右侧展开按钮。
 *
 * 版式照桌面端 `PhiSubMenu`：`✅/❌` 是开关本身，`badge` 是它在这次转换里的落地次序。
 */
@Composable
private fun ModRow(
    label: String,
    on: Boolean,
    badge: Int?,
    expandable: Boolean,
    params: List<ParamSpec>,
    paramValues: Map<String, Any>,
    onToggle: (Boolean) -> Unit,
    onParam: (String, Any) -> Unit,
    disabledParams: (String) -> Boolean = { false },
) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TogglePair(on, onChange = onToggle)
            Spacer(Modifier.width(10.dp))
            badge?.let {
                Box(
                    Modifier.size(20.dp).background(Phi.Accent, RectangleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("$it", color = Color.White, fontSize = 11.sp)
                }
                Spacer(Modifier.width(6.dp))
            }
            Text(
                label,
                color = if (on) Phi.Text else Phi.TextSecondary,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (expandable) {
                Text(
                    if (open) "▴" else "▾",
                    color = Phi.TextTertiary,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
        if (expandable && open) {
            Column(
                Modifier.fillMaxWidth().padding(start = 76.dp, bottom = 6.dp, top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                params.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(2) { i ->
                            val p = pair.getOrNull(i)
                            if (p == null) Spacer(Modifier.weight(1f))
                            else ParamCell(
                                spec = p,
                                value = paramValues[p.key],
                                disabled = disabledParams(p.key),
                                onChange = { onParam(p.key, it) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ParamCell(
    spec: ParamSpec,
    value: Any?,
    disabled: Boolean,
    onChange: (Any) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.heightIn(min = 44.dp).padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            spec.label,
            color = if (disabled) Phi.TextDimmed else Phi.TextTertiary,
            fontSize = 12.sp,
            modifier = Modifier.width(78.dp),
            maxLines = 1,
        )
        Box(Modifier.weight(1f)) {
            val options = spec.options
            when {
                spec.isBool -> TogglePair(value == true, onChange = { onChange(it) })
                options != null -> OptionField(value.toString(), options, disabled, onChange)
                else -> NumberField(value?.toString() ?: "", disabled, onChange)
            }
        }
    }
}

@Composable
private fun OptionField(current: String, options: List<String>, disabled: Boolean, onChange: (Any) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().height(36.dp)
                .background(if (disabled) Phi.BgLayer1 else Phi.BgSurface)
                .border(1.dp, Phi.Border3, RectangleShape)
                .clickable(enabled = !disabled) { expanded = true }
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(current, Modifier.weight(1f), color = if (disabled) Phi.TextDimmed else Phi.Text, fontSize = 12.sp, maxLines = 1)
            Text("▾", color = Phi.TextDimmed, fontSize = 10.sp)
        }
        DprPopupMenu(expanded = expanded, onDismiss = { expanded = false }, minWidth = 120.dp) {
            options.forEach { item ->
                DprPopupItem(item, fontSize = 11.sp, onClick = { onChange(item); expanded = false })
            }
        }
    }
}

@Composable
private fun NumberField(initial: String, disabled: Boolean, onChange: (Any) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial) }
    androidx.compose.foundation.text.BasicTextField(
        value = text,
        onValueChange = { raw ->
            text = raw
            val v = raw.toDoubleOrNull()
            onChange(v ?: raw)
        },
        singleLine = true,
        enabled = !disabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = androidx.compose.ui.text.TextStyle(
            fontSize = 13.sp,
            color = if (disabled) Phi.TextDimmed else Phi.Text,
        ),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(Phi.Accent),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().height(36.dp)
                    .background(if (disabled) Phi.BgLayer1 else Phi.BgSurface)
                    .border(1.dp, Phi.Border3, RectangleShape)
                    .padding(horizontal = 9.dp),
                contentAlignment = Alignment.CenterStart,
            ) { inner() }
        },
    )
}


/** 谱面勾选列表：一行一张，勾选框 + 曲绘小块 + 名字 + 难度。 */
@Composable
private fun ChartPickList(
    charts: List<ChartEntry>,
    selected: MutableList<String>,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(Phi.BgLayer1)
            .border(1.dp, Phi.Border3, RectangleShape),
    ) {
        Row(
            Modifier.fillMaxWidth().height(42.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("勾选要修改的谱面（勾几张生成几张）", color = Phi.TextTertiary, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(
                if (selected.size == charts.size && charts.isNotEmpty()) "全不选" else "全选",
                color = Phi.Accent, fontSize = 13.sp,
                modifier = Modifier.clickable { onAll() }.padding(8.dp),
            )
        }
        if (charts.isEmpty()) {
            Text(
                "还没有谱面，先去「渲染 → 渲染」页导入",
                color = Phi.TextTertiary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
            )
        }
        charts.take(30).forEach { entry ->
            val checked = entry.path in selected
            Row(
                Modifier.fillMaxWidth().height(54.dp)
                    .background(if (checked) Phi.BgRaised else Color.Transparent)
                    .clickable { onToggle(entry.path) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(18.dp)
                        .background(if (checked) Phi.Accent else Color.Transparent, RectangleShape)
                        .border(1.dp, if (checked) Phi.Accent else Phi.Border3, RectangleShape),
                    contentAlignment = Alignment.Center,
                ) { if (checked) Text("✓", color = Color.White, fontSize = 11.sp) }
                Spacer(Modifier.width(10.dp))
                CoverImage(entry.illustrationPath, Modifier.size(34.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    entry.name, color = Phi.Text, fontSize = 14.sp,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    chartLevelText(entry), color = Phi.TextTertiary, fontSize = 12.sp,
                )
            }
        }
        if (charts.size > 30) {
            Text(
                "还有 ${charts.size - 30} 张未显示，去列表页筛选",
                color = Phi.TextDimmed, fontSize = 9.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/** 一条产物：名字 + 目录，右侧删除。 */
@Composable
private fun OutputRow(dir: File, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(50.dp).background(Phi.BgSurface)
            .border(1.dp, Phi.Border2, RectangleShape).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(dir.name, color = Phi.Text, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "删除", color = Phi.Error, fontSize = 12.sp,
            modifier = Modifier.clickable {
                kotlinx.coroutines.runBlocking(Dispatchers.IO) { dir.deleteRecursively() }
                onDelete()
            }.padding(6.dp),
        )
    }
}
