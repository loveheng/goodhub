package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 记忆看板 · 提示词总览段（对位 lib/ui/sections/prompts_overview_section.dart，
 * prompt-mgmt §3.3 透明面）：把「全局 Prompt」与「MCP 服务 Prompt」从隐式注入
 * 变为**只读可见**。编辑归设置页两段（UserPromptsSection / CowSection），本段
 * 零写面，防双入口漂移。
 *
 * 数据面（连接态/离线双模式，不造第二存储）：
 * - **连接态**：实际注入面（官方预置 + user 全局 + CoW 同步产物）；
 * - **离线**：官方预置（恒在、静态）+ user 落盘面 + CoW 上次同步基线
 *   （未覆写模板正文来自服务端不落盘——占位说明，不伪装成空）。
 *
 * 纪律：Token 口径单源（estimateTokens 同源）；确定性序（serverId:name）；
 * 面板级错误态 fail-closed（Rose + 重试）。
 */

/** 来源徽标（SkillSource 最小镜像）。 */
enum class PromptSourceUi(val label: String) {
    builtin("官方预置"),
    cow("CoW 同步"),
    user("用户"),
}

/** 一条「全局 Prompt」展示行（活态注册面或基线投影统一）。 */
data class GlobalPromptRowUi(
    val name: String,
    val source: PromptSourceUi,
    val description: String,
    val content: String,
    val updatedAt: String? = null,
)

/** 一条「MCP 服务 Prompt」展示行（活态注册面或落盘基线统一投影）。 */
data class ServerPromptRowUi(
    val name: String,
    val serverId: String? = null,
    val source: PromptSourceUi,
    val description: String,
    val content: String,
    val version: String? = null,
    val overridden: Boolean = false,
)

/** 提示词总览注入位（注册表连接态 + 离线落盘面）。 */
interface PromptsOverviewUiSource {
    /** 连接态注册表（返回 null = 注册表不可用 → 离线模式）。 */
    suspend fun registryRows(): Pair<List<GlobalPromptRowUi>, List<ServerPromptRowUi>>?
    /** 离线：官方预置 global（恒在、静态）。 */
    suspend fun builtinGlobalRows(): List<GlobalPromptRowUi>
    /** 离线：官方预置 appScoped（恒在、静态）。 */
    suspend fun builtinServerRows(): List<ServerPromptRowUi>
    suspend fun userRows(): List<GlobalPromptRowUi>
    suspend fun cowRows(): List<ServerPromptRowUi>
    val userCorruptBackupPath: String?
    val cowCorruptBackupPath: String?
}

