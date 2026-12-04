package com.daogemm.dpr.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * 窗口的两个部分，对应桌面端 `DPR/src/parts.ts` 里的 `PARTS`。
 *
 * 桌面端是一个窗口里换「换哪条线」：`Render`（录制/渲染）与 `Editor`（谱面编辑与工具）。
 * 切换器只换左栏一级导航与首页路由，窗口本身不重建 —— 渲染任务、批量列表这些状态还在。
 */
enum class Part(val label: String, val nav: List<String>, val home: String) {
    /** 录制与渲染：渲染 / 批量 / 任务。 */
    Render("Render", listOf("渲染", "批量", "任务"), "渲染"),

    /** 谱面编辑与工具：编辑窗口 / 谱面修改 / 噪域播放器 / Malody 导入。 */
    Editor("Editor", listOf("编辑窗口", "谱面修改", "噪域播放器", "Malody 导入"), "编辑窗口");

    companion object {
        /** 由当前页面的标签反查它属于哪一部分（设置页两边共用，归 Render）。 */
        fun of(tab: String): Part = entries.firstOrNull { tab in it.nav } ?: Render
    }
}

/**
 * 标题栏：`DPRecorder v1.2.8` + `[Render | Editor]` 切换器。
 *
 * 版式取自桌面端 `App.vue` 的 `.phi-titlebar` / `.phi-parts`：切换器是**等宽两格**、
 * 中间一条 1px 分隔线、整体直角，紧挨着版本号。安卓没有窗口概念，所以右侧不画
 * 最小化/最大化/关闭三个按钮。
 *
 * 与旧版的区别：旧版把「渲染/批量/任务/设置」四个标签并排做成一排按钮，这是错的 ——
 * 桌面端那是**左栏导航**，标题栏上只有 Render/Editor 这一个切换器。
 */
@Composable
fun DprTopBar(part: Part, onPart: (Part) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(Phi.NavFill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(12.dp))
        // 品牌块：图标 + 名字 + 版本号
        Box(Modifier.size(14.dp).background(Phi.Accent, RectangleShape))
        Spacer(Modifier.width(7.dp))
        Text("DPRecorder", color = Phi.Text, fontSize = 13.sp)
        Text("  v1.2.8", color = Phi.TextCaption, fontSize = 10.sp)

        Spacer(Modifier.width(12.dp))
        PartSwitcher(part, onPart)
        Spacer(Modifier.weight(1f))
    }
}

/**
 * 顶栏的另一个入口：调用方手里只有「导航标签回调」时用它。
 *
 * 切到某个部分就是跳到那一部分的首页（桌面端 `switchPart` 也是 `router.push(目标首页)`），
 * 所以这里直接把首页标签转过去，调用方不用再写一份 `when`。
 */
@Composable
fun DprTopBarTabs(part: Part, onTab: (String) -> Unit) {
    DprTopBar(part) { target -> onTab(target.home) }
}

/** `<Render | Editor>`：等宽两格、1px 分隔线、直角（桌面端 `.phi-parts` 的取法）。 */
@Composable
private fun PartSwitcher(current: Part, onPart: (Part) -> Unit) {
    Row(
        Modifier
            .height(24.dp)
            .background(Phi.Border2, RectangleShape),
    ) {
        Part.entries.forEachIndexed { i, p ->
            if (i > 0) Spacer(Modifier.width(1.dp).height(24.dp).background(Phi.Border2))
            val active = p == current
            Box(
                Modifier
                    .width(64.dp)
                    .height(24.dp)
                    .background(if (active) Phi.NavActive else Phi.BgBase, RectangleShape)
                    .clickable { onPart(p) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    p.label,
                    color = if (active) Phi.Accent else Phi.TextTertiary,
                    fontSize = 10.sp,
                    letterSpacing = 0.6.sp,
                )
            }
        }
    }
}

@Composable
fun DprGroup(title: String, content: @Composable () -> Unit) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .height(32.dp)
                .background(Phi.BgLayer2)
                .border(1.dp, Phi.Border3, RectangleShape)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { Text(title, color = Phi.Text, fontSize = 13.sp) }
        Column(
            Modifier
                .fillMaxWidth()
                .background(Phi.BgLayer1)
                .border(1.dp, Phi.Border3, RectangleShape)
                .padding(10.dp),
        ) { content() }
    }
}

@Composable
fun DprButton(label: String, onClick: () -> Unit, accent: Boolean = false, enabled: Boolean = true) {
    Box(
        Modifier
            .height(30.dp)
            .background(if (accent) Phi.Accent else Phi.BgLayer2)
            .border(1.dp, if (accent) Phi.Accent else Phi.Border3, RectangleShape)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (!enabled) Phi.TextDimmed else if (accent) Phi.OnPrimary else Phi.Text, fontSize = 11.sp)
    }
}

