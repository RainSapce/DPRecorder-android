package com.daogemm.dpr.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 界面配色 = DPRecorder 的 DeepDark 主题（`DPR/src/design/tokens.css` 的 DeepDark 块）。
 *
 * 这套值与引擎自己那套 `dps/src/ui/theme.rs` 同源（都取自 DPR 的 `--phi-*` 令牌），
 * 所以 Compose 的菜单和引擎画的谱面内 HUD 摆在一起不会打架。
 *
 * **全局直角**：DPR 把所有 `--phi-radius-*` 都设成 0（「全局直角」），Vuetify 组件的
 * 圆角一律清零 —— 这里同样把 Compose `Shapes` 全部设成 `0.dp`。唯一保留正圆的只有
 * 头像、时间线圆点这类形象元素，它们自己写 `CircleShape`，不靠这里的令牌。
 */
object Phi {
    // ── 底层背景 / 层级（--phi-bg-*）──
    /** 页面底色（`--phi-bg-page`，bluish-875 `#232324`）。 */
    val BgPage = Color(0xFF232324)
    /** 更暗的一层（`--phi-bg-base`，bluish-950 `#151517`）：弹窗背后压暗。 */
    val BgBase = Color(0xFF151517)
    /** 层级 1（`--phi-bg-layer-1`，bluish-875 `#232324`）：卡片底色。 */
    val BgLayer1 = Color(0xFF232324)
    /** 层级 2（`--phi-bg-layer-2`，bluish-850 `#2c2c2e`）。 */
    val BgLayer2 = Color(0xFF2C2C2E)
    /** 层级 3（`--phi-bg-layer-3`，bluish-800 `#353638`）。 */
    val BgLayer3 = Color(0xFF353638)
    /** 面板 / 卡片底色（DPSSimulator `theme::SURFACE_1`，`#1e1e20`）：在页面底上叠约 4% 白。 */
    val BgSurface = Color(0xFF1E1E20)
    /** 抬一层的分组标题条 / 选中项（DPSSimulator `theme::SURFACE_2`，`#272729`）。 */
    val BgRaised = Color(0xFF272729)
    /** 悬浮强调底（选中 tab 的淡强调色底）。 */
    val AccentSoft = Color(0x1F7AAAFF)

    // ── 侧栏（--phi-nav-*）──
    /** 侧栏底色（`--phi-nav-fill`，bluish-900 `#1b1b1c`）。 */
    val NavFill = Color(0xFF1B1B1C)
    /** 侧栏悬停（`--phi-nav-item-hover`，bluish-850 `#2c2c2e`）。 */
    val NavHover = Color(0xFF2C2C2E)
    /** 侧栏选中项（`--phi-nav-item-active`，bluish-750 `#43454a`）。 */
    val NavActive = Color(0xFF43454A)

    // ── 描边（--phi-border-*）──
    /** 最淡的 1 px 描边（`--phi-border-l1`，`#ffffff0f`）。 */
    val Border1 = Color(0x0FFFFFFF)
    /** 控件描边（`--phi-border-l2`，`#ffffff1f`）。 */
    val Border2 = Color(0x1FFFFFFF)
    /** 控件外框描边（`--phi-border-l3`，`#ffffff29`）。 */
    val Border3 = Color(0x29FFFFFF)
    /** 更实的描边（`--phi-border-l4`，`#fff3` = 20% 白）：二级分区标题前那根小竖条。 */
    val Border4 = Color(0x33FFFFFF)

    // ── 弹窗（`design/dialog.css`）──
    /**
     * 弹窗卡片底：`rgb(21 21 23 / 88%)`。
     *
     * 桌面端每个 `v-dialog` 都套这套皮 —— 直角、1 px 描边、纯白文字，
     * 不许用 Compose/Material 的默认圆角卡片。
     */
    val DialogFill = Color(0xE0151517)
    /** 弹窗遮罩：`.v-overlay__scrim` 改成 `rgb(0 0 0 / 32%)` 之后的值。 */
    val ScrimDim = Color(0x52000000)

    // ── 开关记号（`--phi-static-green-400` / `--phi-static-red-400`）──
    /** 开关「开」那半边的勾。 */
    val SwitchOn = Color(0xFF4ED17E)
    /** 开关「关」那半边的叉。 */
    val SwitchOff = Color(0xFFF25A5A)

    // ── 交互反馈（--phi-interactive-*）──
    /** 悬停叠层（`--phi-interactive-hover`，`#ffffff14`）。 */
    val Hover = Color(0x14FFFFFF)
    /** 按下叠层（`--phi-interactive-active`，`#ffffff24`）。 */
    val Active = Color(0x24FFFFFF)

    // ── 文字（--phi-label-*）──
    /** 正文（`--phi-label-primary`，bluish-50 `#f9fafb`）。 */
    val Text = Color(0xFFF9FAFB)
    /** 次级文字（`--phi-label-secondary`，bluish-300 `#cfd3d6`）。 */
    val TextSecondary = Color(0xFFCFD3D6)
    /** 三级文字（`--phi-label-tertiary`，bluish-400 `#adb2b8`）。 */
    val TextTertiary = Color(0xFFADB2B8)
    /** 说明 / caption（`--phi-label-caption`，bluish-600 `#81858c`）。 */
    val TextCaption = Color(0xFF81858C)
    /** 置灰（`--phi-label-dimmed`，bluish-750 `#43454a`）。 */
    val TextDimmed = Color(0xFF43454A)

