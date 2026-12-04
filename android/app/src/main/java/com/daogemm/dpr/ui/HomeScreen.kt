package com.daogemm.dpr.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas

/**
 * 首页。
 *
 * 版式照着 DPRecorder/Phigros 那套来：**左上大字标题**、下面一块主操作卡、再一条次要项，
 * 底色就是 `--phi-bg-page` 的 #151517。不铺曲绘、不做渐变，保持「界面比画面安静」。
 */
@Composable
fun HomeScreen(onPlay: () -> Unit, onSettings: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Phi.BgPage)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 44.dp, vertical = 34.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "DPRecorder",
                    style = MaterialTheme.typography.displayLarge,
                    color = Phi.Text,
                )
                Spacer(Modifier.width(14.dp))
                PhiMark(size = 44.dp, color = Phi.Text.copy(alpha = 0.85f))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "DPS 引擎 · Android",
                style = MaterialTheme.typography.labelSmall,
                color = Phi.Accent,
            )

            Spacer(Modifier.weight(1f))

            ActionCard(
                title = "开始游戏",
                subtitle = "选择谱面，进入游玩",
                onClick = onPlay,
                accent = true,
            )
            Spacer(Modifier.height(14.dp))
            ActionCard(
                title = "设置",
                subtitle = "音量、偏移、流速与自动演示",
                onClick = onSettings,
                accent = false,
            )

            Spacer(Modifier.weight(0.6f))

            Text(
                "基于 DPRecorder 1.2.8 · GPL-3.0",
                style = MaterialTheme.typography.labelSmall,
                color = Phi.TextCaption,
            )
        }
    }
}

@Composable
private fun ActionCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    accent: Boolean,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(0.dp))
            .background(if (accent) Phi.BgLayer2 else Phi.BgLayer1)
            .border(1.dp, Phi.Border3, RoundedCornerShape(0.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = Phi.Text,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = Phi.TextTertiary,
            )
        }
        Text(
            "›",
            fontSize = 26.sp,
            fontWeight = FontWeight.Light,
            color = if (accent) Phi.Accent else Phi.TextCaption,
        )
    }
}

/**
 * φ 标记：一个圆加一条竖线，和启动图标同一个形状。
 *
 * 用 Canvas 直接画而不是贴图，是为了在任何缩放下都保持细笔画的锐利 —— 这正是
 * MIUIx 那套线性图标的做法。
 */
@Composable
fun PhiMark(size: androidx.compose.ui.unit.Dp, color: Color) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = s * 0.235f
        val stroke = s * 0.075f
        drawCircle(color = color, radius = r, center = Offset(cx, cy), style = Stroke(width = stroke))
        drawLine(
            color = color,
            start = Offset(cx, cy - s * 0.44f),
            end = Offset(cx, cy + s * 0.44f),
            strokeWidth = stroke,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
    }
}
