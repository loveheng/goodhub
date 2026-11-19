package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import goodhub.core.plan.PlanAggregateRecord
import goodhub.core.plan.PlanAggregateStatus
import goodhub.core.plan.PlanLedgerStepView
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 计划执行聚合卡（对位 lib/ui/task_result_card.dart，多插件任务编排 B1）——
 * Run 收口后的步骤台账呈现：整体状态语义色（Emerald 完成 / 琥珀部分 / 玫瑰失败，
 * 只由写步骤判定）+ 逐步骤状态与首笔实参摘要 + 计划外补调与配额用量 + 续跑按钮
 * （部分完成/失败且回调在位时；completed 无剩余可补，历史恢复态锁定）。
 * 视觉规范 = ui-design §3.2。
 */

/** 配额提示常量（kPlanPairQuotaDefault 对位；单源 = PlanQuota 默认值）。 */
private const val K_PLAN_PAIR_QUOTA_DEFAULT = 20

@Composable
fun TaskResultCard(
    record: PlanAggregateRecord,
    modifier: Modifier = Modifier,
    onResume: (() -> Unit)? = null,
) {
    val t = LocalConsoleTokens.current
    val (color, statusText) = when (record.status) {
        PlanAggregateStatus.completed -> t.l1Ok to "完成"
        PlanAggregateStatus.partial -> t.l2Warn to "部分完成"
        PlanAggregateStatus.failed -> t.danger to "失败"
    }
    val outOfBandTotal = record.outOfBand.values.fold(0) { a, b -> a + b }
    androidx.compose.foundation.layout.Box(
        modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .border(1.dp, t.hairline, androidx.compose.foundation.shape.RoundedCornerShape(t.cardRadius.dp))
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            // 状态竖条（4dp：整体语义色，ui-design §3.2）。
            Column(Modifier.width(4.dp).fillMaxHeight().background(color)) {}
            Column(Modifier.padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "计划执行结果",
                        style = TextStyle(fontWeight = FontWeight.SemiBold),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusText,
                        style = TextStyle(fontSize = Fsz.note, color = color),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = record.goal,
                    style = TextStyle(fontSize = Fsz.body),
                )
                Spacer(Modifier.height(8.dp))
                record.rows.forEach { row -> StepRow(record, row) }
                if (outOfBandTotal > 0) {
                    Text(
                        text = "⚠ 计划外补调 $outOfBandTotal 次（已拒绝，见围栏审计）",
                        style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Text(
                    text = "配额上限 $K_PLAN_PAIR_QUOTA_DEFAULT 次/对（派发即计、跨续跑累计）",
                    style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (onResume != null && record.status != PlanAggregateStatus.completed) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                    ) {
                        TextButton(onClick = onResume) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                modifier = Modifier.width(16.dp),
                            )
                            Text("续跑（补剩余步骤）")
                        }
                    }
                }
            }
        }
    }
}

/** 步骤行：`[s1] server__tool —— intent`（遥测 mono）+ 状态 + 首笔实参摘要灰行。 */
@Composable
private fun StepRow(record: PlanAggregateRecord, row: PlanLedgerStepView) {
    val t = LocalConsoleTokens.current
    val echo = record.echoByStep[row.step.id]
    val statusColor = when {
        row.skipped -> t.terminalMuted
        row.ok > 0 -> t.l1Ok
        row.calls > 0 -> t.danger
        else -> t.terminalMuted
    }
    Column(Modifier.padding(bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "[${row.step.id}]",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetry,
                    color = t.terminalMuted,
                ),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "${row.step.server}__${row.step.tool} —— ${row.step.intent}",
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = row.statusText,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetry,
                    color = statusColor,
                ),
            )
        }
        if (echo != null) {
            Text(
                text = echo,
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** MaterialTheme cardColor 访问助手（页面壳同款口径）。 */
@Composable
private fun MaterialTheme.cardColor() = colorScheme.surface
