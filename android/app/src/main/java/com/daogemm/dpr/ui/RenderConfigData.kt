package com.daogemm.dpr.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.daogemm.dpr.settings.GameSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * DPR 桌面版渲染参数的完整镜像。
 *
 * 字段顺序、标签、默认值都取自上游 `src/model.ts` 的 DEFAULT_RENDER_CONFIG 与
 * `src/components/ConfigView.vue`；引擎侧 `dps::Config` 是 `#[serde(default)]`
 * 且不 `deny_unknown_fields`，所以这里可以把整份配置原样发过去，认识的自然生效，
 * 桌面端独有的字段被忽略也不会报错。
 */

sealed interface FieldType {
    data object Switch : FieldType
    data object Number : FieldType
    data object Text : FieldType
    data object Color : FieldType
    data object Time : FieldType
    data class Options(val items: List<String>) : FieldType
}

data class FieldDef(
    val key: String,
    val label: String,
    val type: FieldType,
    val default: Any,
    /**
     * 桌面端三级菜单（PhiSubMenu）：非空表示这一行有「齿轮微调弹窗」。
     * 开关型：开关打开时行尾才出现齿轮；非开关型（gearAlways）齿轮常驻。
     */
    val children: List<FieldDef> = emptyList(),
    /** 非开关字段的齿轮常驻（桌面端 inline 型：按键透明度 / 打击特效染色 / 打击特效透明度）。 */
    val gearAlways: Boolean = false,
) {
    companion object {
        fun sw(key: String, label: String, default: Boolean = false) = FieldDef(key, label, FieldType.Switch, default)
        fun num(key: String, label: String, default: Number) = FieldDef(key, label, FieldType.Number, default)
        fun text(key: String, label: String, default: String = "") = FieldDef(key, label, FieldType.Text, default)
        fun time(key: String, label: String, default: Number = 0) = FieldDef(key, label, FieldType.Time, default)
        fun color(key: String, label: String, default: String = "") = FieldDef(key, label, FieldType.Color, default)
        fun opt(key: String, label: String, items: List<String>, default: String) =
            FieldDef(key, label, FieldType.Options(items), default)
    }
}

/** 给一个开关字段挂上齿轮微调弹窗里的子项。 */
private fun FieldDef.with(vararg sub: FieldDef): FieldDef = copy(children = sub.toList())

/** 非开关字段（输入框）齿轮常驻。 */
private fun FieldDef.gear(): FieldDef = copy(gearAlways = true)

data class SectionDef(val id: String, val title: String, val fields: List<FieldDef>)

object RenderConfigData {
    private const val PREFS = "dpr_render_config"
    private const val KEY_VALUES = "values"
    /** 配置结构版本：2 = 清掉早期调试留下的 6 秒结束时间。 */
    private const val KEY_SCHEMA = "schema"

    // 导出分辨率 / 帧率由「导出参数」弹窗（渲染页 / 批量页点渲染时弹出）自由填写：
    // 留空走默认 1920x1080 @ 60FPS。两个槽位仍存在配置里（渲染页参数列表不展示），
    // 供导出规格、批量页与引擎配置读取。
    const val DEFAULT_RESOLUTION = "1920x1080"
    const val DEFAULT_FPS = "60"
    const val MAX_EXPORT_WIDTH = 7680
    const val MAX_EXPORT_HEIGHT = 4320
    const val MAX_EXPORT_FPS = 240

    /** 导出规格：分辨率 `width x height` + 帧率 `fps`。 */
    data class ExportFormat(val width: Int, val height: Int, val fps: Int) {
        val resolution: String get() = "${width}x$height"
    }
    private val antiAliasingOptions = listOf("关", "FXAA (快速近似)", "2x多重采样", "4x多重采样", "8x多重采样", "16x多重采样")
    private val encoderOptions = listOf("兼容 - AVC/H.264", "高压缩 - HEVC/H.265", "快速 - MPEG4 (不推荐)")
    private val challengeColors = listOf("白", "绿", "蓝", "红", "金", "彩")
    /** 桌面端 `note-types`：按键替换 / 长条填充的键型选项（存进配置时转小写）。 */
    private val noteTypes = listOf("TAP", "DRAG", "HOLD", "FLICK")
    private val noteTypeKeys = setOf(
        "chartModReplaceTap", "chartModReplaceDrag", "chartModReplaceHold", "chartModReplaceFlick",
        "chartModSpreadHoldNoteType",
    )

    /** 预设配置 / 资源包 / 参数 / 音频 / 玩家 / 更多（对应上游「渲染」分组）。 */
    val renderSections = listOf(
        SectionDef("sec-preset", "预设配置", listOf(
            FieldDef.opt("preset", "预设配置", listOf("默认"), "默认"),
        )),
        SectionDef("sec-respack", "资源包", listOf(
            FieldDef.text("resPackPath", "资源包路径", "[默认]"),
        )),
        SectionDef("sec-params", "参数", listOf(
            FieldDef.sw("hardwareAccel", "硬件加速", true),
            FieldDef.num("renderScale", "渲染分辨率", 1.0),
            FieldDef.opt("dynamicBitrateControl", "动态码率", listOf("开", "关"), "开"),
            FieldDef.sw("renderLoading", "加载界面"),
            FieldDef.sw("aggressiveChart", "激进优化").with(
                FieldDef.sw("aggressiveNote", "按键激进优化"),
                FieldDef.sw("aggressiveParticle", "粒子激进优化"),
            ),
            FieldDef.sw("forceAspectRatio", "强制宽高比", true),
            FieldDef.sw("foldAnimation", "折叠式入场", true),
            FieldDef.opt("antiAliasing", "抗锯齿", antiAliasingOptions, "8x多重采样"),
            FieldDef.opt("encoder", "编码器", encoderOptions, "兼容 - AVC/H.264"),
            FieldDef.opt("quality", "质量参数", listOf("24", "28", "35", "40"), "28"),
            FieldDef.num("aspectWidth", "宽 : 高（宽）", 16),
            FieldDef.num("aspectHeight", "宽 : 高（高）", 9),
            FieldDef.opt("maxParticles", "粒子限制", listOf("低", "中", "高"), "低"),
            FieldDef.time("previewStart", "预览开始时间"),
            FieldDef.time("previewEnd", "预览结束时间"),
            FieldDef.time("endingLength", "结算场景时长"),
            FieldDef.time("playStartTime", "渲染起始时间"),
            FieldDef.time("playEndTime", "渲染结束时间"),
            FieldDef.text("fileNameFormat", "文件名格式", "%date% %time% %file%"),
        )),
        SectionDef("sec-audio", "音频", listOf(
            FieldDef.num("volumeMusic", "音乐音量", 0.5),
            FieldDef.num("volumeSfx", "音效音量", 0.4),
            FieldDef.num("musicLeftGain", "音乐左声道", 1),
            FieldDef.num("musicRightGain", "音乐右声道", 1),
            FieldDef.num("sfxLeftGain", "按键音左声道", 1),
            FieldDef.num("sfxRightGain", "按键音右声道", 1),
            FieldDef.sw("separateTracks", "分离音轨"),
            FieldDef.sw("stereoHit", "立体按键"),
            FieldDef.num("limitThreshold", "音效限幅", 0.5),
            FieldDef.sw("hires", "无损音频"),
            FieldDef.sw("loudnessEqualization", "音乐响度均衡 (-16 LUFS)"),
            FieldDef.sw("audioMixOptimization", "混音优化", true),
            FieldDef.sw("forceLimit", "强制限幅", true),
        )),
        SectionDef("sec-player", "玩家", listOf(
            FieldDef.text("playerAvatar", "玩家头像"),
            FieldDef.num("playerRks", "玩家 RKS", 17),
            FieldDef.opt("challengeColor", "课题模式颜色", challengeColors, "彩"),
            FieldDef.num("challengeRank", "课题模式等级", 52),
            FieldDef.text("playerName", "玩家名", "DaogeMM"),
        )),
    )

