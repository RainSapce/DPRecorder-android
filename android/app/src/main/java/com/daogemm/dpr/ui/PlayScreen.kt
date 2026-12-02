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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.daogemm.dpr.chart.ChartEntry

/**
 * 游玩页。
 *
 * **这里只负责装载期间的遮罩**：分数、连击、曲名、难度、进度条、暂停小按钮全部由引擎
 * 自己画（`renderUi*` 打开），那才是这个游戏的原版界面。Compose 再叠一套 HUD 会两层重影，
 * 位置与字号也不可能和判定动画对齐。
 *
 * 唯一的约束：遮罩消失后这一层不能剩下任何「吃触摸」的组件，否则引擎的判定
 * （包括左上角的暂停按钮）就收不到手指了。
 */
@Composable
fun PlayScreen(
    entry: ChartEntry,
    session: PlaySession,
    onBack: () -> Unit,
) {
    if (session.started) return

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
