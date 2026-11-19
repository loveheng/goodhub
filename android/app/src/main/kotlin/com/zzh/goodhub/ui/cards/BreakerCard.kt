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
import androidx.compose.material3.OutlinedButton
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

/**
 * 熔断/步数墙排查卡（对位 lib/ui/components/breaker_card.dart，ui-design §3.2：
 * Rose 竖条 + 结构化错误摘要等宽 + 三操作（单步重试/跳过/人工接管）；步数墙
 * 变体 = 放宽 +10 续跑 / 终止）。
 *
 * 弹出触觉 = 重度确认震动（§4.1，装配壳承载）；决议后锁定为灰阶弱化态。
 */

/** 熔断报告（BreakerReport 最小镜像）。 */
data class BreakerReportUi(
    val toolName: String,
    val consecutiveFailures: Int,
    val lastError: String,
)

/** 步数墙报告（StepWallReport 最小镜像）。 */
data class StepWallReportUi(
    val turnsUsed: Int,
    val limit: Int,
)

/** 熔断三裁决（BreakerResolution 最小镜像：重试/跳过/人工接管）。 */
sealed class BreakerResolutionUi {
    object RetryOnce : BreakerResolutionUi()
    object SkipOnce : BreakerResolutionUi()
    data class ManualResult(val text: String) : BreakerResolutionUi()
}

@Composable
fun BreakerCard(
    report: BreakerReportUi? = null,
    wall: StepWallReportUi? = null,
    onBreaker: ((BreakerResolutionUi) -> Unit)? = null,
    onStepWall: ((Boolean) -> Unit)? = null,
    lockedText: String? = null,
    lockedAt: Long = System.currentTimeMillis(),
) {
    val t = LocalConsoleTokens.current
    if (lockedText != null) {
        GateCardFrame(barColor = t.terminalMuted) {
            Text(
                text = "$lockedText（${gateHhmm(lockedAt)}）",
                style = TextStyle(color = t.terminalMuted, fontSize = Fsz.body),
            )
        }
        return
    }
    val isWall = wall != null
    GateCardFrame(barColor = t.danger) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (isWall) "步数墙" else "两步熔断",
                    style = TextStyle(fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isWall) {
                        "连续 ${wall.turnsUsed} 轮工具调用未收尾（上限 ${wall.limit}）"
                    } else {
                        "${report!!.toolName} 连续 ${report.consecutiveFailures} 次报错"
                    },
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!isWall) {
                Spacer(Modifier.height(6.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(t.hairline, RoundedCornerShape(6.dp))
                        .padding(6.dp),
                ) {
                    Text(
                        text = report!!.lastError,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetrySm),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (isWall) {
                // P1-6 白话层：两选项各是什么后果（用户面对选项不知选哪个）。
                Text(
                    text = "放宽 = 再给 10 轮继续尝试；终止 = 就此结束任务（已完成的调用结果不回滚）。",
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                )
                Spacer(Modifier.height(4.dp))
                // 语义色纪律：终止 = 危险动作（Rose 主按钮）；放宽续跑 = 常规按钮。
                Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                    OutlinedButton(onClick = { onStepWall?.invoke(true) }) {
                        Text("放宽 +10 续跑")
                    }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = { onStepWall?.invoke(false) },
                        modifier = Modifier.background(t.danger, RoundedCornerShape(20.dp)),
                    ) {
                        Text("终止")
                    }
                }
            } else {
                // P1-6 白话层：三操作后果一句话说清。
                Text(
                    text = "单步重试 = 原地再试一次；跳过 = 把「出错了」作为结果告诉模型，" +
                        "让它换条路；人工接管 = 你直接把正确结果填给模型。",
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                )
                Spacer(Modifier.height(4.dp))
                var takingOver by remember { mutableStateOf(false) }
                var takeoverText by remember { mutableStateOf("") }
                if (takingOver) {
                    TextField(
                        value = takeoverText,
                        onValueChange = { takeoverText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        textStyle = TextStyle(fontSize = Fsz.body),
                        label = { Text("人工结果（将以正常数据回填模型）") },
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                        TextButton(onClick = { takingOver = false }) { Text("取消") }
                        Spacer(Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = {
                                val text = takeoverText.trim()
                                if (text.isNotEmpty()) onBreaker?.invoke(BreakerResolutionUi.ManualResult(text))
                            },
                            modifier = Modifier.background(t.danger, RoundedCornerShape(20.dp)),
                        ) {
                            Text("提交结果")
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                        TextButton(onClick = { takingOver = true }) { Text("人工接管") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { onBreaker?.invoke(BreakerResolutionUi.SkipOnce) }) {
                            Text("跳过")
                        }
                        Spacer(Modifier.width(8.dp))
                        // 重试 = 常规恢复动作（Rose 留给卡框/标题的熔断语义）。
                        FilledTonalButton(onClick = { onBreaker?.invoke(BreakerResolutionUi.RetryOnce) }) {
                            Text("单步重试")
                        }
                    }
                }
            }
        }
    }
}
