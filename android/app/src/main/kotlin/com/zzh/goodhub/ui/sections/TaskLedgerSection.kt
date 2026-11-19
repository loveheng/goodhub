package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 设置页 · 任务对账段（对位 lib/ui/sections/task_ledger_section.dart，M4-2）。
 *
 * 定位：**执行侧对账**——宿主从各 MCP server 认领并处理的任务实况，按来源服务
 * 分组、以列表为主。与 goodshare 侧任务队列页分工：那边看「任务在不在」，这边看
 * 「宿主处理了没有、成功还是失败」。
 *
 * UI 纪律（goodhub-ui §2）：零魔法值、遥测字段（任务 id/动作/条目 id）走等宽、
 * 账本依赖以注入位承载（数据模型最小镜像，生产装配归页面壳 #7）。
 */

/** 对账条目（TaskLedgerEntry 最小镜像）。 */
data class TaskLedgerEntryUi(
    val atMs: Long,
    val serverId: String,
    val serverName: String?,
    val action: String,
    val itemId: String,
    val ok: Boolean,
    val reason: String?,
)

/** 对账账本注入位（生产由 main 装配共享实例；null = 未启用）。 */
interface TaskLedgerUiSource {
    suspend fun load()
    suspend fun clear()
    val recentEntries: List<TaskLedgerEntryUi>
    val groupedByServer: Map<String, List<TaskLedgerEntryUi>>
        get() = recentEntries.groupBy { it.serverId }
}

@Composable
fun TaskLedgerSection(ledger: TaskLedgerUiSource?) {
    val t = LocalConsoleTokens.current
    var loaded by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var clearing by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey) {
        if (clearing) {
            ledger?.clear()
            clearing = false
        }
        ledger?.load()
        loaded = true
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "任务对账",
                style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "宿主从 goodshare 认领并处理的 AI 任务实况（历史全量账见 goodshare 任务队列页）。",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetrySm,
                    color = t.terminalMuted,
                ),
            )
            Spacer(Modifier.height(8.dp))
            when {
                ledger == null -> Text(
                    text = "未启用（未装配账本）",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetry,
                        color = t.terminalMuted,
                    ),
                )
                !loaded -> Text(
                    text = "读取中…",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetry,
                        color = t.terminalMuted,
                    ),
                )
                else -> {
                    // key 绑定刷新：清空后经 refreshKey 驱动整段重取。
                    if (ledger.recentEntries.isEmpty()) {
                        Text(
                            text = "今天还没有处理记录",
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = Fsz.telemetry,
                                color = t.terminalMuted,
                            ),
                        )
                    } else {
                        for ((serverId, items) in ledger.groupedByServer) {
                            ServerGroup(serverId, items)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            clearing = true
                            refreshKey++
                        },
                        enabled = ledger.recentEntries.isNotEmpty() && !clearing,
                    ) {
                        Text("清空对账")
                    }
                }
            }
        }
    }
}

/** 来源服务组（组头 = 域名 + 该组今日计数小字；聚合降级为组头元信息）。 */
@Composable
private fun ServerGroup(serverId: String, items: List<TaskLedgerEntryUi>) {
    val t = LocalConsoleTokens.current
    val name = items.first().serverName ?: serverName(serverId)
    val done = items.count { it.ok }
    val failed = items.size - done
    Column(Modifier.padding(top = 4.dp)) {
        Row {
            Text(
                text = name,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetry,
                    fontWeight = FontWeight.SemiBold,
                    color = t.terminalMuted,
                ),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "今日 $done${if (failed > 0) " · 失败 $failed" else ""}",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.micro,
                    color = if (failed > 0) t.danger else t.terminalMuted,
                ),
            )
        }
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(thickness = 1.dp)
        for (e in items.reversed()) {
            EntryRow(e)
        }
    }
}

@Composable
private fun EntryRow(e: TaskLedgerEntryUi) {
    val t = LocalConsoleTokens.current
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = Fsz.micro,
        color = t.terminalMuted,
    )
    val mark = if (e.ok) "✓" else "✗"
    val markColor = if (e.ok) t.l1Ok else t.danger
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(text = mark, style = TextStyle(fontSize = Fsz.micro, color = markColor))
        Spacer(Modifier.width(6.dp))
        Text(text = hhmmss(e.atMs), style = mono)
        Spacer(Modifier.width(6.dp))
        Text(
            text = "${e.action} · ${shortId(e.itemId)}${e.reason?.let { " · $it" } ?: ""}",
            modifier = Modifier.weight(1f),
            style = mono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun hhmmss(atMs: Long): String {
    val t = java.util.Calendar.getInstance().apply { timeInMillis = atMs }
    fun two(v: Int) = v.toString().padStart(2, '0')
    return "${two(t.get(java.util.Calendar.HOUR_OF_DAY))}:" +
        "${two(t.get(java.util.Calendar.MINUTE))}:" +
        two(t.get(java.util.Calendar.SECOND))
}

/** 条目 id 缩写（uuid 全长过宽，保留前缀即可定位）。 */
private fun shortId(id: String): String =
    if (id.length <= 8) id else id.substring(0, 8) + "…"

/** 来源服务展示名（包名末段：com.zzh.goodshare → goodshare）。 */
private fun serverName(id: String): String =
    if (id.contains('.')) id.substringAfterLast('.') else id
