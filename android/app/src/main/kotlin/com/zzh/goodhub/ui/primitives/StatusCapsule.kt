package com.zzh.goodhub.ui.primitives

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.ConsoleTokens
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

enum class CapsuleTone { idle, l1, l2, danger }

/** 顶部状态胶囊（药丸）——ui-design §3.1 的最小落地（对位 lib/ui/components/status_capsule.dart）。 */
@Composable
fun StatusCapsule(label: String, tone: CapsuleTone = CapsuleTone.idle) {
    val t = LocalConsoleTokens.current
    val color = when (tone) {
        CapsuleTone.idle -> t.terminalMuted
        CapsuleTone.l1 -> t.l1Info
        CapsuleTone.l2 -> t.l2Warn
        CapsuleTone.danger -> t.danger
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp))
            .border(BorderStroke(1.dp, t.hairline), RoundedCornerShape(t.cardRadius.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        // §4.2 紧凑动效：状态点颜色随相位过渡（150~200ms，禁 Spring）。
        val dotColor by animateColorAsState(
            targetValue = color,
            animationSpec = tween(t.fastDurationMs),
            label = "capsule-dot",
        )
        Dot(color = dotColor)
        Gap(6.dp)
        Text(
            text = label,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
        )
    }
}

/** 状态点（7dp 圆点，胶囊/状态带共用原语）。 */
@Composable
internal fun Dot(color: Color) {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .size(7.dp)
            .background(color, CircleShape),
    )
}

@Composable
internal fun Gap(width: androidx.compose.ui.unit.Dp) {
    androidx.compose.foundation.layout.Spacer(Modifier.size(width))
}

/** 未注入 token 时的兜底取值口（对位 Dart 侧 consoleTokens(context)）。 */
@Composable
internal fun tokens(): ConsoleTokens = LocalConsoleTokens.current
