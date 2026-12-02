package com.daogemm.dpr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 与渲染页完全一致的标题栏（DPRecorder / 渲染 / 批量 / 任务 / 设置）。 */
@Composable
fun DprTopBar(activeTab: String, onTab: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(Phi.NavFill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(12.dp))
        Text("DPRecorder", color = Phi.Text, fontSize = 13.sp)
        Text("  v1.2.8", color = Phi.TextCaption, fontSize = 10.sp)
        Spacer(Modifier.width(18.dp))
        listOf("渲染", "批量", "任务", "设置").forEach { tab ->
            val active = tab == activeTab
            Box(
                Modifier
                    .height(26.dp)
                    .background(if (active) Phi.NavActive else Phi.BgBase)
                    .border(1.dp, Phi.Border1, RectangleShape)
                    .clickable { onTab(tab) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(tab, color = if (active) Phi.Accent else Phi.TextTertiary, fontSize = 11.sp)
            }
            Spacer(Modifier.width(4.dp))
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