    /** 谱面信息横幅下面的表单。 */
    val chartInfoFields = listOf(
        FieldDef.text("info.name", "曲名"),
        FieldDef.text("info.composer", "曲师"),
        FieldDef.text("info.charter", "谱师"),
        FieldDef.text("info.illustrator", "画师"),
        FieldDef.text("info.chart", "谱面文件"),
        FieldDef.text("info.music", "音乐文件"),
        FieldDef.text("info.illustration", "曲绘文件"),
        FieldDef.text("diff", "难度标识"),
        FieldDef.num("lvl", "定数", 1),
        FieldDef.text("difficulty", "难度文本"),
        FieldDef.num("offsetMs", "偏移（毫秒）", 0),
        FieldDef.num("scoreTotal", "总分", 1000000),
    )

    /** 谱面分组：元素 / 界面 / 按键 / 判定线 / 噪域 / 谱面修改 / 更多。 */
    val chartSections = listOf(
        SectionDef("sec-render-item", "元素", listOf(
            FieldDef.sw("renderNote", "按键", true),
            FieldDef.sw("renderDoubleHint", "双押提示", true),
            FieldDef.sw("particle", "打击特效", true),
            FieldDef.sw("particleSquare", "特效粒子", true),
            FieldDef.sw("renderLine", "判定线", true),
            FieldDef.sw("renderBlockArea", "噪域", true),
            FieldDef.sw("renderBg", "背景", true),
            FieldDef.sw("renderUiPause", "暂停按钮", true),
            FieldDef.sw("renderUiName", "曲目名称", true),
            FieldDef.sw("renderUiScore", "分数", true),
            FieldDef.sw("renderUiDifficulty", "难度", true),
            FieldDef.sw("renderUiLevel", "定数", true),
            FieldDef.sw("renderUiCombo", "连击数", true),
            FieldDef.sw("renderUiBar", "进度条", true),
            FieldDef.sw("renderExtra", "附加着色器", true),
        )),
        SectionDef("sec-chart-bg", "界面", listOf(
            FieldDef.sw("effectChartInput", "附加着色器限制"),
            FieldDef.sw("renderBgDim", "背景暗淡开关", true),
            FieldDef.num("fadeAbove", "上隐窗口", 0),
            FieldDef.num("fadeBelow", "下隐窗口", 0),
            FieldDef.num("chartRatio", "谱面缩放", 1),
            FieldDef.num("backgroundDim", "背景暗淡", 0.1),
            FieldDef.num("bgBlurriness", "背景模糊", 80),
            FieldDef.text("watermark", "水印"),
            FieldDef.text("combo", "COMBO 文字", "AUTOPLAY"),
            FieldDef.color("solidBg", "纯色背景"),
            FieldDef.text("customDifficulty", "自定义难度"),
            FieldDef.sw("chartDebugUi", "界面调试").with(
                FieldDef.num("chartDebugUiAnchorX", "锚点 X", 0),
                FieldDef.num("chartDebugUiAnchorY", "锚点 Y", -0.75),
                FieldDef.num("chartDebugUiSize", "文本大小", 0.9),
                FieldDef.num("chartDebugUiAlpha", "文本透明度", 1),
                FieldDef.sw("chartDebugUiNoteCount", "按键数量", true),
                FieldDef.sw("chartDebugUiTap", "TAP 数"),
                FieldDef.sw("chartDebugUiHold", "HOLD 数"),
                FieldDef.sw("chartDebugUiFlick", "FLICK 数"),
                FieldDef.sw("chartDebugUiDrag", "DRAG 数"),
                FieldDef.sw("chartDebugUiBpm", "实时 BPM"),
                FieldDef.sw("chartDebugUiBpmColor", "实时 BPM 染色"),
                FieldDef.num("chartDebugUiBpmTextOffset", "染色文本距离", 0.04),
                FieldDef.num("chartDebugUiBpmTextSize", "染色文本字号", 0.4),
            ),
        )),
        SectionDef("sec-chart-key", "按键", listOf(
            FieldDef.sw("noteUniformScale", "Note 等比缩放"),
            FieldDef.sw("holdPartialCover", "Hold 尾部遮罩"),
            FieldDef.sw("negativeLengthHold", "允许负长度 Hold"),
            FieldDef.sw("hideNotesOnNegativeLineAlpha", "隐藏负透明度判定线 Note", true),
            FieldDef.num("holdParticleIntervalRatio", "Hold 打击特效间隔倍率", 1),
            FieldDef.num("noteScale", "按键缩放", 1),
            FieldDef.num("chartDebugNote", "按键调试", 0),
            FieldDef.color("notecolor", "按键染色"),
            FieldDef.sw("noiseNote", "噪域按键").with(
                FieldDef.sw("noiseNoteTint", "噪域按键染色"),
            ),
            FieldDef.sw("noteSplitStretch", "拉伸按键优化"),
            FieldDef.num("noteAlpha", "按键透明度", 1).gear().with(
                FieldDef.num("tapAlpha", "TAP 透明度", 1),
                FieldDef.num("holdAlpha", "HOLD 透明度", 1),
                FieldDef.num("flickAlpha", "FLICK 透明度", 1),
                FieldDef.num("dragAlpha", "DRAG 透明度", 1),
            ),
            FieldDef.num("holdBodyAlpha", "长按条透明度", 1),
            FieldDef.num("holdWidthScale", "长按条宽度", 1),
            FieldDef.color("hitcolor", "打击特效染色").gear().with(
                FieldDef.color("hitFxColorTap", "打击特效 TAP 颜色"),
                FieldDef.color("hitFxColorHold", "打击特效 HOLD 颜色"),
                FieldDef.color("hitFxColorFlick", "打击特效 FLICK 颜色"),
                FieldDef.color("hitFxColorDrag", "打击特效 DRAG 颜色"),
            ),
            FieldDef.num("hitFxScale", "打击特效大小", 1),
            FieldDef.num("hitFxAlpha", "打击特效透明度", 1).gear().with(
                FieldDef.num("hitFxAlphaTap", "打击特效 TAP 透明度", 1),
                FieldDef.num("hitFxAlphaHold", "打击特效 HOLD 透明度", 1),
                FieldDef.num("hitFxAlphaFlick", "打击特效 FLICK 透明度", 1),
                FieldDef.num("hitFxAlphaDrag", "打击特效 DRAG 透明度", 1),
            ),
        )),
        SectionDef("sec-chart-line", "判定线", listOf(
            FieldDef.sw("renderLineExtra", "其他判定线", true),
            FieldDef.color("linecolor", "判定线染色"),
            FieldDef.num("chartDebugLine", "判定线调试", 0),
            FieldDef.num("lineLength", "判定线长度", 6),
            FieldDef.num("lineThicknessScale", "判定线粗细", 1),
            FieldDef.num("lineAlpha", "判定线不透明度", 1),
            FieldDef.sw("noiseLine", "噪域判定线").with(
                FieldDef.sw("noiseLineTint", "噪域判定线染色"),
            ),
        )),
        SectionDef("sec-block-area", "噪域", listOf(
            FieldDef.sw("blockAreaNoiseBlotch", "噪声斑点", true),
            FieldDef.sw("blockAreaDistort", "噪域扭曲", true),
            FieldDef.sw("blockAreaSpark", "噪域火花", true),
            FieldDef.sw("blockAreaHover", "噪域打击光晕", true),
            FieldDef.sw("simplifiedBlockArea", "简化噪域").with(
                FieldDef.sw("directBlockHollow", "直接镂空"),
                FieldDef.sw("simplifiedBlockAreaText", "简化噪域文字"),
                FieldDef.sw("blockAreaReuse", "噪域复用"),
                FieldDef.num("blockAreaAlpha", "简化噪域不透明度", 0.25),
                FieldDef.color("blockAreaColor", "简化噪域颜色", "#E61A1A"),
                FieldDef.color("simplifiedBlockAreaTextColor", "简化噪域文字颜色", "#FF6094"),
                FieldDef.color("simplifiedBlockAreaTextPaleColor", "简化噪域文字淡色", "#FFFFFF"),
            ),
            FieldDef.sw("blockAreaReveal", "噪域调试").with(
                FieldDef.sw("blockAreaRevealCutouts", "反转区挖空", true),
                FieldDef.sw("blockAreaRevealOutline", "白边框", true),
                FieldDef.num("blockAreaRevealAlpha", "填充不透明度", 0.5),
            ),
            FieldDef.sw("blockAreaDrawOnTop", "噪域置于着色器上层"),
            FieldDef.sw("blockAreaIgnoreSkin", "忽略谱面噪域皮肤"),
            FieldDef.num("blockAreaDensity", "噪域密度", 2.5),
            FieldDef.color("blockAreaNormalColor", "噪域颜色", "#E61A1A"),
            FieldDef.num("blockAreaDisplaceStrength", "扭曲强度", 0.15),
            FieldDef.num("blockAreaPixelScale", "颗粒大小", 6),
            FieldDef.num("blockAreaDisplaceSpeed", "流动速度", 1.5),
            FieldDef.num("blockAreaNoiseRadius", "噪声半径", 0.48),
            FieldDef.num("blockAreaHoverRadius", "打击光晕半径", 0.5),
            FieldDef.num("blockAreaNoiseSmoothness", "噪声平滑度", 1),
            FieldDef.num("blockAreaEdgeNoise", "边缘破碎", 1),
            FieldDef.sw("blockAreaSwapActivation", "激活性对调"),
            FieldDef.num("blockAreaColorRadius", "取色半径", 1),
            FieldDef.num("blockAreaFillStrength", "背景混入", 0.667),
            FieldDef.num("blockAreaColorBlur", "取色模糊", 0),
            FieldDef.num("blockAreaNoiseEvoSpeed", "噪点演化速度", 0.03),
            FieldDef.num("blockAreaDisplaceBlend", "明暗对比", 0.411),
            FieldDef.num("blockAreaEdgeOpacity", "边界不透明度", 0.8),
            FieldDef.color("blockAreaEdgeColor", "边界颜色", "#FF5454"),
            FieldDef.num("blockAreaGlowIntensity", "辉光强度", 0.8),
            FieldDef.color("blockAreaGlowColor", "辉光颜色", "#FF2E2E"),
            FieldDef.num("blockAreaShineSpeed", "流光速度", 37.9),
            FieldDef.num("blockAreaShineBrightness", "流光亮度", 0.12),
            FieldDef.num("blockAreaDisabledOpacity", "未激活不透明度", 0.4),
            FieldDef.color("blockAreaSparkColor", "火花颜色", "#FF4949"),
            FieldDef.num("blockAreaSparkOpacity", "火花强度", 5.69),
            FieldDef.num("blockAreaSparkHueShift", "火花抖动", 0.2),
            FieldDef.num("blockAreaSparkDisplace", "火花位移", 2.39),
            FieldDef.color("blockAreaNoiseTint", "噪域色调", "#FF0000"),
        )),
        SectionDef("sec-chart-mod", "谱面修改", listOf(
            FieldDef.sw("pureConfigChart", "纯配置谱面").with(
                FieldDef.sw("pureConfigChartSideLines", "竖判定线", true),
                FieldDef.sw("pureConfigChartNoise", "按键噪域", true),
                FieldDef.num("pureConfigChartLineY", "判定线高度", 0.1),
                FieldDef.num("pureConfigChartSpeed", "按键流速", 2.8),
                FieldDef.num("pureConfigChartSideX", "竖判定线位置", 0.05),
                FieldDef.num("pureConfigChartAngle", "竖直判定角度", 45),
                FieldDef.num("pureConfigChartNoiseHeight", "噪域矩形高度", 0.1),
                FieldDef.num("pureConfigChartNoiseWidth", "噪域矩形宽度", 1.1),
                FieldDef.num("pureConfigChartNoiseTime", "噪域时间窗", 0.13),
                FieldDef.num("pureConfigChartNoiseDelay", "噪域延后视窗", 0),
            ),
            FieldDef.sw("chartModHide", "隐藏按键"),
            FieldDef.sw("rotaryChart", "旋转式谱面").with(
                FieldDef.num("rotaryChartSpeed", "角速度", 150),
                FieldDef.num("rotaryChartRadius", "圆半径", 0.35),
                FieldDef.sw("rotaryChartOverlap", "重叠按键", true),
                FieldDef.sw("rotaryChartArc", "弧线长条", true),
                FieldDef.num("rotaryChartOffset", "多押按键偏移", 0.06),
            ),
            FieldDef.sw("sweepChart", "扫线式谱面").with(
                FieldDef.num("sweepChartSpeed", "扫动速度", 0.55),
                FieldDef.num("sweepChartSafe", "安全区", 0.28),
                FieldDef.num("sweepChartFade", "浮现开始", 0.5),
                FieldDef.num("sweepChartWindow", "浮现结束", 0.4),
                FieldDef.num("sweepChartEarlyAlpha", "未轮到透明度", 1),
                FieldDef.sw("sweepChartHintDirection", "双押提示方向", true),
            ),
            FieldDef.sw("chartModArrange", "陈列按键").with(
                FieldDef.num("chartModArrangeGap", "站位间隔", 0.169),
                FieldDef.num("chartModArrangeLineY", "基准线高度", 0.1),
                FieldDef.num("chartModArrangeSpeed", "按键流速", 2.8),
            ),
            FieldDef.sw("chartModReplace", "按键替换").with(
                FieldDef.opt("chartModReplaceTap", "TAP", noteTypes, "TAP"),
                FieldDef.opt("chartModReplaceDrag", "DRAG", noteTypes, "DRAG"),
                FieldDef.opt("chartModReplaceHold", "HOLD", noteTypes, "HOLD"),
                FieldDef.opt("chartModReplaceFlick", "FLICK", noteTypes, "FLICK"),
            ),
            FieldDef.sw("chartModRandom", "随机按键"),
            FieldDef.sw("chartModRandomSpeed", "随机流速").with(
                FieldDef.num("chartModRandomSpeedMin", "流速倍率下限", 0.2),
                FieldDef.num("chartModRandomSpeedMax", "流速倍率上限", 2.0),
            ),
            FieldDef.sw("chartModRandomPos", "随机位置").with(
                FieldDef.num("chartModRandomPosRange", "随机幅度", 0.84),
            ),
            FieldDef.sw("chartModSpreadHold", "长条填充").with(
                FieldDef.opt("chartModSpreadHoldNoteType", "填充键型", noteTypes, "HOLD"),
                FieldDef.num("chartModSpreadHoldInterval", "填充间隔", 4.0),
            ),
            FieldDef.sw("chartModExtendHold", "长条延长").with(
                FieldDef.num("chartModExtendHoldBlank", "结尾留白", 1.0),
            ),
            FieldDef.sw("chartModCopy", "复制音符").with(
                FieldDef.num("chartModCopyTimes", "复制份数", 2),
                FieldDef.num("chartModCopyOffset", "居中偏移", 0),
            ),
        )),
        SectionDef("sec-more-chart", "更多", listOf(
            FieldDef.sw("alphaTint", "透明度染色"),
            FieldDef.sw("preserveFramebuffer", "拖影效果"),
            FieldDef.sw("ghostEffect", "鬼影效果"),
            FieldDef.sw("transparentBg", "透明背景"),
            FieldDef.sw("hitFxRandomFlip", "打击特效随机反转").with(
                FieldDef.num("hitFxRandomFlipChance", "反转概率", 0.5),
            ),
            FieldDef.sw("hitFxFollowRotation", "打击特效跟随按键旋转"),
            FieldDef.sw("renderJudgeRange", "判定范围").with(
                FieldDef.sw("judgeRangeNoiseOcclusion", "判定范围被噪域遮蔽", true),
                FieldDef.num("judgeRangeTime", "判定范围显现时间", 1.0),
                FieldDef.num("judgeRangeAlpha", "判定范围不透明度", 0.1),
                FieldDef.num("judgeRangeTransition", "判定范围过渡时间", 0.7),
                FieldDef.num("judgeRangeWidth", "Tap/Hold 判定范围宽度", 1.9),
                FieldDef.num("judgeRangeWidthFlick", "Flick/Drag 判定范围宽度", 2.1),
                FieldDef.num("judgeRangeLength", "判定范围长度", 5.0),
                FieldDef.color("judgeRangeColor", "判定范围颜色", "#FFFFFF"),
            ),
            FieldDef.sw("renderPendingNote", "待判按键").with(
                FieldDef.color("pendingNoteColor", "待判按键颜色", "#FF2E2E"),
            ),
            FieldDef.sw("blockAreaLava", "岩浆噪域"),
            FieldDef.sw("flipChart", "谱面颠倒"),
            FieldDef.sw("flipUi", "界面颠倒"),
            FieldDef.sw("blockAreaForcePosition", "强制定位").with(
                FieldDef.sw("blockAreaForceShow", "强制定位范围着色"),
                FieldDef.sw("blockAreaForceInvert", "反向强制定位"),
                FieldDef.sw("blockAreaForceKeepNoise", "保留原噪域"),
                FieldDef.num("blockAreaForceHeight", "强制定位矩形高度", 0.2),
                FieldDef.num("blockAreaForceWidth", "强制定位矩形宽度", 1.9),
                FieldDef.num("blockAreaForceTime", "强制定位时间窗", 3.0),
                FieldDef.num("blockAreaForceDelay", "强制定位延后视窗", 0.3),
            ),
            FieldDef.opt("judgeMode", "判定模式", listOf("默认", "强制 Good", "强制 Bad"), "默认"),
            FieldDef.num("judgeOffset", "判定偏移（毫秒）", 0),
            FieldDef.opt("speed", "速度", listOf("0.25", "0.5", "0.75", "1.0", "1.25", "1.5", "1.75", "2.0"), "1"),
            FieldDef.num("fade", "上隐/下隐", 0),
            FieldDef.num("mirrorAngle", "镜像角度", 0),
            FieldDef.sw("roman", "罗马模式"),
            FieldDef.sw("chinese", "中文模式"),
            FieldDef.sw("noteOutline", "按键描边"),
            FieldDef.sw("renderUiMilthm", "Milthm UI").with(
                FieldDef.num("milthmHitFxScale", "Milthm 打击特效大小", 0.7),
                FieldDef.num("milthmHitFxRange", "Milthm 粒子散射范围", 0.5),
                FieldDef.num("milthmHoldFxInterval", "Milthm 长条特效间隔", 0.04),
                FieldDef.num("milthmScatterSize", "Milthm 粒子大小", 1.4),
            ),
            FieldDef.sw("noteBounce", "正弦轨迹").with(
                FieldDef.num("noteBounceAmplitude", "轨迹幅度 A", 0.05),
                FieldDef.num("noteBounceOmega", "轨迹角频率 ω", 12.566),
                FieldDef.num("noteBouncePhase", "轨迹相位 φ", 0),
                FieldDef.sw("noteBounceAbsolute", "轨迹整体绝对值"),
            ),
            FieldDef.sw("reverse", "谱面倒放"),
            FieldDef.sw("stutterSpeed", "卡顿变速").with(
                FieldDef.num("stutterSpeedInterval", "卡顿周期", 0.2),
                FieldDef.num("stutterSpeedFreeze", "卡顿冻结比例", 0.8),
            ),
        )),
    )

