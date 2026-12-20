package com.zzh.goodhub.ui.cards

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 资源中心 · 单服务工具区（对位 lib/ui/components/server_tools_list.dart，2026-11-02
 * 二次改版：卡头合并）。
 *
 * 原独立「MCP 工具目录」段拆解归并进各服务卡（远端节点卡 / 本地插件卡）。组件只渲染
 * **工具体**（无头部展开条），展开由父卡接管——整行卡头可点 + 钉选后箭头 + 来源标识
 * 右上角 + 「共享 x / 共 y 个工具」并入卡头信息行。
 *
 * **取数（§8.1 注入位范式）**：经注入的 [ServerToolsUiSource] 收口；纯浏览面，
 * 挂载原语拉完即释放（mount→listTools→release，不常驻 face）；单服务失败独立降级
 * 不阻断同卡其余态。
 * **排序（MC2 内层）**：shared→private→未声明，同级按名升序。**三态（MC3）**：
 * 显式 shared / 显式 private / 未声明兜底（SDK<0.2.0 存量插件，防把兜底当刻意私有）。
 */

/** 单服务工具条目（McpCatalogTool 最小投影）。 */
data class ServerToolsEntry(
    val name: String,
    val description: String,
    /** 工具是否在插件清单中显式声明（未声明 = 存量兜底）。 */
    val declared: Boolean,
    /** 显式声明时的可见性：true = shared / false = private（未声明时忽略）。 */
    val shared: Boolean,
)

/** 工具区装载概要（上抛卡头信息行用）：loading / error / done(total, shared)。 */
data class ServerToolsSummary(
    val loading: Boolean,
    val error: Boolean,
    val total: Int,
    /** 显式声明 shared 的工具数（未声明兜底不计入）。 */
    val shared: Int,
) {
    companion object {
        fun loading() = ServerToolsSummary(loading = true, error = false, total = 0, shared = 0)
        fun error() = ServerToolsSummary(loading = false, error = true, total = 0, shared = 0)
        fun done(total: Int, shared: Int) =
            ServerToolsSummary(loading = false, error = false, total = total, shared = shared)
    }
}

/** 单服务工具装载注入位（挂载→listTools→释放；失败仅降级该卡）。 */
interface ServerToolsUiSource {
    /** 拉取指定服务的工具清单（svcId = ServerEndpoint.id / LocalPluginInfo.serverId）。 */
    suspend fun loadServerTools(svcId: String): List<ServerToolsEntry>
}

/**
 * 单服务工具区组件（**纯工具体**，无头部）：注入 [source] / [svcId] /
 * [changesTick]（包变更热刷新对位——tick 递增即重拉）/ [onSummary]（概要上抛卡头）/
 * [errorRow]（面板级错误行注入，与段级口径一致）。
 * 装载与展开态解耦——折叠也装载（卡头需显示工具计数）。
 */
