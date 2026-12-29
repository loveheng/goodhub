package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import kotlinx.coroutines.launch
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 设置页/资源中心 · 端侧模型段（对位 lib/ui/sections/on_device_model_section.dart，
 * 资产面 2026-11-02）：模型目录展示、本地导入、选择持久化、删除。
 *
 * **IA 归位**：本段只管「资产面」（导入/删除/选择）；端侧**配置**归设置页
 * OnDeviceConfigSection。导入流程走共享组件（onDeviceModelImport 单源），
 * 资产管理/选择持久化/历史策略偏好均以注入位承载（数据模型最小镜像，
 * 生产装配归页面壳 #7）。
 */

/** 已装模型（InstalledModel 最小镜像）。 */
data class InstalledModelUi(
    val dirName: String,
    val displayName: String,
    val runtime: String,
    val totalBytes: Long,
    val templateVerified: Boolean?,
)

/** 运行环境实况票据（SessionTicket 最小镜像；null = :engine 不可达——不猜）。 */
data class SessionTicketUi(
    val modelId: String,
    val runtimeDetail: String,
    val statusName: String,
)

/** 资产面注入位（对位 OnDeviceAssetManager + Selection/PolicySelection 读写面）。 */
interface OnDeviceModelUiSource {
    suspend fun listInstalled(): List<InstalledModelUi>
    suspend fun selectedDir(): String?
    suspend fun writeSelected(dirName: String)
    suspend fun policyForModel(dirName: String): String
    suspend fun writePolicyForModel(dirName: String, policyId: String)
    suspend fun deleteModel(m: InstalledModelUi): Boolean
    suspend fun sessionTicket(): SessionTicketUi?
}

/** 历史策略 id（Dart HistoryPolicyIds 值域单源对齐——下划线，mcpbridge 运行面同值）。 */
object HistoryPolicyIds {
    const val dropOldest = "drop_oldest"
    const val anchorRecent = "anchor_recent"
    const val rollingSummary = "rolling_summary"
    const val bare = "bare"

    fun label(id: String): String = when (id) {
        dropOldest -> "滑动窗口"
        anchorRecent -> "锚点+近段"
        rollingSummary -> "滚动摘要"
        bare -> "裸 prompt（无历史）"
        else -> id
    }

    /** 全部合法 id（存储校验白名单，Dart HistoryPolicyIds.all 同概念）。 */
    val all = setOf(dropOldest, anchorRecent, rollingSummary, bare)

    /** 合法性校验（存储读回锚：非法 id 落侧别默认）。 */
    fun isValid(id: String): Boolean = id in all
}

/** 端侧历史策略默认 = ⓪ 裸 prompt（Dart kDeviceDefaultPolicyId 用户拍板 2026-11-03 对位：复读触发器整根拔除）。 */
const val DEVICE_DEFAULT_POLICY_ID = HistoryPolicyIds.bare

/** 单模型导入流程注入位（流程走共享组件单源，禁复制）。 */
var onDeviceModelImport: ((onFlash: (String) -> Unit, onImported: () -> Unit) -> Unit)? = null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnDeviceModelSection(source: OnDeviceModelUiSource?, onFlash: ((String) -> Unit)? = null) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<InstalledModelUi>>(emptyList()) }
    var selectedDir by remember { mutableStateOf<String?>(null) }
    var policyIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var ticket by remember { mutableStateOf<SessionTicketUi?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableStateOf(0) }
    var pendingDelete by remember { mutableStateOf<InstalledModelUi?>(null) }

    LaunchedEffect(refreshKey) {
        if (source == null) return@LaunchedEffect
        try {
            val installed = source.listInstalled()
            val selected = source.selectedDir()
            val policies = installed.associate { it.dirName to source.policyForModel(it.dirName) }
            models = installed
            selectedDir = selected
            policyIds = policies
            ticket = runCatching { source.sessionTicket() }.getOrNull()
        } catch (e: Exception) {
            error = "端侧模型目录读取失败：$e"
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "端侧模型",
                style = TextStyle(fontSize = Fsz.telemetry, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface),
            )
            Spacer(Modifier.height(4.dp))
            // 已装模型（注册表，身份唯一源）；导入入口同段（整段迁入资源中心
            // 「端侧模型」tab，流程走共享组件单源，禁复制）。
            TextButton(
                enabled = !busy,
                onClick = {
                    System.out.println("[qa-debug] import button clicked, flow=${if (onDeviceModelImport != null) "wired" else "null"}")
                    onDeviceModelImport?.invoke(onFlash ?: {}, { refreshKey++ })
                },
            ) {
                Text("＋ 导入模型（GGUF / QAIRT 包）")
            }
            Spacer(Modifier.height(6.dp))
            for (m in models) {
                ModelRow(
                    m = m,
                    selectedDir = selectedDir,
                    ticket = ticket,
                    policyId = policyIds[m.dirName] ?: DEVICE_DEFAULT_POLICY_ID,
                    busy = busy,
                    onSelect = {
                        onFlash?.invoke("端侧模型已切换为 ${m.displayName}，首次使用端侧时自动加载")
                        selectedDir = m.dirName
                    },
                    onDelete = { pendingDelete = m },
                    onPolicyChange = { pid ->
                        policyIds = policyIds + (m.dirName to pid)
                        onFlash?.invoke("历史策略已更新：${HistoryPolicyIds.label(pid)}（即时生效）")
                    },
                )
                Spacer(Modifier.height(6.dp))
            }
            error?.let {
                Spacer(Modifier.height(4.dp))
                PanelErrorRow(message = it, onRetry = { refreshKey++ })
            }
        }
    }

    // 删除确认弹卡（原样保留：移除资产不可逆提示）。
    pendingDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除端侧模型") },
            text = { Text("移除已导入的 ${m.displayName} 资产？（下次使用需重新导入）") },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    busy = true
                    error = null
                    val src = source
                    if (src != null) {
                        scope.launch {
                            val removed = runCatching { src.deleteModel(m) }.getOrDefault(false)
                            if (!removed) {
                                error = "删除失败：模型文件可能被占用，请关闭相关会话后重试"
                            } else {
                                refreshKey++
                                onFlash?.invoke("${m.displayName} 已删除")
                            }
                            busy = false
                        }
                    } else {
                        busy = false
                    }
                }) { Text("删除") }
            },
        )
    }
}

