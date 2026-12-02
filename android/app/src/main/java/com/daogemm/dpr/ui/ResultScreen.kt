package com.daogemm.dpr.ui

import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daogemm.dpr.chart.ChartEntry
import com.daogemm.dpr.engine.PlayResult
import java.util.Locale

@Composable
fun ResultScreen(
    entry: ChartEntry,
    result: PlayResult,
    onRetry: () -> Unit,
    onExit: () -> Unit,
) {
    val rank = rankOf(result.accuracy)
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF0B0E13), Color(0xFF07080A)))
            )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 26.dp, vertical = 60.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "${entry.difficulty.ifBlank { "?" }} · Lv.${entry.level.ifBlank { "?" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    rank,
                    fontSize = 96.sp,
                    fontWeight = FontWeight.Black,
                    color = rankColor(rank),
                )
                Spacer(Modifier.width(22.dp))
                Column {
                    Text(
                        String.format(Locale.US, "%,d", result.score),
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        String.format(Locale.US, "%.2f%%", result.accuracy * 100),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatCard("最大连击", result.maxCombo.toString(), Modifier.weight(1f))
                    StatCard("总物量", result.notes.toString(), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    JudgeCard("PERFECT", result.perfect, Color(0xFFFFD54F), Modifier.weight(1f))
                    JudgeCard("GOOD", result.good, Color(0xFF4DD0E1), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    JudgeCard("BAD", result.bad, Color(0xFFB39DDB), Modifier.weight(1f))
                    JudgeCard("MISS", result.miss, Color(0xFFFF6B6B), Modifier.weight(1f))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onExit, modifier = Modifier.weight(1f)) { Text("退出") }
                Button(onClick = onRetry, modifier = Modifier.weight(1f)) { Text("再来一次") }
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(0.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 16.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun JudgeCard(label: String, count: Int, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(0.dp),
        color = color.copy(alpha = 0.10f),
    ) {
        Row(
            Modifier.padding(vertical = 12.dp, horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(color, RoundedCornerShape(0.dp))
            )
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = 0.85f))
            Spacer(Modifier.weight(1f))
            Text(
                count.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = color,
            )
        }
    }
}

private fun rankOf(accuracy: Double): String = when {
    accuracy >= 1.0 -> "φ"
    accuracy >= 0.95 -> "V"
    accuracy >= 0.90 -> "S"
    accuracy >= 0.80 -> "A"
    accuracy >= 0.70 -> "B"
    accuracy >= 0.60 -> "C"
    else -> "F"
}

private fun rankColor(rank: String): Color = when (rank) {
    "φ" -> Color(0xFFB39DDB)
    "V" -> Color(0xFFFFD54F)
    "S" -> Color(0xFF4DD0E1)
    "A" -> Color(0xFF81C784)
    "B" -> Color(0xFF90A4AE)
    "C" -> Color(0xFFBCAAA4)
    else -> Color(0xFFFF6B6B)
}