@Composable
fun ServerToolsBody(
    source: ServerToolsUiSource?,
    svcId: String,
    modifier: Modifier = Modifier,
    changesTick: Int = 0,
    /** 展开态由父卡接管：折叠时仅装载计数（卡头概要用），不渲染列表。 */
    expanded: Boolean = true,
    onSummary: ((ServerToolsSummary) -> Unit)? = null,
    errorRow: @Composable ((String, () -> Unit) -> Unit)? = null,
) {
    val t = LocalConsoleTokens.current
    var loading by remember { mutableStateOf(true) }
    var tools by remember { mutableStateOf<List<ServerToolsEntry>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableStateOf(0) }

    // 装载 + 包变更热刷新（changesTick 对位 Dart changes 流订阅；retryTick 对位重试）。
    LaunchedEffect(source, svcId, changesTick, retryTick) {
        if (source == null) {
            loading = false
            error = "工具源未接入"
            onSummary?.invoke(ServerToolsSummary.error())
            return@LaunchedEffect
        }
        loading = true
        error = null
        onSummary?.invoke(ServerToolsSummary.loading())
        runCatching { source.loadServerTools(svcId) }
            .onSuccess {
                tools = it
                loading = false
                onSummary?.invoke(ServerToolsSummary.done(it.size, sharedCount(it)))
            }
            .onFailure {
                loading = false
                error = "${it.message ?: it}"
                onSummary?.invoke(ServerToolsSummary.error())
            }
    }

    // 折叠门闩：装载面（上）照跑，渲染面仅在展开时呈现（展开由父卡接管）。
    if (!expanded) return

    when {
        loading -> Text(
            text = "加载工具…",
            style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
            modifier = modifier.padding(vertical = 4.dp),
        )
        error != null -> {
            if (errorRow != null) {
                errorRow(error!!, {
                    retryTick++
                })
            } else {
                Text(
                    text = "工具加载失败",
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                    modifier = modifier.padding(vertical = 4.dp),
                )
            }
        }
        tools.isEmpty() -> Text(
            text = "（该服务未声明工具）",
            style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
            modifier = modifier.padding(vertical = 4.dp),
        )
        else -> Column(modifier = modifier) {
            sortedTools(tools).forEach { tool ->
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.padding(vertical = 4.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = tool.name,
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                        )
                        if (tool.description.isNotEmpty()) {
                            Text(
                                text = tool.description,
                                style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    VisPill(t, visLabel(tool), visColor(t, tool))
                }
            }
        }
    }
}

/** MC3 shared 计数（未声明兜底不计入）。 */
private fun sharedCount(tools: List<ServerToolsEntry>) =
    tools.count { it.declared && it.shared }

/** 组内工具排序（MC2 内层）：shared(0)→private(1)→未声明(2)，同级按名升序。 */
private fun rank(tool: ServerToolsEntry) =
    if (tool.declared) (if (tool.shared) 0 else 1) else 2

private fun sortedTools(tools: List<ServerToolsEntry>): List<ServerToolsEntry> =
    tools.sortedWith(compareBy({ rank(it) }, { it.name }))

/** 三态可见性文案（MC3：未声明单独标，防把兜底当刻意私有）。 */
private fun visLabel(tool: ServerToolsEntry) =
    when {
        !tool.declared -> "未声明"
        tool.shared -> "共享"
        else -> "私有"
    }

private fun visColor(t: goodhub.core.tokens.ConsoleTokens, tool: ServerToolsEntry): Color =
    when {
        !tool.declared -> t.l2Warn
        tool.shared -> t.l1Ok
        else -> t.terminalMuted
    }

/** 可见性 pill（边框 50% 透明度 + cardRadius 圆角，对位 _pill）。 */
@Composable
private fun VisPill(t: goodhub.core.tokens.ConsoleTokens, label: String, color: Color) {
    val border by animateColorAsState(color.copy(alpha = 0.5f), animationSpec = tween(t.fastDurationMs), label = "visPill")
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .border(1.dp, border, androidx.compose.foundation.shape.RoundedCornerShape(t.cardRadius.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(label, style = TextStyle(fontSize = Fsz.microSm, color = color))
    }
}

/** 来源/隐私标注 pill（MC4：远程/本地只是标注，不作分组维度）——渲染在卡头右上角。 */
@Composable
fun ServerSourcePill(t: goodhub.core.tokens.ConsoleTokens, label: String, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .border(1.dp, t.terminalMuted.copy(alpha = 0.5f), androidx.compose.foundation.shape.RoundedCornerShape(t.cardRadius.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(label, style = TextStyle(fontSize = Fsz.microSm, color = t.terminalMuted))
    }
}

/** 工具装载概要 → 卡头信息行文案（折叠态带「点击展开」示意，展开态收敛）。 */
fun serverToolsMetaText(s: ServerToolsSummary?, expanded: Boolean): String {
    if (s == null || s.loading) return "工具加载中…"
    if (s.error) return "工具加载失败"
    if (s.total == 0) return "未声明工具"
    val base = "共享 ${s.shared} / 共 ${s.total} 个工具"
    return if (expanded) base else "$base · 点击展开"
}

/** 展开箭头（钉选按钮后，180° 翻转动画，§4.2 紧凑时长）。 */
@Composable
fun ServerExpandChevron(t: goodhub.core.tokens.ConsoleTokens, expanded: Boolean, modifier: Modifier = Modifier) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(t.fastDurationMs),
        label = "expandChevron",
    )
    Icon(
        imageVector = Icons.Filled.ExpandMore,
        contentDescription = null,
        tint = t.l1Info,
        modifier = modifier
            .padding(4.dp)
            .rotate(rotation),
    )
}
