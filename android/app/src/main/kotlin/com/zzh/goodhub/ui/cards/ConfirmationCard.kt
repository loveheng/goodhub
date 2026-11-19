package com.zzh.goodhub.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import org.json.JSONObject

/**
 * L2 写操作确认卡（对位 lib/ui/components/confirmation_card.dart，ui-design
 * §3.2 操作卡片状态机：Amber 竖条 + 折叠参数区 + 「本会话记住」豁免（拍板 C7）
 * + 终态锁定审计感）。
 *
 * 弹出触觉 = 双击警示震动（§4.1，装配壳承载）；确认/拒绝后锁定为灰阶弱化态、
 * 按钮消失。
 */

/** L2 裁决（GateDecision 最小镜像）。 */
data class GateDecisionUi(
    val approved: Boolean,
    val reason: String? = null,
    val rememberSession: Boolean = false,
)

@Composable
fun ConfirmationCard(
    toolName: String,
    argumentsJson: String,
    onDecision: ((GateDecisionUi) -> Unit)? = null,
    lockedDecision: GateDecisionUi? = null,
    lockedAt: Long = System.currentTimeMillis(),
) {
    val t = LocalConsoleTokens.current
    val locked = lockedDecision
    if (locked != null) {
        val text = if (locked.approved) {
            "✓ 已于 ${gateHhmm(lockedAt)} 确认"
        } else {
            "✕ 已拒绝（原因：${locked.reason ?: "用户拒绝"}）"
        }
        GateCardFrame(barColor = t.terminalMuted) {
            Text(
                text = text,
                style = TextStyle(
                    color = t.terminalMuted,
                    fontSize = Fsz.body,
                    fontFamily = if (locked.approved) null else FontFamily.Monospace,
                ),
            )
        }
        return
    }
    var reason by remember { mutableStateOf("") }
    var rememberSession by remember { mutableStateOf(false) }
    GateCardFrame(barColor = t.l2Warn) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "写操作确认",
                    style = TextStyle(fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = toolName,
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
            ArgsBlock(argumentsJson)
            Spacer(Modifier.height(6.dp))
            TextField(
                value = reason,
                onValueChange = { reason = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = TextStyle(fontSize = Fsz.body),
                label = { Text("拒绝理由（可空，将回传模型原地修正）") },
            )
            Text(
                text = "理由仅在点「拒绝」时回传模型；点「确认执行」将直接执行并忽略理由。",
                modifier = Modifier.padding(vertical = 2.dp),
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            )
            Spacer(Modifier.height(4.dp))
            // 拍板 C7：会话级豁免（内存态，会话结束/Abort 失效，不落盘）。
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = rememberSession, onCheckedChange = { rememberSession = it })
                Text(
                    text = "本会话记住该工具（会话结束/中止即失效）",
                    style = TextStyle(fontSize = Fsz.note),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                TextButton(onClick = {
                    onDecision?.invoke(
                        GateDecisionUi(
                            approved = false,
                            reason = reason.trim().ifEmpty { null },
                        ),
                    )
                }) {
                    Text("拒绝", color = t.danger)
                }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = { onDecision?.invoke(GateDecisionUi(approved = true, rememberSession = rememberSession)) },
                    modifier = Modifier.background(t.l2Warn, RoundedCornerShape(20.dp)),
                ) {
                    Text("确认执行")
                }
            }
        }
    }
}

/** 参数区：折叠键值对（严禁大段无排版 JSON，§3.2）；解析失败退回原文等宽。 */
@Composable
private fun ArgsBlock(argumentsJson: String) {
    val t = LocalConsoleTokens.current
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetrySm)
    val raw = argumentsJson.trim().ifEmpty { "{}" }
    val decoded = runCatching { JSONObject(raw) }.getOrNull()
    if (decoded == null) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(t.hairline, RoundedCornerShape(6.dp))
                .padding(6.dp),
        ) {
            Text(text = raw, style = mono)
        }
        return
    }
    val keys = decoded.keys().asSequence().toList()
    Column(Modifier.fillMaxWidth()) {
        Text(text = "入参 (${keys.size})", style = mono)
        for (key in keys) {
            Row(Modifier.padding(bottom = 2.dp)) {
                Text(text = "$key: ", style = mono)
                Text(
                    text = decoded.opt(key)?.toString() ?: "null",
                    modifier = Modifier.weight(1f),
                    style = mono,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
