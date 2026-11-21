package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页 · Server 节点卡段（对位 lib/ui/sections/nodes_section.dart，M4-T5）：
 * 端点目录读写、令牌存况、探活编排、增删改表单、挂载开关、默认私有服务钉选
 * 渲染全部自持。
 *
 * 迁移语义原样保留：
 * - 服务全生命周期收敛本段（同一 ServerEndpointStore 文件）；
 * - 挂载/卸载只摘出连接池，配置与令牌保留；删除连带清令牌且先确认；
 * - 探活状态按现目录裁剪（删掉的端点不留残影）；读取失败置面板级错误态；
 * - 默认私有钉选 owner 在页面（与本地插件段共用统一默认键），本段只透传。
 *
 * 依赖面（端点存储/探活）以注入位承载，工具体渲染归 confirm-gate 卡族批。
 */

/** 远端服务端点（ServerEndpoint 最小镜像）。 */
data class ServerEndpointUi(
    val id: String,
    val name: String,
    val endpoint: String,
    val enabled: Boolean = true,
    val hasKey: Boolean = false,
    val tierPrivate: Boolean = true,
)

/** 探活结果（NodeProbeResult 最小镜像）。 */
data class NodeProbeUiResult(
    val online: Boolean,
    val authDenied: Boolean = false,
    val latencyMs: Int = 0,
    val toolCount: Int? = null,
)

/** 节点段注入位（端点存储 + 探活）。 */
interface NodesUiSource {
    suspend fun load(): List<ServerEndpointUi>
    suspend fun save(endpoints: List<ServerEndpointUi>)
    suspend fun apiKey(endpointId: String): String?
    suspend fun setApiKey(endpointId: String, token: String?)
    suspend fun probe(endpoint: String, apiKey: String?): NodeProbeUiResult
}

