package com.zzh.goodhub.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.LocalConsoleTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * confirm-gate 卡族共享框架：
 * 4dp 竖条（随卡框圆角裁切）+ 卡框（hairline + cardRadius）+ 终态锁定灰阶审计感（ui-design §3.2）。
 */

/** 决议锁定时刻格式（HH:mm，三卡共用）。 */
fun gateHhmm(at: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))

@Composable
internal fun GateCardFrame(
    barColor: Color,
    content: @Composable () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Box(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(t.cardRadius.dp))
            .background(MaterialSurface(), RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        Row(
            Modifier
                .height(IntrinsicSize.Min)
                .fillMaxWidth(),
        ) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(barColor))
            Column(Modifier.weight(1f).padding(10.dp)) {
                content()
            }
        }
    }
}

/** MaterialTheme surface 直读口（卡框底色 = cardColor 对位）。 */
@Composable
private fun MaterialSurface(): Color = androidx.compose.material3.MaterialTheme.colorScheme.surface
