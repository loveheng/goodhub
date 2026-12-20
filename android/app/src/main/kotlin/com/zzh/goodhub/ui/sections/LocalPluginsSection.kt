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
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.cards.ServerToolsBody
import com.zzh.goodhub.ui.cards.ServerToolsSummary
import com.zzh.goodhub.ui.cards.ServerToolsUiSource
import com.zzh.goodhub.ui.cards.TrustPluginDialog
import com.zzh.goodhub.ui.cards.TrustPluginUiInfo
import com.zzh.goodhub.ui.cards.serverToolsMetaText
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页/资源中心 · 本地插件段（对位 lib/ui/sections/local_plugins_section.dart，
 * window-slim P1-A）：Binder 同机发现、信任治理、挂载开关、钉选与卡片渲染自持。
 *
 * 迁移语义原样保留：
 * - 同签名私有生态免确认自动信任；第三方走信任确认后入白名单；
 * - 撤销信任 = 仅移出白名单不动连接池（装配期闸门，非长连接状态）；
 * - 包变更流 → 重扫热刷新（重试路径防重复订阅）。
 *
 * 依赖面（发现扫描/信任白名单/挂载开关/钉选持久）以注入位承载，工具体渲染
 * （ServerToolsList 对位件）归 confirm-gate 卡族批。
 */

/** 本地插件发现条目（LocalPluginInfo 最小镜像）。 */
data class LocalPluginUiInfo(
    val transportId: String,
    val serverId: String,
    val serverTitle: String,
    val packageName: String,
    val sameSignature: Boolean,
    /** 签名 SHA-256（信任卡展示用；发现面缺省给空串）。 */
    val signatureSha256: String = "",
)

/** 本地插件段注入位（发现/信任/开关）。 */
interface LocalPluginsUiSource {
    suspend fun scan(): List<LocalPluginUiInfo>
    suspend fun trustedPackages(): Set<String>
    suspend fun untrust(packageName: String)
    suspend fun isPluginEnabled(packageName: String): Boolean
    suspend fun setPluginEnabled(packageName: String, enabled: Boolean)

    /** 信任并持久化入白名单（信任卡确认后调用；Expand-Contract 扩位，缺省空实现）。 */
    suspend fun trust(packageName: String, signatureSha256: String, serverTitle: String) {}
}

