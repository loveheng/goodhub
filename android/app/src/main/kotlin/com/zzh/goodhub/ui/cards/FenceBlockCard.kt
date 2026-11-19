package com.zzh.goodhub.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * N7 PII 围栏拦截卡（对位 lib/ui/components/fence_block_card.dart，M2-T5c，
 * 拍板 D4 有人值守面：双选项显式确认）。
 *
 * 遮蔽操作失败时出卡：用户可选「取消发送」（围栏拦截生效）或
 * 「我已知悉，明文发送一次」（仅本次放行，**不记忆不豁免**——下次失败再确认）。
 * Amber 竖条（待决交互）+ 终态锁定灰阶审计感，与 L2 确认卡/排查卡同语汇
 * （ui-design §3.2）。弹出手感 = 双击警示震动（装配壳承载）。
 */
@Composable
fun FenceBlockCard(
    engineName: String,
    failureMessage: String,
    onDecision: ((Boolean) -> Unit)? = null,
    lockedSendRaw: Boolean? = null,
    lockedAt: Long = System.currentTimeMillis(),
) {
    val t = LocalConsoleTokens.current
    val locked = lockedSendRaw
    if (locked != null) {
        val text = if (locked) {
            "⚠ 已于 ${gateHhmm(lockedAt)} 明文发送一次（不记忆，下次失败再确认）"
        } else {
            "⊘ 已于 ${gateHhmm(lockedAt)} 取消发送"
        }
        GateCardFrame(barColor = t.terminalMuted) {
            Text(text = text, style = TextStyle(color = t.terminalMuted, fontSize = Fsz.body))
        }
        return
    }
    GateCardFrame(barColor = t.l2Warn) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "PII 围栏拦截",
                    style = TextStyle(fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = engineName,
                    modifier = Modifier.weight(1f),
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetry,
                        color = t.l2Warn,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(t.hairline, RoundedCornerShape(6.dp))
                    .padding(6.dp),
            ) {
                Text(
                    text = "遮蔽失败：$failureMessage",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetrySm),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "本次发送无法完成 PII 遮蔽。取消即中止本次云端请求；" +
                    "明文发送将把未遮蔽内容（可能含手机号/邮箱/证件号）送出设备，" +
                    "仅生效一次、不记忆不豁免。",
                style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
            )
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                TextButton(onClick = { onDecision?.invoke(false) }) { Text("取消发送") }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = { onDecision?.invoke(true) },
                    modifier = Modifier.background(t.danger, RoundedCornerShape(20.dp)),
                ) {
                    Text("我已知悉，明文发送一次")
                }
            }
        }
    }
}