    /**
     * 不在渲染页参数列表里单独成行、但批量页 / 导出规格仍要读的槽位：
     * 由「导出参数」弹窗读写（`RenderConfigData.exportFormat()` / `setExportFormat()`）。
     * 类型是文本，弹窗里可以填任意合法分辨率 / 帧率，不再限制成固定档位。
     * 放进 [allFields] 是为了让 [get] 与 [toEngineJson] 的正常路径不用特判。
     */
    private val fixedFields = listOf(
        FieldDef.text("resolution", "分辨率", DEFAULT_RESOLUTION),
        FieldDef.text("fps", "FPS", DEFAULT_FPS),
    )

    /** 不单独成行、只在齿轮弹窗里编辑的字段（调试文本的逗号名单）。 */
    private val hiddenFields = listOf(
        FieldDef.text("chartDebugLineFields", "判定线调试项", "id,parent,height,ulp,z,aui,anchor,kind"),
        FieldDef.text("chartDebugNoteFields", "按键调试项", "line,time,height,base,speed,above,fake,angle"),
        // 谱面自带的难度文本原值：界面「难度文本」格与它一致时不下发 config.difficulty，
        // 否则加载页会在「定数」大号字里再画一遍整串，底下小号档位又画一个（两个 AT）。
        FieldDef.text("info.difficulty", "谱面难度文本原值"),
    )

