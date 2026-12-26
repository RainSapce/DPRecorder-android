package com.daogemm.dpr.ui

import android.graphics.drawable.ColorDrawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * DPRecorder 的弹窗骨架 —— 规格直接抄桌面端 `DPR/src/design/dialog.css`。
 *
 * 桌面端每个 `v-dialog` 都套同一层皮，所以这里也只能有一份实现，不许各个弹窗自己
 * 用 `AlertDialog` / `Card` 拼：
 *
 * | 项 | 桌面端 | 这里 |
 * | --- | --- | --- |
 * | 遮罩 | `.v-overlay__scrim` → `rgb(0 0 0 / 32%)` | [Phi.ScrimDim] |
 * | 卡片底 | `rgb(21 21 23 / 88%)` | [Phi.DialogFill] |
 * | 描边 | `1px var(--phi-border-l2)` | `1.dp` [Phi.Border2] |
 * | 圆角 | `border-radius: 0 !important` | [RectangleShape] |
 * | 标题 | 居中、`1.5rem`、`font-weight: 400`、纯白 | 20.sp / Normal / [Phi.Text] |
 * | 正文 | 纯白 | [Phi.Text] |
 * | 按钮 | `v-btn variant="text"`，白字、无底 | [PhiDialogButton] |
 *
 * 系统那层窗口遮罩与窗口背景要被掐掉：Compose 的 `Dialog` 默认会铺一层主题 scrim，
 * 再叠上我自己的 32% 黑就变成两层；窗口背景则是主题的 `windowBackground`，
 * 不透明的话「页面变暗」这个效果整个丢掉。
 *
 * @param onDismissRequest 传 `null` 表示不可关闭（导出进行中），此时点遮罩、按返回键都无效。
 */
@Composable
fun PhiDialog(
    title: String,
    onDismissRequest: (() -> Unit)?,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 440.dp,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dismissible = onDismissRequest != null
    Dialog(
        onDismissRequest = { onDismissRequest?.invoke() },
        properties = DialogProperties(
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
            usePlatformDefaultWidth = false,
        ),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            window?.setDimAmount(0f)
            window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        }

        // 桌面端 v-dialog 过渡：淡入 + 轻微放大 0.2s；缓出曲线让放大柔和地停住。
        val enter = remember { Animatable(0f) }
        LaunchedEffect(Unit) { enter.animateTo(1f, tween(PhiDurMs, easing = PhiEaseOut)) }

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = enter.value }
                .background(Phi.ScrimDim)
                .then(
                    if (dismissible) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onDismissRequest?.invoke() }
                    } else {
                        Modifier
                    },
                )
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    // 吃掉落在卡片上的点击，否则会穿到外层遮罩把弹窗关掉。
                    .pointerInput(Unit) { detectTapGestures { } }
                    .graphicsLayer {
                        val s = 0.92f + 0.08f * enter.value
                        scaleX = s
                        scaleY = s
                    }
                    .background(Phi.DialogFill)
                    .border(1.dp, Phi.Border2, RectangleShape)
                    .padding(bottom = 6.dp),
            ) {
                Text(
                    title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 26.dp, end = 26.dp, top = 20.dp, bottom = 8.dp),
                    color = Phi.Text,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Normal,
                    lineHeight = 31.sp,
                    textAlign = TextAlign.Center,
                )
                // 内容区可滚动：横屏手机只有 350~400dp 高，导出参数这类较高的弹窗若把
                // 标题和按钮一起挤出屏幕，底部「开始渲染」就点不到了。weight(1f, fill=false)
                // 让内容放得下时按原高、放不下时只占剩余高度并在内部滚动，标题与按钮始终可见。
                Column(
                    Modifier
                        .padding(horizontal = 22.dp)
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    content = content,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
    }
}

/** 弹窗底部的文字按钮：桌面端 `v-btn variant="text"` —— 无底、无圆角、白字。 */
@Composable
fun PhiDialogButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
) {
    Box(
        Modifier
            .height(44.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = Phi.Text,
            fontSize = 14.sp,
            fontWeight = if (primary) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

/**
 * 弹窗里的一行说明文字（谱名、路径之类）。
 *
 * 桌面端正文是纯白，但这类次级信息在 88% 深底上全白会盖过标题，所以降一档用
 * [Phi.TextSecondary]；真正需要「纯白」的正文由调用方自己写 `Text`。
 */
@Composable
fun PhiDialogLine(text: String, dim: Boolean = true) {
    Text(
        text,
        color = if (dim) Phi.TextSecondary else Phi.Text,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    )
}

/**
 * 单选分段控件 —— 外观照 `config.css` 的 `.cfg-radio`：
 * 一圈 `--phi-border-l3` 外框、选项之间一条 `--phi-border-l2` 分界线、直角、
 * **只有选中那格填 `--phi-interactive-active` 灰底**，未选中的格子透明。
 *
 * 桌面端那种分段是给「罗马模式 / 中文模式」这类二选一用的；导出弹窗里的
 * 分辨率 / 帧率借用同一个外壳，所以选项可以是三项一行。
 */
@Composable
fun PhiSegmented(
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth().height(38.dp).border(1.dp, Phi.Border3, RectangleShape)) {
        options.forEachIndexed { index, label ->
            if (index > 0) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(Phi.Border2))
            }
            val on = label == selected
            // 桌面端 `.cfg-radio__opt`：background-color / color 0.2s 过渡。
            val bg = phiColor(if (on) Phi.Active else Color.Transparent, label = "segBg")
            val fg = phiColor(if (on) Phi.Text else Phi.TextTertiary, label = "segFg")
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(bg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(label) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = fg,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 弹窗里的小节标题（「分辨率」「帧率」）—— 桌面端配置项名的次级字色。 */
@Composable
fun PhiDialogLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = Phi.TextTertiary, fontSize = 12.sp)
}

/**
 * 进度条：桌面端用的是 Vuetify 的 `v-progress-linear` —— 直角、细条、
 * 底槽 `--phi-border-l2`、已填充段用强调色。
 * `indeterminate` 时复刻其不定态动画：一段 35% 宽的强调色条从左滑到右。
 */
@Composable
fun PhiProgressBar(progress: Float, modifier: Modifier = Modifier, indeterminate: Boolean = false, height: androidx.compose.ui.unit.Dp = 4.dp) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(Phi.Border2)
            .clipToBounds(),
    ) {
        if (indeterminate) {
            val transition = rememberInfiniteTransition(label = "progress")
            // 不定态滑块：缓入缓出的往返节奏（起步/收尾都减速），并在循环两端淡入淡出，
            // 避免匀速滑动到右端后突然跳回左端的机械感。
            val f by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1500, easing = CubicBezierEasing(0.45f, 0f, 0.55f, 1f)),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "progressSlide",
            )
            val w = maxWidth
            val fade = kotlin.math.sin((f * Math.PI).toFloat()).coerceIn(0f, 1f)
            Box(
                Modifier
                    .width(w * 0.35f)
                    .fillMaxHeight()
                    .offset(x = w * (f * 1.35f - 0.35f))
                    .alpha(fade)
                    .background(Phi.Accent),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(Phi.Accent),
            )
        }
    }
}
