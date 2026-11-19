package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.plan.PlanStepRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 任务计划批量确认卡（对位 lib/ui/task_plan_card.dart，多插件任务编排 B1）——
 * 「多步开关列表卡」决策卡富形态（ui-design §3.2 规范先行条目）：一次手势授权
 * 多个可独立开关的写步骤。
 *
 * - 步骤行 = 键值两列 + 行尾微型物理开关（禁大圆角胶囊，总纲③）；默认全开、
 *   单项可关（剔除即不授权，ToolResult user_skipped 回填）；
 * - 每步可展开单行叮嘱输入（阅读轨人话，随确认并入 user_note）；
 * - 只读信息行静态灰阶、无开关；毁坏性步骤不配开关，改危险色徽标 +
 *   「执行时逐条确认」灰字（D1）；
 * - 未就绪步骤整行置灰 + 人话原因（起草期预检 R6）；确认后整卡转灰阶审计行
 *   （终态呈现通则，开关与输入禁残留）。
 */

/** 计划提案卡（PlanProposalCard 最小镜像：goal + 全部步骤行；:core 落位后归一）。 */
data class PlanProposalCardUi(
    val goal: String,
    val rows: List<PlanStepRow>,
)

/** 单步授权（stepId + 可空叮嘱）。 */
data class PlanStepApprovalUi(val stepId: String, val note: String? = null)

/** 计划确认决策（PlanProposalDecision 最小镜像）。 */
data class PlanProposalDecisionUi(
    val approved: Boolean,
    val approvals: List<PlanStepApprovalUi> = emptyList(),
)

/** 写步骤上限（kMaxPlanWriteSteps 对位；与编排侧配额纪律同源）。 */
const val K_MAX_PLAN_WRITE_STEPS = 8

/** 终态审计行（页面裁决后锁定呈现用；✓ 已批准 N 项 · 剔除 M 项 · HH:mm）。
 * 剔除 = 用户关掉的步；毁坏步不计入剔除（独立标注「逐条确认」）。 */
fun lockedSummaryFor(
    d: PlanProposalDecisionUi,
    writeCount: Int,
    destructiveCount: Int = 0,
): String {
    if (!d.approved) return "✕ 已取消（计划与同批并入的写作废）"
    val removed = writeCount - d.approvals.size - destructiveCount
    return "✓ 已批准 ${d.approvals.size} 项 · 剔除 $removed 项" +
        (if (destructiveCount > 0) " · 毁坏 $destructiveCount 项逐条确认" else "") +
        " · " + HHMM.format(System.currentTimeMillis())
}

private val HHMM = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())

@Composable
fun TaskPlanCard(
    plan: PlanProposalCardUi,
    modifier: Modifier = Modifier,
    onDecision: ((PlanProposalDecisionUi) -> Unit)? = null,
    lockedSummary: String? = null,
) {
    val t = LocalConsoleTokens.current
    val writes = plan.rows.filter { it.isWrite }
    val reads = plan.rows.filter { !it.isWrite }
    // 预检置灰步默认不可授权（服务未就绪，确认手势时二次校验也会剔除）。
    val enabled = remember(plan) {
        mutableStateListOf<Boolean>().apply { writes.forEach { add(it.blockedReason == null) } }
    }
    val notes = remember(plan) { mutableStateMapOf<String, String>() }
    val noteExpanded = remember(plan) { mutableStateListOf<String>() }
    // §4.1：L2 拦截卡族弹出 → 双击警示震动（同步连发）；交互态才震，终态不震。
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(onDecision) {
        if (onDecision != null) com.zzh.goodhub.ui.shell.Haptics.warnDouble(view)
    }

    val locked = lockedSummary
    if (locked != null) {
        PlanCardFrame(barColor = t.terminalMuted) {
            Text(
                text = locked,
                style = TextStyle(
                    color = t.terminalMuted,
                    fontSize = Fsz.note,
                    fontFamily = FontFamily.Monospace,
                ),
            )
        }
        return
    }
    PlanCardFrame(barColor = t.l2Warn) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("任务计划确认", style = TextStyle(fontWeight = FontWeight.SemiBold))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "写步骤 ${writes.size}/$K_MAX_PLAN_WRITE_STEPS",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetry,
                        color = t.terminalMuted,
                    ),
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Right,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(text = plan.goal, style = TextStyle(fontSize = Fsz.body))
            Spacer(Modifier.height(8.dp))
            writes.forEachIndexed { index, row ->
                WriteRow(
                    row = row,
                    enabled = enabled[index],
                    note = notes[row.step.id] ?: "",
                    expanded = noteExpanded.contains(row.step.id),
                    onToggle = { v -> enabled[index] = v },
                    onNoteChange = { notes[row.step.id] = it },
                    onToggleExpanded = {
                        if (noteExpanded.contains(row.step.id)) {
                            noteExpanded.remove(row.step.id)
                        } else {
                            noteExpanded.add(row.step.id)
                        }
                    },
                )
            }
            if (reads.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                reads.forEach { ReadRow(it) }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { onDecision?.invoke(PlanProposalDecisionUi(approved = false)) }) {
                    Text("取消", color = t.danger)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        // D1：毁坏性步骤不入批量授权（卡面即无开关）——执行期逐条实参级 L2。
                        val approvals = writes.mapIndexedNotNull { i, r ->
                            if (enabled[i] && !r.destructive) {
                                PlanStepApprovalUi(stepId = r.step.id, note = notes[r.step.id]?.trim())
                            } else {
                                null
                            }
                        }
                        onDecision?.invoke(PlanProposalDecisionUi(approved = true, approvals = approvals))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = t.l2Warn),
                ) { Text("确认执行") }
            }
        }
    }
}