/**
 * 难度文本。引擎 probe 回来的 `difficulty` / `level` 有时已经是 `"AT Lv.18"` 这种整串，
 * 有时是 `"AT"` + `"18"`，这里统一收敛成 `AT Lv.18`，不会拼出 `AT Lv.18 Lv.AT Lv.18`。
 */
fun chartLevelText(entry: com.daogemm.dpr.chart.ChartEntry?): String {
    if (entry == null) return "—"
    val d = entry.difficulty.trim().replace(Regex("\\s+"), " ")
    val lv = entry.level.trim().replace(Regex("\\s+"), " ")
    if (d.contains("Lv", ignoreCase = true)) return d
    val label = d.substringBefore(' ').ifBlank { "?" }
    if (lv.contains("Lv", ignoreCase = true)) return lv
    return if (lv.isBlank()) label else "$label Lv.$lv"
}

// ───────────────────────── 曲绘 / 斜切（加载页、结算页、渲染页共用）─────────────────────────
/**
 * 斜切变换：`x' = x + kx * y`、`y' = y + ky * x`。
 *
 * Phigros 那套加载页/结算页的卡片、曲绘都是平行四边形，Compose 没有现成的 shear，
 * 用 DrawTransform 拼一个 4×4 矩阵（列主序）套在内容外面。
 */
fun Modifier.shear(kx: Float, ky: Float = 0f): Modifier = this.drawWithContent {
    val m = Matrix()
    m.values[4] = kx
    m.values[1] = ky
    drawContext.canvas.save()
    drawContext.transform.transform(m)
    drawContent()
    drawContext.canvas.restore()
}

/**
 * 曲绘缩小到 [targetWidth] 宽再做多次盒式模糊。
 *
 * minSdk 26，Compose 的 `Modifier.blur` 只在 Android 12+ 生效，所以在 CPU 上把图糊好。
 * 96px 的小图放大回全屏后就是柔和的色块，代价可以忽略。
 */
fun decodeBlurred(path: String, targetWidth: Int = 96, radius: Int = 3, passes: Int = 3): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetWidth * 2) sample *= 2
    val raw = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: return null
    val w = targetWidth
    val h = max(1, raw.height * w / raw.width)
    val small = Bitmap.createScaledBitmap(raw, w, h, true)
    if (small !== raw) raw.recycle()
    val blurred = boxBlur(small, radius, passes)
    if (blurred !== small) small.recycle()
    return blurred.asImageBitmap()
}

private fun boxBlur(src: Bitmap, radius: Int, passes: Int): Bitmap {
    val w = src.width
    val h = src.height
    val buf = IntArray(w * h)
    src.getPixels(buf, 0, w, 0, 0, w, h)
    val tmp = IntArray(w * h)
    repeat(passes) {
        blurAxis(buf, tmp, w, h, radius, horizontal = true)
        blurAxis(tmp, buf, w, h, radius, horizontal = false)
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(buf, 0, w, 0, 0, w, h)
    return out
}

private fun blurAxis(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
    val len = if (horizontal) w else h
    val lines = if (horizontal) h else w
    for (line in 0 until lines) {
        for (i in 0 until len) {
            var a = 0
            var rr = 0
            var gg = 0
            var bb = 0
            var n = 0
            for (d in -r..r) {
                val j = (i + d).coerceIn(0, len - 1)
                val p = if (horizontal) src[line * w + j] else src[j * w + line]
                a += (p ushr 24) and 0xFF
                rr += (p ushr 16) and 0xFF
                gg += (p ushr 8) and 0xFF
                bb += p and 0xFF
                n++
            }
            val o = if (horizontal) line * w + i else i * w + line
            dst[o] = ((a / n) shl 24) or ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
        }
    }
}

/** 清晰曲绘（不模糊），加载页 / 结算页的大图用。 */
@Composable
fun CoverImage(    path: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    if (path == null) return
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }
    }
    bitmap?.let {
        Image(bitmap = it, contentDescription = null, modifier = modifier, contentScale = contentScale)
    }
}

/** 全屏曲绘模糊背景（加载页 / 结算页的底）。[alpha] 控制强度，[tint] 叠一层色偏。 */@Composable
fun BlurredCoverBackground(
    path: String?,
    modifier: Modifier = Modifier,
    alpha: Float = 0.7f,
    targetWidth: Int = 64,
    tint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(0x66091018),
) {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching { decodeBlurred(path, targetWidth, 4, 3) }.getOrNull()
        }
    }
    Box(modifier.fillMaxSize()) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alpha = alpha,
            )
        }
        Box(Modifier.fillMaxSize().background(tint))
    }
}