@Composable
fun NodesSection(
    source: NodesUiSource?,
    autoProbe: Boolean = true,
    isDefaultPrivate: (String) -> Boolean,
    onPinToggle: (String, String, Boolean) -> Unit,
    onFlash: (String) -> Unit,
) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var endpoints by remember { mutableStateOf<List<ServerEndpointUi>>(emptyList()) }
    var epKeys by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var probeStates by remember { mutableStateOf<Map<String, NodeProbeUiResult?>>(emptyMap()) }
    var probing by remember { mutableStateOf(false) }
    var expandedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var addingEp by remember { mutableStateOf(false) }
    var nodesError by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ServerEndpointUi?>(null) }

    // 段自持初始化：先读端点目录，再自动探活一次（重试入口 = initNodes 不含探活）。
    fun initNodes() {
        scope.launch {
            if (source == null) return@launch
            try {
                val eps = source.load()
                val keys = mutableMapOf<String, String?>()
                for (e in eps) {
                    keys[e.id] = runCatching { source.apiKey(e.id) }.getOrNull()
                }
                endpoints = eps
                epKeys = keys
                addingEp = false
                editingId = null
                // 探活状态按现目录裁剪（删掉的端点不留残影）。
                probeStates = probeStates.filterKeys { id -> eps.any { it.id == id } }
                nodesError = null
                loaded = true
            } catch (e: Exception) {
                nodesError = "节点目录读取失败：$e"
            }
        }
    }
    LaunchedEffect(Unit) {
        initNodes()
        val src = source ?: return@LaunchedEffect
        // P2：自动探活一次（「未探测 · 已存令牌」不再让用户先找按钮）。
        if (autoProbe && endpoints.isNotEmpty()) {
            probing = true
            val map = probeStates.toMutableMap()
            for (e in endpoints) {
                map[e.id] = null // null = 探测中
                val key = runCatching { src.apiKey(e.id) }.getOrNull()
                map[e.id] = runCatching {
                    src.probe(e.endpoint, key?.takeIf { it.isNotEmpty() })
                }.getOrNull()
            }
            probeStates = map
            probing = false
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Server 节点",
                    style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
                if (endpoints.isNotEmpty()) {
                    TextButton(enabled = !probing, onClick = {
                        scope.launch {
                            probing = true
                            val map = probeStates.toMutableMap()
                            for (e in endpoints) {
                                map[e.id] = null
                                val key = runCatching { source?.apiKey(e.id) }.getOrNull()
                                map[e.id] = source?.let {
                                    runCatching { it.probe(e.endpoint, key?.takeIf { k -> k.isNotEmpty() }) }.getOrNull()
                                }
                            }
                            probeStates = map
                            probing = false
                        }
                    }) {
                        Icon(Icons.Filled.Radar, contentDescription = null, modifier = Modifier.width(16.dp))
                        Text(if (probing) "探测中…" else "探测全部")
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "已配置的 MCP 服务节点。卸载开关只把节点摘出会话装配，配置与" +
                    "令牌保留；鉴权被拒（403）用红色标注，与离线区分。" +
                    "图钉 = 钉选为默认私有服务（新会话跟随默认绑定，无钉选则公共" +
                    "起步；聊天页弹层可即时改本次会话）。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
            Spacer(Modifier.height(8.dp))
            when {
                nodesError != null -> PanelErrorRow(message = nodesError ?: "", onRetry = { initNodes() })
                source == null || !loaded -> Text(
                    text = "读取节点目录…",
                    modifier = Modifier.padding(8.dp),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                )
                else -> {
                    for (ep in endpoints) {
                        NodeItem(
                            ep = ep,
                            probe = probeStates[ep.id],
                            probing = probeStates.containsKey(ep.id) && probeStates[ep.id] == null,
                            tokenStored = !epKeys[ep.id].isNullOrEmpty(),
                            expanded = expandedIds.contains(ep.id),
                            editing = editingId == ep.id,
                            isDefaultPrivate = isDefaultPrivate,
                            onToggleExpand = {
                                expandedIds = if (expandedIds.contains(ep.id)) {
                                    expandedIds - ep.id
                                } else {
                                    expandedIds + ep.id
                                }
                            },
                            onToggleEdit = {
                                editingId = if (editingId == ep.id) null else ep.id
                                if (editingId != null) expandedIds = expandedIds + ep.id
                            },
                            onDelete = { deleteTarget = ep },
                            onToggleMounted = { v ->
                                val src = source
                                scope.launch {
                                    src.save(endpoints.map { if (it.id == ep.id) it.copy(enabled = v) else it })
                                    endpoints = src.load()
                                    onFlash(if (v) "✓ 已挂载 ${ep.name}" else "⊘ 已卸载 ${ep.name}（配置与令牌保留）")
                                }
                            },
                            onPinToggle = onPinToggle,
                        )
                    }
                    if (endpoints.isEmpty()) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(
                                text = "（暂无节点——点下方「添加服务」接入远程 MCP；本地插件见下方「本地插件」面板）",
                                style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                            )
                        }
                    }
                    if (!addingEp && editingId == null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                            TextButton(onClick = { addingEp = true }) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.width(16.dp))
                                Text("添加服务")
                            }
                        }
                    }
                    // 添加/编辑表单（ServerEndpointForm 对位件，2026-11-21 面②补线）：
                    // 全生命周期收敛本段——新增与编辑共用一-form；apiKey 只走 setApiKey
                    // 安全存储通道（F1.12），不进目录 JSON。
                    if (addingEp || editingId != null) {
                        val editing = editingId?.let { id -> endpoints.firstOrNull { it.id == id } }
                        ServerEndpointForm(
                            initialName = editing?.name ?: "",
                            initialEndpoint = editing?.endpoint ?: "",
                            hasStoredKey = editing != null && !epKeys[editing.id].isNullOrEmpty(),
                            onDismiss = {
                                addingEp = false
                                editingId = null
                            },
                            onSave = { name, endpoint, apiKey ->
                                val epId = editing?.id ?: "ep_${java.util.UUID.randomUUID().toString().replace("-", "").take(16)}"
                                val next = endpoints.filterNot { it.id == epId } + ServerEndpointUi(
                                    id = epId,
                                    name = name,
                                    endpoint = endpoint,
                                    enabled = editing?.enabled ?: true,
                                    hasKey = editing?.hasKey ?: apiKey.isNotBlank(),
                                    tierPrivate = editing?.tierPrivate ?: true,
                                )
                                scope.launch {
                                    try {
                                        source.save(next)
                                        if (apiKey.isNotBlank()) source.setApiKey(epId, apiKey)
                                        onFlash(if (editing == null) "✓ 已添加服务 $name" else "✓ 已更新服务 $name")
                                    } catch (e: Exception) {
                                        onFlash("⚠ 保存失败：${e.message ?: "请稍后重试"}")
                                    }
                                    initNodes()
                                }
                                addingEp = false
                                editingId = null
                            },
                        )
                    }
                }
            }
        }
    }

    // 删除确认弹卡：破坏性防护——删除连带清令牌，先确认。
    deleteTarget?.let { ep ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除服务 ${ep.name}") },
            text = { Text("端点配置及其已存令牌将被一并清除，不可恢复。") },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        try {
                            source?.save(endpoints.filter { it.id != ep.id })
                            source?.setApiKey(ep.id, null)
                            source?.let { endpoints = it.load() }
                            onFlash("✓ 已删除服务 ${ep.name}")
                        } catch (e: Exception) {
                            onFlash("⚠ 删除失败：配置或令牌清除未完成，请稍后重试")
                        }
                    }
                }) { Text("删除") }
            },
        )
    }
}

/**
 * 端点添加/编辑表单（ServerEndpointForm 对位件，2026-11-21 面②补线）：
 * name/endpoint 必填；apiKey 编辑态留空 = 保持已存令牌（不回写覆盖）。
 */
