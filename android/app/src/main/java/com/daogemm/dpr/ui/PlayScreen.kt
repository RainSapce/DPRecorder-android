package com.daogemm.dpr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.settings.GameSettings
import java.util.Locale

/**
 * 游玩页。
 *
 * **分数、连击、曲名、难度、进度条、暂停小按钮全部由引擎自己画**（`renderUi*` 打开），
 * Compose 这层只在装载期间显示遮罩；装载完如果开了「显示帧率 / 预览统计」，再叠一层
 * 不吃触摸的文本（没有 background、没有 clickable），不会挡住引擎的判定。
 */
@Composable
fun PlayScreen(
    entry: ChartEntry,
    session: PlaySession,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings = GameSettings.load(context)

    // 交互游玩走引擎原版场景栈：`LoadingPage`（引擎自己的加载页）压栈后就撤掉 Compose
    // 遮罩，后面全由引擎画；`started` 是离线导出专用事件，原生播放路径不会发它。
    if (!session.started && !session.shell) {
        LoadingOverlay(entry, session, onBack)
        return
    }

    val showFps = settings.showFps
    val showStats = settings.printPreviewStats && session.preview
    if (!showFps && !showStats) return

    var fps by remember { mutableStateOf(0f) }
    LaunchedEffect(showFps || showStats) {
        if (!showFps && !showStats) return@LaunchedEffect
        var last = 0L
        var frames = 0
        while (true) {
            val now = withFrameMillis { it }
            if (last == 0L) last = now
            frames++
            if (now - last >= 1000L) {
                fps = frames * 1000f / (now - last)
                last = now
                frames = 0
            }
        }
    }

    // 透明容器：Text 本身不消费触摸事件，引擎的 tap/hold/flick 照常收到。
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 12.dp, top = 40.dp)) {
            if (showFps) {
                Text(
                    "FPS ${fps.toInt()}",
                    color = Color.White,
                    fontSize = 12.sp,
                )
            }
            if (showStats) {
                val s = session.state
                Spacer(Modifier.height(4.dp))
                Text(
                    String.format(Locale.US, "时间 %.1fs · 连击 %d · 分数 %d", session.time, s.combo, s.score),
                    color = Color.White,
                    fontSize = 11.sp,
                )
                Text(
                    "P ${s.perfect}  G ${s.good}  B ${s.bad}  M ${s.miss}",
                    color = Color.White,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun LoadingOverlay(entry: ChartEntry, session: PlaySession, onBack: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF151517)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                entry.name,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(18.dp))

            val failed = session.failed
            if (failed != null) {
                // 装载失败时不能一直转圈：错误必须显示出来，否则看起来就是卡死。
                Text(
                    "加载失败",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    failed,
                    modifier = Modifier.padding(horizontal = 40.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                TextButton(onClick = onBack) { Text("返回") }
            } else {
                CircularProgressIndicator(
                    Modifier.size(30.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "正在加载谱面…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