    /** 递归展开：子项也要进 allFields，否则默认值/类型转换/落盘都会漏掉。 */
    private fun flatten(fields: List<FieldDef>): List<FieldDef> =
        fields.flatMap { listOf(it) + flatten(it.children) }

    val allFields: List<FieldDef> =
        flatten(renderSections.flatMap { it.fields }) + chartInfoFields +
            flatten(chartSections.flatMap { it.fields }) + fixedFields + hiddenFields

    /** 键 → 字段定义。toEngineJson 用它把输入框里可能残留的字符串强制转回引擎要的类型。 */
    private val fieldByKey: Map<String, FieldDef> = allFields.associateBy { it.key }

    /** 键 → 值。包含 UI 槽位键（如 encoder、aspectWidth），不会原样发给引擎。 */
    val values: LinkedHashMap<String, Any> = LinkedHashMap()

    /** 配置联动改了别的字段时自增，让各字段控件重新读取 [values]（对应桌面端 Vue 的响应式）。 */
    var revision by mutableStateOf(0)
        private set

    /** 互斥的三项整帧保留方式：打开一个就关掉另外两个（桌面端 useRenderConfig.ts 同款）。 */
    private val frameKeepKeys = listOf("ghostEffect", "preserveFramebuffer", "transparentBg")