    // ── 强调色 / 状态（--phi-accent / --phi-button-info-* / --phi-success 等）──
    /** 强调色（`--phi-accent`，brand-400 `#7aaaff`）：选中态、链接、开关。 */
    val Accent = Color(0xFF7AAAFF)
    /** 强调色的实心填充（`--phi-button-info-fill`，brand-400）。 */
    val AccentFill = Accent
    /** 强调色更实的一档（`--phi-button-info-hover`，brand-500 `#4176e6`）。 */
    val AccentStrong = Color(0xFF4176E6)
    /** 白底按钮上的字（bluish-1000 `#0f1115`）。 */
    val OnPrimary = Color(0xFF0F1115)
    /** 成功（green-500 `#22c55e`）。 */
    val Success = Color(0xFF22C55E)
    /** 警告（amber-500 `#f59e0b`）。 */
    val Warning = Color(0xFFF59E0B)
    /** 错误（`--phi-danger`，red-400 `#f25a5a`）。 */
    val Error = Color(0xFFF25A5A)

    // ── 控件（--phi-input-major / --phi-static-neutral-*）──
    /** 输入框 / 控件底色（`--phi-input-major`，bluish-850 `#2c2c2e`）。 */
    val Input = Color(0xFF2C2C2E)
    /** 滑条已填充段（`--phi-static-neutral-500` `#7f8287`）。 */
    val TrackFill = Color(0xFF7F8287)
    /** 滑条滑块（`--phi-static-neutral-600` `#545557`）。 */
    val TrackThumb = Color(0xFF545557)

    // ── 几何（--phi-radius-*）：全局直角，一律 0 ──
    val RadiusXs = 0.dp
    val RadiusSm = 0.dp
    val RadiusMd = 0.dp
    val RadiusLg = 0.dp
    val RadiusPanel = 0.dp

    /** 0.5 px 描边（界面坐标下的宽度，DPR 用 `0.5px` 做分层）。 */
    val Hairline = 0.5.dp
}

private val DarkColors = darkColorScheme(
    primary = Phi.Accent,
    onPrimary = Phi.OnPrimary,
    primaryContainer = Phi.AccentStrong,
    onPrimaryContainer = Color(0xFFD8E6FF),
    secondary = Phi.TextSecondary,
    onSecondary = Phi.BgPage,
    background = Phi.BgPage,
    onBackground = Phi.Text,
    surface = Phi.BgLayer1,
    onSurface = Phi.Text,
    surfaceVariant = Phi.BgLayer2,
    onSurfaceVariant = Phi.TextTertiary,
    outline = Phi.Border2,
    error = Phi.Error,
    onError = Color.White,
    scrim = Color.Black.copy(alpha = 0.5f),
)

/**
 * 全局直角：DPR 把所有 `--phi-radius-*` 都设成 0，Vuetify 组件的圆角一律清零。
 * 这里同样把 Compose `Shapes` 全部设成 `0.dp`，保持「直角分区、0.5 px 描边分层」
 * 的视觉规格（参照 DSH Desktop）。
 */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp),
)

/**
 * 字体直接用引擎那份 `assets/font.ttf`（Phigros）。
 *
 * 谱面内的曲名、分数是引擎用这套字画的；菜单如果换成系统字体，同一个曲名在进出谱面时
 * 会呈现两种字形 —— 这是「界面不像原版」最直观的一处。
 *
 * 字号对照 DPR 的 `--phi-font-size*` 令牌：
 * `14px` 正文、`13px` 次级、`12px` caption、`16px` 标题、`21px` h1、`19px` h2、`22px` 品牌。
 */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val assets = LocalContext.current.assets
    val family = remember(assets) { FontFamily(Font("font.ttf", assets)) }
    val typography = remember(family) {
        Typography(
            displayLarge = TextStyle(
                fontFamily = family,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.02.sp,
            ),
            headlineLarge = TextStyle(
                fontFamily = family,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
            ),
            headlineMedium = TextStyle(
                fontFamily = family,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            titleLarge = TextStyle(
                fontFamily = family,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            titleMedium = TextStyle(
                fontFamily = family,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            bodyLarge = TextStyle(fontFamily = family, fontSize = 14.sp),
            bodyMedium = TextStyle(fontFamily = family, fontSize = 13.sp),
            bodySmall = TextStyle(fontFamily = family, fontSize = 12.sp),
            labelLarge = TextStyle(
                fontFamily = family,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            labelMedium = TextStyle(
                fontFamily = family,
                fontSize = 12.sp,
                letterSpacing = 0.6.sp,
            ),
            labelSmall = TextStyle(
                fontFamily = family,
                fontSize = 11.sp,
                letterSpacing = 0.6.sp,
            ),
        )
    }
    // 不用系统主题：引擎画面本身就是黑的，浅色主题在切换时会闪屏。
    MaterialTheme(
        colorScheme = DarkColors,
        typography = typography,
        shapes = AppShapes,
        content = content,
    )
}