@Composable
private fun ModelRow(
    m: InstalledModelUi,
    selectedDir: String?,
    ticket: SessionTicketUi?,
    policyId: String,
    busy: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onPolicyChange: (String) -> Unit,
) {
    val t = LocalConsoleTokens.current
    val selected = selectedDir == m.dirName
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(
                text = m.displayName,
                style = TextStyle(fontSize = Fsz.body, color = if (selected) t.l1Ok else t.l1Info),
            )
            Text(
                text = "${runtimeLabel(m.runtime)}  ${sizeLabel(m.totalBytes)}" +
                    (if (m.templateVerified == false) "  未验证" else "") +
                    (if (selected) "  当前使用" else ""),
                style = TextStyle(
                    fontSize = Fsz.note,
                    color = if (selected) t.l1Ok else t.terminalMuted,
                ),
            )
            liveLabel(ticket, m)?.let {
                Text(
                    text = it,
                    style = TextStyle(
                        fontSize = Fsz.telemetrySm,
                        color = if (ticket?.runtimeDetail?.contains("unfit=") == true) {
                            t.l2Warn
                        } else {
                            t.terminalMuted
                        },
                    ),
                )
            }
            PolicyPicker(policyId, onPolicyChange)
        }
        if (!selected) {
            TextButton(enabled = !busy, onClick = onSelect) { Text("使用") }
        }
        TextButton(enabled = !busy, onClick = onDelete) {
            Text("删除", style = TextStyle(color = t.danger))
        }
    }
}

/** 单模型历史策略选择（紧凑下拉；写偏好即时生效，下次请求按新策略拼装）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PolicyPicker(currentId: String, onPolicyChange: (String) -> Unit) {
    val t = LocalConsoleTokens.current
    val ids = listOf(
        HistoryPolicyIds.dropOldest,
        HistoryPolicyIds.anchorRecent,
        HistoryPolicyIds.rollingSummary,
        HistoryPolicyIds.bare,
    )
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        Text(
            text = "历史策略：${HistoryPolicyIds.label(currentId)}",
            modifier = Modifier
                .menuAnchor()
                .padding(vertical = 2.dp),
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = Fsz.telemetrySm,
                color = t.terminalMuted,
            ),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (pid in ids) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = HistoryPolicyIds.label(pid),
                            style = TextStyle(
                                fontSize = Fsz.telemetrySm,
                                color = if (pid == HistoryPolicyIds.bare) t.danger else t.l1Info,
                            ),
                        )
                    },
                    onClick = {
                        expanded = false
                        onPolicyChange(pid)
                    },
                )
            }
        }
    }
}

/** 运行时标识 → 白话徽标（NPU / CPU / LiteRT-LM / 自动）。 */
private fun runtimeLabel(r: String): String = when (r) {
    "qairt" -> "NPU"
    "llamaCpp" -> "CPU"
    "litertlm" -> "LiteRT-LM"
    else -> "自动"
}

/** runtimeDetail 解析（Kotlin 侧格式：`runtime/计算单元[|unfit=原因]|sdk=版本`）。 */
private fun parseDetail(d: String): ParsedDetail? {
    if (d.isEmpty()) return null
    val parts = d.split('|')
    val head = parts.first().split('/')
    val unit = if (head.size > 1) head[1] else ""
    var unfit: String? = null
    var sdk = ""
    for (p in parts.drop(1)) {
        if (p.startsWith("unfit=")) unfit = p.substring(5) else if (p.startsWith("sdk=")) sdk = p.substring(4)
    }
    return ParsedDetail(head.first(), unit, unfit, sdk)
}

private data class ParsedDetail(val runtime: String, val unit: String, val unfit: String?, val sdk: String)

/** 实况档位白话（误判发现面）：直接回答「为什么跑 GPU」。 */
private fun liveLabel(ticket: SessionTicketUi?, m: InstalledModelUi): String? {
    ticket ?: return null
    if (!ticket.modelId.startsWith("${m.dirName}@") && ticket.modelId != m.dirName) {
        return null // 票据不属于本模型（当前装载的是别的模型）
    }
    val d = parseDetail(ticket.runtimeDetail) ?: return null
    val unit = if (d.unit.isEmpty()) "" else "${d.unit} 档"
    return if (d.unfit != null) {
        "实况：$unit（NPU 不适用已记录：${d.unfit}）"
    } else {
        "实况：$unit" +
            (if (d.sdk.isEmpty()) "" else " · geniex ${d.sdk}") +
            " · 状态 ${ticket.statusName}"
    }
}

private fun sizeLabel(bytes: Long): String =
    if (bytes >= (1L shl 30)) "%.1fGB".format(bytes.toDouble() / (1L shl 30))
    else "${bytes shr 20}MB"