    /** 字段是否应显示：需要附带资源包的项在缺包时隐藏（桌面端 MoreChartSection 的 v-if）。 */
    fun isFieldVisible(packs: Map<String, Boolean>, key: String): Boolean = when (key) {
        "noteOutline" -> packs["appendant.outline"] == true
        "blockAreaLava" -> packs["appendant.lava"] == true
        "renderUiMilthm" -> packs["appendant.milthm"] == true
        else -> true
    }

    /** 字段是否可编辑：拖影 / 鬼影 / 透明背景压住背景，罗马模式压住中文模式。 */
    fun isFieldEnabled(key: String): Boolean {
        val trail = values["preserveFramebuffer"] == true
        val ghost = values["ghostEffect"] == true
        val transparent = values["transparentBg"] == true
        return when (key) {
            "renderBg", "backgroundDim", "bgBlurriness" -> !(trail || ghost || transparent)
            "antiAliasing" -> !(trail || ghost)
            "chinese" -> values["roman"] != true
            else -> true
        }
    }

    /** 写入一个值并处理联动；有别的字段被联动改动时刷新界面。 */
    fun setWithCoupling(key: String, value: Any) {
        values[key] = value
        var touched = false
        if (key in frameKeepKeys && value == true) {
            frameKeepKeys.filter { it != key }.forEach { other ->
                if (values[other] == true) {
                    values[other] = false
                    touched = true
                }
            }
        }
        if (key == "roman" && value == true && values["chinese"] == true) {
            values["chinese"] = false
            touched = true
        }
        if (touched) revision++
    }

    private val colorKeys: Set<String> = allFields.filter { it.type is FieldType.Color }.map { it.key }.toSet()
    /** 这三个在引擎里是 `#RRGGBB` 字符串，不是 rgb 数组，不能套 hexToRgb。 */
    private val stringColorKeys = setOf(
        "notecolor", "hitcolor", "linecolor",
        "hitFxColorTap", "hitFxColorDrag", "hitFxColorHold", "hitFxColorFlick",
    )
    /** 引擎里是 `Option<[f32;3]>` 的可空颜色：空串必须传 null，绝不能回退成白色。 */
    private val optionalColorKeys = setOf(
        "solidBg",
        "blockAreaEdgeColor", "blockAreaGlowColor", "blockAreaSparkColor", "blockAreaNoiseTint",
    )

    init {
        reset()
    }

    fun reset() {
        values.clear()
        allFields.forEach { values[it.key] = it.default }
    }