/** 写步骤行：键值两列 + 微型物理开关 + 毁坏徽标 / 预检置灰 + 可展开叮嘱。 */
@Composable
private fun WriteRow(
    row: PlanStepRow,
    enabled: Boolean,
    note: String,
    expanded: Boolean,
    onToggle: (Boolean) -> Unit,
    onNoteChange: (String) -> Unit,
    onToggleExpanded: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    val blocked = row.blockedReason
    val destructive = row.destructive
    Column(Modifier.padding(bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (destructive) {
                Badge("毁坏", t.danger)
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${row.step.server}__${row.step.tool}",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetry,
                        color = if (blocked != null) t.terminalMuted else t.l2Warn,
                    ),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
                Text(
                    text = if (blocked != null) "${row.step.intent}（$blocked）" else row.step.intent,
                    style = TextStyle(
                        fontSize = Fsz.note,
                        color = if (blocked != null) t.terminalMuted else Color.Unspecified,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (destructive) {
                Text("执行时逐条确认", style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted))
            } else {
                Switch(
                    checked = enabled,
                    onCheckedChange = if (blocked == null) onToggle else null, // 预检置灰步不可开
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        if (!destructive && enabled && blocked == null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onToggleExpanded) {
                    Text(
                        text = if (expanded) "收起叮嘱" else "＋叮嘱",
                        style = TextStyle(fontSize = Fsz.micro),
                    )
                }
            }
        }
        if (!destructive && enabled && blocked == null && expanded) {
            TextField(
                value = note,
                onValueChange = onNoteChange,
                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp).fillMaxWidth(),
                label = { Text("单步叮嘱（可空，如「按穷游标准、上限 3000」）") },
                singleLine = true,
                textStyle = TextStyle(fontSize = Fsz.note),
                colors = TextFieldDefaults.colors(),
            )
        }
    }
}

/** 读信息行：静态灰阶、无开关（规范条目口径）。 */
@Composable
private fun ReadRow(row: PlanStepRow) {
    val t = LocalConsoleTokens.current
    Text(
        text = "[只读] ${row.step.server}__${row.step.tool} —— ${row.step.intent}",
        style = TextStyle(
            fontSize = Fsz.micro,
            color = t.terminalMuted,
            fontFamily = FontFamily.Monospace,
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

@Composable
private fun Badge(label: String, color: Color) {
    Text(
        text = label,
        style = TextStyle(
            fontSize = Fsz.micro,
            color = color,
            fontFamily = FontFamily.Monospace,
        ),
        modifier = Modifier
            .border(1.dp, color, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/** 卡框 = 4dp 状态竖条 + hairline 卡框（终态灰阶审计感）。 */
@Composable
private fun PlanCardFrame(barColor: Color, content: @Composable () -> Unit) {
    val t = LocalConsoleTokens.current
    androidx.compose.foundation.layout.Box(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Column(Modifier.width(4.dp).fillMaxHeight().background(barColor)) {}
            Column(Modifier.padding(10.dp).weight(1f)) { content() }
        }
    }
}