@Composable
fun LocalPluginsSection(
    source: LocalPluginsUiSource?,
    changesTick: Int,
    isDefaultPrivate: (String) -> Boolean,
    onPinToggle: suspend (String, String, Boolean) -> Unit,
    onFlash: (String) -> Unit,
    tools: ServerToolsUiSource? = null,
) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var plugins by remember { mutableStateOf<List<LocalPluginUiInfo>>(emptyList()) }
    var trustedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var enabledMap by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var expandedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    var untrustTarget by remember { mutableStateOf<LocalPluginUiInfo?>(null) }
    var trustTarget by remember { mutableStateOf<LocalPluginUiInfo?>(null) }

    // 重扫热刷新：changesTick 变化即重扫（重试路径防重复订阅由单一定时口承载）。
    LaunchedEffect(changesTick) {
        if (source == null) return@LaunchedEffect
        try {
            val found = source.scan()
            val trusted = runCatching { source.trustedPackages() }.getOrDefault(emptySet())
            val enabled = mutableMapOf<String, Boolean>()
            for (p in found) {
                enabled[p.packageName] = runCatching { source.isPluginEnabled(p.packageName) }.getOrDefault(true)
            }
            plugins = found
            trustedPackages = trusted
            enabledMap = enabled
            error = null
        } catch (e: Exception) {
            error = "本地插件读取失败：$e"
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "本地插件（同机发现）",
                    style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "发现 ${plugins.size} 项",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetrySm,
                        color = t.terminalMuted,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "已安装且声明 MCP_SERVER 的同机插件，零配置自动挂载；同签名私有生态免确认，" +
                    "第三方首次需信任确认。不进手填配置（与远端节点不同源）。" +
                    "图钉 = 钉选为默认私有服务（与「Server 节点」同一默认键）。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
            Spacer(Modifier.height(8.dp))
            if (error != null) {
                PanelErrorRow(message = error ?: "", onRetry = { /* 重扫由 changesTick 驱动 */ })
            } else {
                for (p in plugins) {
                    LocalPluginItem(
                        p = p,
                        trusted = p.sameSignature || trustedPackages.contains(p.packageName),
                        enabled = enabledMap[p.packageName] ?: true,
                        expanded = expandedIds.contains(p.transportId),
                        tools = tools,
                        changesTick = changesTick,
                        isDefaultPrivate = isDefaultPrivate,
                        onToggle = { enabled ->
                            scope.launch {
                                runCatching { source?.setPluginEnabled(p.packageName, enabled) }
                                    .onSuccess {
                                        enabledMap = enabledMap + (p.packageName to enabled)
                                        onFlash(
                                            if (enabled) "✓ 已启用 ${p.serverTitle}（网关与下次装配生效）"
                                            else "✓ 已停用 ${p.serverTitle}（本机与网关均不再挂载）"
                                        )
                                    }
                                    .onFailure { e ->
                                        onFlash("⚠ 切换失败：${e.message}")
                                    }
                            }
                        },
                        onToggleExpand = {
                            expandedIds = if (expandedIds.contains(p.transportId)) {
                                expandedIds - p.transportId
                            } else {
                                expandedIds + p.transportId
                            }
                        },
                        onTrust = {
                            // 信任卡（卡族批落位）：确认后持久化入白名单 + 重扫刷新。
                            trustTarget = p
                        },
                        onUntrust = { untrustTarget = p },
                        onPin = { id, label, isDefault ->
                            scope.launch { onPinToggle(id, label, isDefault) }
                        },
                    )
                }
                if (plugins.isEmpty()) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(
                            text = "（暂无本地插件——安装声明 MCP_SERVER 的同机应用后自动出现）",
                            style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                        )
                    }
                }
            }
        }
    }

    // 撤销信任确认弹卡：语义 = 仅移出白名单，不动连接池（装配期校验）。
    untrustTarget?.let { p ->
        AlertDialog(
            onDismissRequest = { untrustTarget = null },
            title = { Text("撤销信任") },
            text = {
                Text(
                    "撤销后「${p.serverTitle}」：本机下次使用需重新确认信任；" +
                        "PC 远程网关将不再暴露它。当前会话已建立的连接不受影响。",
                )
            },
            dismissButton = {
                TextButton(onClick = { untrustTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    untrustTarget = null
                    scope.launch {
                        runCatching { source?.untrust(p.packageName) }
                            .onSuccess {
                                onFlash("✓ 已撤销对 ${p.serverTitle} 的信任")
                                // 重扫由 changesTick 驱动。
                            }
                            .onFailure { e -> onFlash("⚠ 撤销信任失败：${e.message}") }
                    }
                }) { Text("撤销信任") }
            },
        )
    }

    // 信任确认弹卡（thirdconnect §1.2.6）：确认后持久化入白名单；拒绝 = 本次不挂载。
    trustTarget?.let { p ->
        TrustPluginDialog(
            info = TrustPluginUiInfo(
                serverId = p.serverId,
                serverTitle = p.serverTitle,
                packageName = p.packageName,
                signatureSha256 = p.signatureSha256,
            ),
            onConfirm = {
                trustTarget = null
                scope.launch {
                    runCatching {
                        source?.trust(p.packageName, p.signatureSha256, p.serverTitle)
                    }.onSuccess {
                        onFlash("✓ 已信任 ${p.serverTitle.ifEmpty { p.serverId }}")
                    }.onFailure { e -> onFlash("⚠ 信任失败：${e.message}") }
                }
            },
            onDeny = { trustTarget = null },
        )
    }
}