@Composable
private fun ServerEndpointForm(
    initialName: String,
    initialEndpoint: String,
    hasStoredKey: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, endpoint: String, apiKey: String) -> Unit,
) {
    val t = LocalConsoleTokens.current
    var name by remember { mutableStateOf(initialName) }
    var endpoint by remember { mutableStateOf(initialEndpoint) }
    var apiKey by remember { mutableStateOf("") }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        Text(
            text = if (initialName.isEmpty()) "添加远程 MCP 服务" else "编辑服务 $initialName",
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
        )
        Spacer(Modifier.height(6.dp))
        androidx.compose.material3.OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("服务名称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        androidx.compose.material3.OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it },
            label = { Text("端点 URL（http(s)://…/mcp）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        androidx.compose.material3.OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = {
                Text(if (hasStoredKey) "Bearer 令牌（留空 = 保持已存）" else "Bearer 令牌（可空）")
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = name.isNotBlank() && endpoint.isNotBlank(),
                onClick = { onSave(name.trim(), endpoint.trim(), apiKey) },
            ) { Text("保存") }
        }
    }
}

/** 在线状态点（在线绿 / 待授权与离线 Rose / 探测中 Cyan / 未探测灰）。 */@Composable
private fun StatusDot(probing: Boolean, probe: NodeProbeUiResult?) {
    val t = LocalConsoleTokens.current
    val color = when {
        probing -> t.l1Info
        probe == null -> t.terminalMuted
        probe.online && !probe.authDenied -> t.l1Ok
        else -> t.danger
    }
    Box(Modifier.size(10.dp).background(color, CircleShape))
}

/** 鉴权态（F1.17）：已授权 / 令牌需重新录入 / 待授权 403（Rose）/ 离线。 */
private fun authLabel(ep: ServerEndpointUi, probe: NodeProbeUiResult?, tokenStored: Boolean): String {
    if (probe != null && probe.online) return "已授权"
    if (ep.hasKey && !tokenStored) return "⚠ 令牌需重新录入"
    if (probe != null && probe.authDenied) return "⚠ 服务拒绝了访问（请检查令牌授权）"
    if (probe != null) return "离线"
    return if (ep.hasKey) "未探测 · 已存令牌" else "未探测 · 无令牌"
}

@Composable
private fun NodeItem(
    ep: ServerEndpointUi,
    probe: NodeProbeUiResult?,
    probing: Boolean,
    tokenStored: Boolean,
    expanded: Boolean,
    editing: Boolean,
    isDefaultPrivate: (String) -> Boolean,
    onToggleExpand: () -> Unit,
    onToggleEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleMounted: (Boolean) -> Unit,
    onPinToggle: (String, String, Boolean) -> Unit,
) {
    val t = LocalConsoleTokens.current
    val eligible = ep.enabled && ep.tierPrivate
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        // 卡头 = 展开器：整行可点；编辑/删除/钉选/开关各自消费自身手势。
        Column(
            Modifier
                .clickable(onClick = onToggleExpand)
                .padding(8.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 3.dp)) { StatusDot(probing, probe) }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = ep.name,
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!ep.enabled) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "已卸载",
                                style = TextStyle(fontSize = Fsz.microSm, color = t.terminalMuted),
                            )
                        }
                        // 默认私有 pill（仅 eligible 时出现）。
                        if (eligible && isDefaultPrivate(ep.id)) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "默认私有",
                                style = TextStyle(
                                    fontSize = Fsz.microSm,
                                    color = t.l1Ok,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                    }
                    Text(
                        text = "${ep.endpoint}\n" + authLabel(ep, probe, tokenStored),
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = Fsz.micro,
                            color = t.terminalMuted,
                        ),
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 内联编辑/删除（P1 设置拆分：全生命周期收敛本面板）。
                IconButton(onClick = onToggleEdit) {
                    Icon(
                        imageVector = if (editing) Icons.Filled.Close else Icons.Filled.Edit,
                        contentDescription = if (editing) "收起" else "编辑",
                        modifier = Modifier.width(18.dp),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除", modifier = Modifier.width(18.dp))
                }
                // 默认私有服务钉选（非破坏性即时写，无确认卡）。
                if (eligible) {
                    IconButton(onClick = { onPinToggle(ep.id, ep.name, isDefaultPrivate(ep.id)) }) {
                        Icon(
                            imageVector = if (isDefaultPrivate(ep.id)) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            contentDescription = if (isDefaultPrivate(ep.id)) "取消默认私有服务" else "设为默认私有服务",
                            tint = if (isDefaultPrivate(ep.id)) t.l1Ok else Color.Unspecified,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                // 挂载/卸载开关（破坏性操作与高频开关之间留间距，防误触）。
                Switch(checked = ep.enabled, onCheckedChange = onToggleMounted)
            }
            // 展开区：仅展示端点遥测；编辑表单收敛段级共用（editingId → ServerEndpointForm）。
            if (expanded) {
                Text(
                    text = "端点：${ep.endpoint}",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetrySm,
                        color = t.terminalMuted,
                    ),
                )
            }
        }
    }
}