@Composable
fun PromptsOverviewSection(source: PromptsOverviewUiSource?, onFlash: (String) -> Unit) {
    val t = LocalConsoleTokens.current
    var globalRows by remember { mutableStateOf<List<GlobalPromptRowUi>>(emptyList()) }
    var serverRows by remember { mutableStateOf<List<ServerPromptRowUi>>(emptyList()) }
    var registryConnected by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()

    // 重载（协程形态；PanelErrorRow 重试入口 = 本函数自身）。
    suspend fun reload() {
        if (source == null) return
        try {
            val registry = source.registryRows()
            val gRows = mutableListOf<GlobalPromptRowUi>()
            val sRows = mutableListOf<ServerPromptRowUi>()
            if (registry != null) {
                gRows += registry.first
                sRows += registry.second
            } else {
                // 离线：官方预置（恒在）+ user 落盘面 + CoW 落盘同步基线。
                gRows += source.builtinGlobalRows()
                gRows += source.userRows()
                sRows += source.builtinServerRows()
                sRows += source.cowRows()
            }
            // 确定性序（与 composeSystemPrompt 段内排序同口径）。
            globalRows = gRows.sortedBy { it.name }
            serverRows = sRows.sortedBy { "${it.serverId ?: ""}:${it.name}" }
            registryConnected = registry != null
            loaded = true
            error = null
        } catch (e: Exception) {
            error = "提示词库读取失败：$e"
        }
    }
    LaunchedEffect(Unit) { reload() }

    val corruptNotes = listOfNotNull(
        source?.userCorruptBackupPath?.let {
            "全局 Prompt 库文件损坏，已隔离备份为 $it；当前按空表显示，可手动找回备份或重建。"
        },
        source?.cowCorruptBackupPath?.let {
            "CoW 覆写库文件损坏，已隔离备份为 $it；当前按空表显示，可手动找回备份或重建。"
        },
    )

    Column(
        Modifier
            .padding(12.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text = "全局 Prompt",
            style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "全局 ${globalRows.size} 项 · 每个新会话常驻注入（单条 ≤$GLOBAL_SKILL_BUDGET_TOKENS Tokens）",
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = Fsz.telemetrySm,
                color = t.terminalMuted,
            ),
        )
        Spacer(Modifier.height(8.dp))
        if (error != null) {
            PanelErrorRow(message = error ?: "", onRetry = {
                scope.launch { reload() }
            })
        } else if (!loaded) {
            Text(
                text = "读取提示词库…",
                modifier = Modifier.padding(8.dp),
                // 静态文案不用 spinner（对齐 cow_section：本地读为瞬时路径）。
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            )
        } else {
            for (note in corruptNotes) {
                Text(
                    text = "⚠ $note",
                    modifier = Modifier.padding(bottom = 6.dp),
                    style = TextStyle(fontSize = Fsz.telemetry, color = t.danger),
                )
            }
            for (row in globalRows) {
                GlobalPromptCard(row)
            }
            if (globalRows.isEmpty()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text(
                        text = "（暂无全局 Prompt——官方预置与用户自建将在此列出）",
                        style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                    )
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        HorizontalDivider()
        Spacer(Modifier.height(28.dp))
        Text(
            text = "MCP 服务 Prompt",
            style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "appScoped ${serverRows.size} 项 · 连接对应服务时注入（官方预置 / CoW 同步）",
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = Fsz.telemetrySm,
                color = t.terminalMuted,
            ),
        )
        Spacer(Modifier.height(8.dp))
        if (!registryConnected) {
            Column(Modifier.padding(bottom = 8.dp)) {
                Text(
                    text = "当前未连接服务（注册表不可用）——展示官方预置 + 上次同步基线；" +
                        "未覆写模板正文来自服务端、不落盘，连接后展示实际注入内容。",
                    style = TextStyle(fontSize = Fsz.telemetrySm, color = t.l2Warn),
                )
            }
        }
        for (row in serverRows) {
            ServerPromptCard(row)
        }
        if (serverRows.isEmpty()) {
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(
                    text = "（暂无 MCP 服务 Prompt——Tier 1 服务连接后经 CoW 同步注入）",
                    style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "只读总览：编辑请前往 设置 › 全局 Prompt / Skill 覆写。",
            style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
        )
    }
}

/** 来源徽标（global/server 两卡片共用）。 */
@Composable
private fun SourceBadge(source: PromptSourceUi) {
    val t = LocalConsoleTokens.current
    val (label, color) = when (source) {
        PromptSourceUi.builtin -> "官方预置" to t.l1Info
        PromptSourceUi.cow -> "CoW 同步" to t.dataRef
        PromptSourceUi.user -> "用户" to t.l1Ok
    }
    Badge(label, color)
}

@Composable
private fun Badge(label: String, color: Color) {
    Text(
        text = label,
        modifier = Modifier
            .border(1.dp, color, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.microSm, color = color),
    )
}

/** 全局 Prompt 卡片（官方预置 / user 落盘，常驻注入）。 */
@Composable
private fun GlobalPromptCard(row: GlobalPromptRowUi) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(bottom = 8.dp)
            .fillMaxWidth()
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        Text(
            text = row.name,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
        )
        Spacer(Modifier.height(2.dp))
        SourceBadge(row.source)
        Spacer(Modifier.height(2.dp))
        Text(
            text = row.description.ifEmpty { "（无描述）" },
            style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = row.content,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = listOfNotNull(
                "${estimateTokens(row.content)}/$GLOBAL_SKILL_BUDGET_TOKENS Tokens",
                row.updatedAt?.let { "更新于 $it" },
            ).joinToString(" · "),
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = Fsz.micro,
                color = t.terminalMuted,
            ),
        )
    }
}

/** MCP 服务 Prompt 卡片（appScoped：活态注入面 / 落盘基线）。 */
@Composable
private fun ServerPromptCard(row: ServerPromptRowUi) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(bottom = 8.dp)
            .fillMaxWidth()
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        Text(
            text = row.name,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
        )
        Spacer(Modifier.height(2.dp))
        // 徽标行：来源 / 服务 / 模板版本 / 本地覆写。
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            SourceBadge(row.source)
            Spacer(Modifier.width(6.dp))
            row.serverId?.let { Badge("[$it]", t.terminalMuted) }
            Spacer(Modifier.width(6.dp))
            row.version?.let { Badge("v$it", t.terminalMuted) }
            Spacer(Modifier.width(6.dp))
            if (row.overridden) Badge("本地覆写", t.l2Warn)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = row.description.ifEmpty { "（无描述）" },
            style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
        )
        Spacer(Modifier.height(4.dp))
        if (row.content.isEmpty()) {
            Text(
                text = "（正文来自服务端，未覆写时不落盘——连接后展示实际注入内容）",
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
        } else {
            Text(
                text = row.content,
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            )
            Text(
                text = "${estimateTokens(row.content)} Tokens",
                modifier = Modifier.padding(top = 4.dp),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.micro,
                    color = t.terminalMuted,
                ),
            )
        }
    }
}