@Composable
private fun LocalPluginItem(
    p: LocalPluginUiInfo,
    trusted: Boolean,
    enabled: Boolean,
    expanded: Boolean,
    tools: ServerToolsUiSource?,
    changesTick: Int,
    isDefaultPrivate: (String) -> Boolean,
    onToggle: (Boolean) -> Unit,
    onToggleExpand: () -> Unit,
    onTrust: () -> Unit,
    onUntrust: () -> Unit,
    onPin: (String, String, Boolean) -> Unit,
) {
    val t = LocalConsoleTokens.current
    var toolsSummary by remember { mutableStateOf<ServerToolsSummary?>(null) }
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        // 卡头 = 展开器（整行可点；开关/信任按钮各自消费自身手势，不触发展开）。
        Column(
            Modifier
                .clickable(onClick = onToggleExpand)
                .padding(8.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                // 已发现即接入（Binder 通道存在 = 自动挂载）。
                Box(
                    Modifier
                        .padding(top = 3.dp)
                        .size(10.dp)
                        .background(t.l1Ok, CircleShape),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = p.serverTitle.ifEmpty { p.serverId },
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${p.packageName}\n${p.transportId}",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = Fsz.micro,
                            color = t.terminalMuted,
                        ),
                    )
                    Spacer(Modifier.height(4.dp))
                    // 状态行：挂载开关 + 默认私有 pill + 信任态（放不下自动换行）。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = enabled, onCheckedChange = onToggle)
                        Text(
                            text = if (enabled) "已挂载（自动）" else "已停用",
                            style = TextStyle(
                                fontSize = Fsz.microSm,
                                color = if (enabled) t.terminalMuted else t.danger,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        if (isDefaultPrivate(p.serverId)) {
                            Text(
                                text = "默认私有",
                                style = TextStyle(
                                    fontSize = Fsz.microSm,
                                    color = t.l1Ok,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        if (p.sameSignature) {
                            Text(
                                text = "私有生态 · 自动信任",
                                style = TextStyle(
                                    fontSize = Fsz.microSm,
                                    color = t.l1Ok,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        } else if (trusted) {
                            Text(
                                text = "已信任",
                                style = TextStyle(
                                    fontSize = Fsz.microSm,
                                    color = t.l1Ok,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            // P1-8：撤销入口补后果提示（可发现性 = 看得见 + 看得懂）。
                            TextButton(onClick = onUntrust) { Text("撤销") }
                        } else {
                            Text(
                                text = "待信任",
                                style = TextStyle(
                                    fontSize = Fsz.microSm,
                                    color = t.l2Warn,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            TextButton(onClick = onTrust) { Text("信任") }
                        }
                    }
                    // 工具概要并入卡头信息行（serverToolsMetaText 对位，装载态经 summary 上抛）。
                    Text(
                        text = serverToolsMetaText(toolsSummary, expanded = expanded),
                        style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (p.serverId.isNotEmpty()) {
                    IconButton(onClick = {
                        onPin(p.serverId, p.serverTitle.ifEmpty { p.serverId }, isDefaultPrivate(p.serverId))
                    }) {
                        Icon(
                            imageVector = if (isDefaultPrivate(p.serverId)) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            contentDescription = if (isDefaultPrivate(p.serverId)) "取消默认私有服务" else "设为默认私有服务",
                            tint = if (isDefaultPrivate(p.serverId)) t.l1Ok else t.terminalMuted,
                        )
                    }
                }
            }
        }
        // 工具体（ServerToolsList 对位件）：折叠也装载（卡头需显示工具计数），
        // 单服务失败独立降级不阻断同卡其余态。
        if (p.serverId.isNotEmpty()) {
            ServerToolsBody(
                source = tools,
                svcId = p.serverId,
                changesTick = changesTick,
                expanded = expanded,
                onSummary = { toolsSummary = it },
            )
        }
    }
}
