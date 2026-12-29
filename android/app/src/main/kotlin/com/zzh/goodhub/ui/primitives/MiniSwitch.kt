package com.zzh.goodhub.ui.primitives

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 微型物理开关（ui-design §3.3：挂载类开关质感，禁大圆角胶囊开关——总纲③）。
 *
 * 32×16dp 轨 + 12×12dp 方圆拇指，圆角 4dp（§5 Badge 档，刻意非胶囊）；
 * 开 = l1Info 轨 + 浅拇指，关 = surfaceContainerHigh 轨 + terminalMuted 拇指。
 * 视觉小、热区足 44dp（§4.4：以透明 padding 补足，视觉不变）。
 */
@Composable
fun MiniSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val t = LocalConsoleTokens.current
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val trackColor = when {
        !enabled -> scheme.surfaceContainerHighest
        checked -> t.l1Info
        else -> scheme.surfaceContainerHigh
    }
    val thumbColor = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.38f)
        checked -> scheme.onSurface
        else -> t.terminalMuted
    }
    Column(
        modifier = modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            enabled = enabled,
        ) { onCheckedChange(!checked) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(width = 44.dp, height = 44.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 32.dp, height = 16.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(trackColor),
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .offset(x = if (checked) 16.dp else (-16).dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(thumbColor),
                )
            }
        }
    }
}