    fun load(context: Context) {
        reset()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_VALUES, null) ?: return
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (values.containsKey(k)) {
                    val v = obj.get(k)
                    // 键型在配置里存小写（tap/drag/hold/flick），下拉框里显示大写。
                    values[k] = if (k in noteTypeKeys) v.toString().uppercase() else v
                }
            }
        }
        // 老配置里可能存着桌面端留下的 4K/120fps 档位或空串：统一规整成合法值，
        // 非法 / 留空回退默认 1080P60（不强制覆盖用户选过的合法分辨率 / 帧率）。
        values["resolution"] = normalizeResolution(values["resolution"]?.toString())
        values["fps"] = normalizeFps(values["fps"]?.toString())
        // v3 迁移：早期调试时把「渲染结束时间」写成了 6 秒并持久化了，导致导出只有 6 秒。
        //
        // v2 那次只把内存里的值清了、却顺手把 schema 标成了 2，JSON 里的 6 还留在盘上；
        // 下次启动不再迁移，6 又读回来了 —— 所以一直「依旧 6 秒」。这次清完必须一起写盘。
        if (prefs.getInt(KEY_SCHEMA, 1) < 3) {
            listOf("playStartTime", "playEndTime", "previewStart", "previewEnd")
                .forEach { values[it] = 0 }
            val obj = JSONObject()
            values.forEach { (k, v) -> obj.put(k, v) }
            prefs.edit()
                .putString(KEY_VALUES, obj.toString())
                .putInt(KEY_SCHEMA, 3)
                .apply()
        }
    }

    fun save(context: Context) {
        val obj = JSONObject()
        values.forEach { (k, v) -> obj.put(k, v) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_VALUES, obj.toString())
            .putInt(KEY_SCHEMA, 3)
            .apply()
    }

    /**
     * 设置页改了与渲染面板重叠的字段时，把值同步进来。
     *
     * 这些键在 [toEngineJson] 里会被渲染面板的值覆盖，如果不同步，设置页改了也白改。
     * 只动重叠项，渲染页其它上百个参数原样保留。
     */
    fun applySettings(
        musicVolume: Float,
        sfxVolume: Float,
        offsetMs: Float,
        speed: Float,
        showJudgeRange: Boolean,
    ) {
        values["volumeMusic"] = musicVolume.toDouble()
        values["volumeSfx"] = sfxVolume.toDouble()
        values["offsetMs"] = offsetMs.toDouble()
        values["speed"] = speed.toString()
        values["renderJudgeRange"] = showJudgeRange
    }

    fun get(key: String): Any = values[key] ?: allFields.first { it.key == key }.default

    fun set(key: String, value: Any) {
        values[key] = value
    }

    /**
     * 解析分辨率文本：`1920x1080`（分隔符兼容 `X` / `×`，忽略首尾空白）。
     * 返回原始 `(宽, 高)`；格式不对、不是整数或超出 `[64, 7680] x [64, 4320]` 时返回 null。
     * 这里**不**校验奇偶：弹窗据此区分「格式错」和「奇数宽高」并给出不同提示。
     */
    fun parseResolution(text: String?): Pair<Int, Int>? {
        val s = text?.trim().orEmpty()
        if (s.isEmpty()) return null
        val parts = s.split('x', 'X', '×')
        if (parts.size != 2) return null
        val w = parts[0].trim().toIntOrNull() ?: return null
        val h = parts[1].trim().toIntOrNull() ?: return null
        if (w < 64 || h < 64 || w > MAX_EXPORT_WIDTH || h > MAX_EXPORT_HEIGHT) return null
        return w to h
    }

    /** 解析帧率文本（整数 FPS，1..[MAX_EXPORT_FPS]）；留空 / 非法返回 null。 */
    fun parseFps(text: String?): Int? {
        val s = text?.trim().orEmpty()
        if (s.isEmpty()) return null
        val v = s.toIntOrNull() ?: return null
        return if (v in 1..MAX_EXPORT_FPS) v else null
    }

    /** 分辨率规整成 `WxH`：宽高向下对齐到偶数（YUV420），留空 / 非法回退默认 1920x1080。 */
    fun normalizeResolution(text: String?): String {
        val p = parseResolution(text) ?: return DEFAULT_RESOLUTION
        return "${p.first and -2}x${p.second and -2}"
    }

    /** 帧率规整成整数文本，留空 / 非法回退默认 60。 */
    fun normalizeFps(text: String?): String = (parseFps(text) ?: 60).toString()

    /**
     * 解析「导出参数」弹窗里用户填的两个输入框：
     * 留空走默认 `1920x1080` / `60`；填了但非法（格式错、奇数宽高、超范围、非整数帧率）
     * 返回 null，由弹窗标红提示、不关闭。
     */
    fun parseExportFormat(resText: String?, fpsText: String?): ExportFormat? {
        val r = resText?.trim().orEmpty()
        val f = fpsText?.trim().orEmpty()
        val (w, h) = if (r.isEmpty()) {
            1920 to 1080
        } else {
            val p = parseResolution(r) ?: return null
            if (p.first % 2 != 0 || p.second % 2 != 0) return null
            p
        }
        val fps = if (f.isEmpty()) 60 else parseFps(f) ?: return null
        return ExportFormat(w, h, fps)
    }

    /** 当前配置里的导出规格（读 `resolution` / `fps` 槽位；非法或留空回退 1080P60）。 */
    fun exportFormat(): ExportFormat {
        val (w, h) = parseResolution(values["resolution"]?.toString()) ?: (1920 to 1080)
        val fps = parseFps(values["fps"]?.toString()) ?: 60
        return ExportFormat((w and -2).coerceAtLeast(64), (h and -2).coerceAtLeast(64), fps)
    }

    /** 写入导出规格并落盘（弹窗确认时调用）。 */
    fun setExportFormat(context: Context, format: ExportFormat) {
        values["resolution"] = format.resolution
        values["fps"] = format.fps.toString()
        save(context)
    }

    /** 生成引擎 `Config` JSON。UI 槽位键做一次换算，颜色字符串换成 [r,g,b]。 */
    fun toEngineJson(base: JSONObject = JSONObject()): String {
        val out = JSONObject(base.toString())
        // 引擎 Config 是强类型 serde：任何字段类型不对都会让**整份** JSON 解析失败，
        // 进而回落 Config::default()（所有效果都是 true）——表现就是「开关关不掉」。
        // 这里按字段定义把每个值强制转成引擎期望的类型，输入框里残留的字符串也不会漏过去。
        fun put(key: String, value: Any) {
            if (key in uiOnlyKeys) return
            val coerced: Any? = when {
                // notecolor/hitcolor/linecolor 在引擎里是 `#RRGGBB` 字符串（非 Option），空串照传。
                key in stringColorKeys -> value?.toString()?.trim().orEmpty()
                // 键型：UI 显示 TAP/DRAG/HOLD/FLICK，引擎认小写 tap/drag/hold/flick。
                key in noteTypeKeys -> value?.toString()?.trim()?.lowercase().orEmpty()
                // Option<[f32;3]> 的可空颜色：为空必须传 null，不能回退成白色。
                key in optionalColorKeys -> {
                    val s = value?.toString()?.trim().orEmpty()
                    if (s.isEmpty()) JSONObject.NULL else hexToRgb(s)
                }
                // 其余颜色都是必填 [f32;3]，空串回退白色，绝不能传 null（否则整份解析失败）。
                key in colorKeys -> hexToRgb(value as? String)
                else -> when (fieldByKey[key]?.type) {
                    is FieldType.Switch -> when (value) {
                        is Boolean -> value
                        else -> value.toString().equals("true", ignoreCase = true)
                    }
                    is FieldType.Number, is FieldType.Time -> {
                        val num = when (value) {
                            is Number -> value.toDouble()
                            else -> value.toString().toDoubleOrNull() ?: 0.0
                        }
                        // NaN / Infinity 会让 serde 解析整份配置失败并回落默认（R24）。
                        if (!num.isFinite()) return
                        if (fieldByKey[key]?.type is FieldType.Time) maxOf(0.0, num) else num
                    }
                    else -> value
                }
            }
            out.put(key, coerced)
        }
        values.forEach { (k, v) -> put(k, v) }

        // 耦合（桌面端 config/couplings.ts 的 applyCouplings）：
        // 鬼影 / 拖影 / 透明背景互斥，且都会压掉背景；拖影 / 鬼影还要压掉抗锯齿（安卓本就单采样）。
        val trail = values["preserveFramebuffer"] == true
        val ghost = values["ghostEffect"] == true
        val transparent = values["transparentBg"] == true
        if (ghost) {
            out.put("preserveFramebuffer", false)
            out.put("transparentBg", false)
        } else if (trail) {
            out.put("transparentBg", false)
        }
        if (trail || ghost || transparent) out.put("renderBg", false)
        if (trail || ghost) {
            out.put("sampleCount", 1)
            out.put("fxaa", false)
        }
        if (values["roman"] == true) out.put("chinese", false)
        // Rizline 谱面统一使用 Phi 样式（上游 2026-12 起固定开启，界面不再提供开关）。
        out.put("rizlinePhiStyle", true)

        // 难度文本：与谱面自带一致时不下发 config.difficulty（交给引擎按 info.difficulty 自己拼）。
        val diffText = values["difficulty"]?.toString().orEmpty()
        val origDiffText = values["info.difficulty"]?.toString().orEmpty()
        if (origDiffText.isNotEmpty() && diffText == origDiffText) out.put("difficulty", "")

        // 换算类字段：导出弹窗选的分辨率同时决定引擎的 `aspectRatio`（整条成片的
        // 宽高比与布局）；填了合法分辨率时以它为准，留空 / 非法才回退参数区的「宽 : 高」。
        val res = parseResolution(values["resolution"]?.toString())
        if (res != null) {
            val (w, h) = res.first.and(-2) to res.second.and(-2)
            out.put("aspectRatio", (w.toFloat() / h).toDouble())
            out.put("resolution", JSONArray().put(w).put(h))
        } else {
            val aw = (values["aspectWidth"] as? Number)?.toFloat() ?: 16f
            val ah = (values["aspectHeight"] as? Number)?.toFloat() ?: 9f
            if (ah != 0f) out.put("aspectRatio", (aw / ah).toDouble())
        }

        when (values["antiAliasing"] as? String) {
            "关" -> { out.put("sampleCount", 1); out.put("fxaa", false) }
            "FXAA (快速近似)" -> { out.put("sampleCount", 1); out.put("fxaa", true) }
            "2x多重采样" -> { out.put("sampleCount", 2); out.put("fxaa", false) }
            "4x多重采样" -> { out.put("sampleCount", 4); out.put("fxaa", false) }
            "16x多重采样" -> { out.put("sampleCount", 16); out.put("fxaa", false) }
            else -> { out.put("sampleCount", 8); out.put("fxaa", false) }
        }
        // 安卓 GLES 的多重采样 FBO 在这个渲染管线上解析不出来：开 2x 以上时文字会变成
        // 竖条纹、背景中间整块变黑（桌面端 GL 正常）。所以安卓一律单采样，抗锯齿交给
        // FXAA（`fxaa` 仍在「抗锯齿」下拉里单独控制）。
        out.put("sampleCount", 1)
        out.put("fxaa", (values["antiAliasing"] as? String) == "FXAA (快速近似)")
        when (values["encoder"] as? String) {
            "高压缩 - HEVC/H.265" -> { out.put("hevc", true); out.put("mpeg4", false) }
            "快速 - MPEG4 (不推荐)" -> { out.put("hevc", false); out.put("mpeg4", true) }
            else -> { out.put("hevc", false); out.put("mpeg4", false) }
        }
        when (values["judgeMode"] as? String) {
            "强制 Good" -> { out.put("allGood", true); out.put("allBad", false) }
            "强制 Bad" -> { out.put("allGood", false); out.put("allBad", true) }
            else -> { out.put("allGood", false); out.put("allBad", false) }
        }
        when (values["maxParticles"] as? String) {
            "中" -> out.put("maxParticles", 25000)
            "高" -> out.put("maxParticles", 200000)
            else -> out.put("maxParticles", 5000)
        }
        when (values["challengeColor"] as? String) {
            "白" -> out.put("challengeColor", "white")
            "绿" -> out.put("challengeColor", "green")
            "蓝" -> out.put("challengeColor", "blue")
            "红" -> out.put("challengeColor", "red")
            "金" -> out.put("challengeColor", "golden")
            else -> out.put("challengeColor", "rainbow")
        }
        val dynamic = values["dynamicBitrateControl"] as? String != "关"
        // 「加载界面」在引擎里叫 `enter_animation`（桌面端也是 `enter_animation = render_loading`）：
        // 开 = 加载页多停 1 秒再向右滑出；关 = 装载完直接进谱面。
        out.put("enter_animation", values["renderLoading"] != false)
        out.put("dynamicBitrateControl", dynamic)
        out.put("bitrate", values["quality"]?.toString() ?: "28")
        out.put("offset", ((values["offsetMs"] as? Number)?.toDouble() ?: 0.0) / 1000.0)
        out.put("judgeOffset", ((values["judgeOffset"] as? Number)?.toDouble() ?: 0.0) / 1000.0)
        // 应用定位为纯自动渲染工具：不再接受手动打谱，关闭交互触控。
        out.put("interactive", false)
        out.put("renderUiPause", values["renderUiPause"] != false)
        out.put("renderUiCombo", values["renderUiCombo"] != false)
        out.put("renderUiScore", values["renderUiScore"] != false)
        out.put("renderUiName", values["renderUiName"] != false)
        out.put("renderUiDifficulty", values["renderUiDifficulty"] != false)
        out.put("renderUiLevel", values["renderUiLevel"] != false)
        out.put("renderUiBar", values["renderUiBar"] != false)
        // 应用定位为纯自动渲染工具：始终开 autoplay，不再依赖手动打谱。
        out.put("autoplay", true)
        // `speed` 在 UI 里是下拉字符串，引擎 `Config.speed` 是 f32。直接把字符串写进
        // JSON 会让 serde 解析整份配置失败，引擎回落默认值 —— 表现为「设置页所有开关
        // 都没用」。这里统一转成数字。
        val speedRaw = values["speed"]?.toString() ?: base.optString("speed", "1.0")
        out.put("speed", speedRaw.toDoubleOrNull() ?: base.optDouble("speed", 1.0))
        // 引擎的 `resPackPath: Option<String>` 只有 null 才走内置皮肤。UI 上「[默认]」
        // 必须翻译成 JSON null，否则会去找一个叫「[默认]」的目录，谱面直接加载失败。
        val respack = values["resPackPath"]?.toString()?.trim().orEmpty()
        out.put(
            "resPackPath",
            if (respack.isEmpty() || respack == "[默认]" || respack == "默认") JSONObject.NULL else respack,
        )
        return out.toString()
    }

    /** 按渲染面板当前参数生成一组导出规格（编码器 / 质量参数在此生效）。 */
    fun exportSpec(width: Int, height: Int, fps: Int): com.daogemm.dpr.engine.ExportSpec {
        val mime = when (get("encoder").toString()) {
            "高压缩 - HEVC/H.265" -> android.media.MediaFormat.MIMETYPE_VIDEO_HEVC
            "快速 - MPEG4 (不推荐)" -> android.media.MediaFormat.MIMETYPE_VIDEO_MPEG4
            else -> android.media.MediaFormat.MIMETYPE_VIDEO_AVC
        }
        val quality = get("quality").toString().toIntOrNull() ?: 28
        return com.daogemm.dpr.engine.ExportSpec(width, height, fps, mime, quality)
    }

    /** 导出用的引擎配置：自动演示、关交互，其它参数沿用渲染面板。 */
    fun exportEngineJson(): String {
        val out = JSONObject(toEngineJson())
        out.put("autoplay", true)
        out.put("interactive", false)
        return out.toString()
    }

    /**
     * 装载某张谱面时要发给引擎的配置：工作配置 + 谱面自带的 `config.toml`。
     *
     * 谱面根上的配置会盖过用户当前的参数 —— 这是 DPE「生成谱面」的产物（谱面修改、
     * 噪域播放器）生效的唯一途径，引擎自己完全不认识 `config.toml`。四个装载点
     * （预览、游玩、单曲导出、批量导出）都走这里，避免有人漏掉。
     */
    fun engineJsonFor(chartPath: String, forExport: Boolean = false): String {
        val base = if (forExport) exportEngineJson() else toEngineJson()
        return com.daogemm.dpr.chart.ChartConfig.merge(base, chartPath)
    }

    /**
     * 交互游玩 / 预览用的配置：在 [engineJsonFor] 基础上**恢复交互**。
     *
     * `interactive` 是引擎暂停界面的总开关：`game.rs` 里那三个图标（返回 / 重试 / 继续）
     * 的命中测试整段包在 `if res.config.interactive` 里，为 false 时界面照样画出来、
     * 但点不动 —— 这就是「暂停界面点不了」的根源。左上角那个常驻暂停图标同理。
     *
     * 导出不受影响：`Cmd::Export` 会自己把 `interactive` 按回 false 并隐藏暂停按钮，
     * 所以放开它不会让出片的画面上多出工字条或者按钮。
     *
     * 必须在 `ChartConfig.merge` **之后**写：谱面自带的 `config.toml` 可能带着
     * `interactive = false`（DPE 生成的谱面就是），先写会被它盖掉。
     */
    fun playEngineJsonFor(chartPath: String, autoplay: Boolean = true, settings: GameSettings? = null): String {
        val out = JSONObject(engineJsonFor(chartPath))
        out.put("interactive", true)
        // 游玩要玩家自己打：必须关掉 AUTOPLAY，否则 Judge::update 直接走 auto_play_update
        // 早退，玩家的点击根本不进判定 —— 表现就是「能进谱面但点不动」。
        // 预览（自动演示）保持 autoplay=true。mods 是位掩码，NORMAL=0 / AUTOPLAY=1。
        var mods = if (autoplay) 1 else 0
        // 判定机制（DPS 设置页同款）只作用于手动游玩；预览 / 导出照旧宽判。
        if (!autoplay && settings != null) {
            mods = mods or settings.judgeMods()
            out.put("judgeCustomWindows", settings.judgeWindowsJson())
        }
        out.put("mods", mods)
        out.put("autoplay", autoplay)
        return out.toString()
    }

    /** `playStartTime` / `playEndTime` 支持 `12.5` 与 `mm:ss(.ss)` 两种写法。 */
    fun parseTime(key: String): Float {
        val raw = get(key).toString().trim()
        if (raw.isBlank() || raw == "0") return 0f
        return runCatching {
            if (raw.contains(":")) {
                val parts = raw.split(":")
                var v = 0.0
                parts.forEach { v = v * 60.0 + it.toDouble() }
                v
            } else raw.toDouble()
        }.getOrDefault(0.0).toFloat()
    }

    private val uiOnlyKeys = setOf(
        "preset", "info.name", "info.composer", "info.charter", "info.illustrator",
        "info.chart", "info.music", "info.illustration",
        "resolution", "antiAliasing", "encoder", "quality", "maxParticles", "judgeMode",
        "challengeColor", "dynamicBitrateControl", "offsetMs", "scoreTotal",
        "fileNameFormat", "aspectWidth", "aspectHeight", "endingLength",
        "previewStart", "previewEnd", "playStartTime", "playEndTime",
        "info.difficulty",
        // customDifficulty 是引擎 Config 的真字段，必须下发（之前误列成 UI-only 导致开关无效）。
    )

    private fun hexToRgb(s: String?): JSONArray {
        val arr = JSONArray()
        val v = s?.trim().orEmpty()
        if (v.startsWith("#") && v.length >= 7) {
            runCatching {
                arr.put(v.substring(1, 3).toInt(16) / 255f)
                arr.put(v.substring(3, 5).toInt(16) / 255f)
                arr.put(v.substring(5, 7).toInt(16) / 255f)
                return arr
            }
        }
        return arr.put(1).put(1).put(1)
    }

}
