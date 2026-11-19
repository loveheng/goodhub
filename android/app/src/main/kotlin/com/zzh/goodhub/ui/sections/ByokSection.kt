package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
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
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页 · 云端引擎（BYOK）段（对位 lib/ui/sections/byok_section.dart）：
 * store 读写、生效位、密钥安全存储编排、表单与卡片渲染全自持。
 *
 * 迁移语义原样保留：
 * - 装配语义：列表首位 profile 为生效云端引擎——首位即「生效中」，置顶动作
 *   即切换生效配置（不改装配线）；
 * - 密钥纪律：profile 明文不含密钥，密钥走安全存储；编辑留空 = 保持已存；
 * - save 自带孤儿密钥连带清理；失败置面板级错误态（P0-3）+ 重试。
 */

/** 云端协议（CloudProtocol 最小镜像）。 */
enum class CloudProtocolUi(val label: String) {
    openaiCompatible("OpenAI 兼容"),
    anthropic("Anthropic"),
}

/** 云端引擎配置（ByokProfile 最小镜像；明文不含密钥）。 */
data class ByokProfileUi(
    val id: String,
    val name: String,
    val protocol: CloudProtocolUi,
    val baseUrl: String,
    val model: String,
    val temperature: Double?,
)

/** BYOK store 注入位（ByokStore 最小面）。 */
interface ByokUiSource {
    suspend fun load(): List<ByokProfileUi>
    suspend fun setProfiles(profiles: List<ByokProfileUi>)
    suspend fun apiKey(profileId: String): String?
    suspend fun setApiKey(profileId: String, key: String)
    suspend fun preferredProfileId(): String?
    suspend fun setPreferredProfileId(id: String)
    suspend fun policyForModel(profileId: String): String
    suspend fun writePolicyForModel(profileId: String, policyId: String)
}

@Composable
fun ByokSection(source: ByokUiSource?, onFlash: (String) -> Unit) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<List<ByokProfileUi>>(emptyList()) }
    var hasKey by remember { mutableStateOf<Set<String>>(emptySet()) }
    var preferredId by remember { mutableStateOf<String?>(null) }
    var policyIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ByokProfileUi?>(null) }
    // 编辑/新建表单态（key 为空字符串 = 编辑时保持已存密钥）。
    var fName by remember { mutableStateOf("") }
    var fUrl by remember { mutableStateOf("") }
    var fModel by remember { mutableStateOf("") }
    var fTemp by remember { mutableStateOf("") }
    var fKey by remember { mutableStateOf("") }
    var fProto by remember { mutableStateOf(CloudProtocolUi.openaiCompatible) }

    fun reload() {
        scope.launch {
            val src = source ?: return@launch
            try {
                val ps = src.load()
                val withKey = mutableSetOf<String>()
                val policies = mutableMapOf<String, String>()
                for (p in ps) {
                    if (src.apiKey(p.id) != null) withKey.add(p.id)
                    policies[p.id] = src.policyForModel(p.id)
                }
                profiles = ps
                hasKey = withKey
                policyIds = policies
                preferredId = src.preferredProfileId() ?: ps.firstOrNull()?.id
                creating = false
                editingId = null
                error = null
            } catch (e: Exception) {
                error = "模型配置读取失败：$e"
            }
        }
    }
    LaunchedEffect(Unit) { reload() }

    fun collectForm(id: String): ByokProfileUi? {
        val name = fName.trim()
        val url = fUrl.trim()
        val model = fModel.trim()
        if (name.isEmpty() || url.isEmpty() || model.isEmpty()) {
            onFlash("显示名 / Base URL / 模型 ID 均必填")
            return null
        }
        var temp: Double? = null
        if (fTemp.trim().isNotEmpty()) {
            temp = fTemp.trim().toDoubleOrNull()
            if (temp == null) {
                onFlash("Temperature 须为数字（如 0.2）")
                return null
            }
        }
        return ByokProfileUi(id, name, fProto, url, model, temp)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    // P1-7：标题去首字母缩略语——BYOK 对普通用户是黑话。
                    text = "云端引擎（自带 API Key）",
                    style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "配置 ${profiles.size} 项",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetrySm,
                        color = t.terminalMuted,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "用你自己的 API Key 接入云端模型（OpenAI 兼容 / Anthropic）。" +
                    "标注「生效中」的是当前实际使用的模型，可点「设为生效引擎」切换。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
            Spacer(Modifier.height(8.dp))
            error?.let {
                PanelErrorRow(message = it, onRetry = { reload() })
            } ?: run {
                for (p in profiles) {
                    val active = preferredId == p.id
                    Column(
                        Modifier
                            .padding(vertical = 4.dp)
                            .fillMaxWidth()
                            .border(
                                BorderStroke(if (active) 1.2.dp else 1.dp, if (active) t.l1Ok else t.hairline),
                                RoundedCornerShape(t.cardRadius.dp),
                            )
                            .padding(8.dp),
                    ) {
                        if (editingId == p.id) {
                            ByokEditor(
                                isEdit = true,
                                fName = fName,
                                fUrl = fUrl,
                                fModel = fModel,
                                fTemp = fTemp,
                                fKey = fKey,
                                fProto = fProto,
                                onName = { fName = it },
                                onUrl = { fUrl = it },
                                onModel = { fModel = it },
                                onTemp = { fTemp = it },
                                onKey = { fKey = it },
                                onProto = { fProto = it },
                                onCancel = { editingId = null },
                                onSave = {
                                    val profile = collectForm(p.id) ?: return@ByokEditor
                                    scope.launch {
                                        source?.setProfiles(profiles.map { if (it.id == p.id) profile else it })
                                        if (fKey.trim().isNotEmpty()) source?.setApiKey(p.id, fKey.trim())
                                        reload()
                                        onFlash("✓ 已更新 ${profile.name}")
                                    }
                                },
                            )
                        } else {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = p.name,
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (active) {
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = "生效中",
                                                style = TextStyle(fontSize = Fsz.microSm, color = t.l1Ok, fontWeight = FontWeight.SemiBold),
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${p.protocol.label} · ${p.model}\n${p.baseUrl}" +
                                            (if (hasKey.contains(p.id)) " · 已存密钥" else " · ⚠ 未存密钥"),
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = Fsz.micro,
                                            color = t.terminalMuted,
                                        ),
                                    )
                                    // 单 profile 历史策略选择（策略挂模型本身；云端默认档 ① 整体跳过裁剪）。
                                    val pid = policyIds[p.id] ?: HistoryPolicyIds.dropOldest
                                    Text(
                                        text = "历史策略：${HistoryPolicyIds.label(pid)}",
                                        style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                                    )
                                }
                                if (!active) {
                                    IconButton(onClick = {
                                        // 置顶 + 写生效位：装配以 preferred 为准（未选才回退首位）。
                                        scope.launch {
                                            source?.setProfiles(listOf(p) + profiles.filter { it.id != p.id })
                                            source?.setPreferredProfileId(p.id)
                                            reload()
                                            onFlash("✓ 已切换生效引擎：${p.name}")
                                        }
                                    }) {
                                        Icon(Icons.Outlined.VerticalAlignTop, contentDescription = "设为生效引擎", modifier = Modifier.width(18.dp))
                                    }
                                }
                                IconButton(onClick = {
                                    editingId = p.id
                                    fName = p.name
                                    fProto = p.protocol
                                    fUrl = p.baseUrl
                                    fModel = p.model
                                    fTemp = p.temperature?.toString() ?: ""
                                    fKey = ""
                                }) {
                                    Icon(Icons.Filled.Edit, contentDescription = "编辑", modifier = Modifier.width(18.dp))
                                }
                                IconButton(onClick = { deleteTarget = p }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "删除", modifier = Modifier.width(18.dp))
                                }
                            }
                        }
                    }
                }
                if (profiles.isEmpty()) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(
                            text = "（暂无模型配置——未接入云端模型，仅端侧路径）",
                            style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                        )
                    }
                }
                if (creating) {
                    ByokEditor(
                        isEdit = false,
                        fName = fName,
                        fUrl = fUrl,
                        fModel = fModel,
                        fTemp = fTemp,
                        fKey = fKey,
                        fProto = fProto,
                        onName = { fName = it },
                        onUrl = { fUrl = it },
                        onModel = { fModel = it },
                        onTemp = { fTemp = it },
                        onKey = { fKey = it },
                        onProto = { fProto = it },
                        onCancel = { creating = false },
                        onSave = {
                            val key = fKey.trim()
                            if (key.isEmpty()) {
                                onFlash("API Key 必填（走安全存储，不落明文）")
                                return@ByokEditor
                            }
                            val id = "byok_${System.currentTimeMillis()}"
                            val profile = collectForm(id) ?: return@ByokEditor
                            scope.launch {
                                source?.setProfiles(profiles + profile)
                                source?.setApiKey(id, key)
                                reload()
                                onFlash("✓ 已添加 ${profile.name}")
                            }
                        },
                    )
                }
                if (!creating) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                        TextButton(onClick = { creating = true }) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.width(16.dp))
                            Text("添加模型")
                        }
                    }
                }
            }
        }
    }

    // 删除确认弹卡（save 自带孤儿密钥连带清理）。
    deleteTarget?.let { p ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除模型配置") },
            text = { Text("删除「${p.name}」（${p.model}）？其已存密钥将一并清除。") },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        runCatching { source?.setProfiles(profiles.filter { it.id != p.id }) }
                            .onSuccess {
                                reload()
                                onFlash("✓ 已删除 ${p.name}")
                            }
                            .onFailure { onFlash("⚠ 删除失败：配置或密钥清除未完成，请稍后重试") }
                    }
                }) { Text("删除") }
            },
        )
    }
}

/** 新增/编辑共用表单；编辑模式密钥留空 = 保持已存密钥。 */
@Composable
private fun ByokEditor(
    isEdit: Boolean,
    fName: String,
    fUrl: String,
    fModel: String,
    fTemp: String,
    fKey: String,
    fProto: CloudProtocolUi,
    onName: (String) -> Unit,
    onUrl: (String) -> Unit,
    onModel: (String) -> Unit,
    onTemp: (String) -> Unit,
    onKey: (String) -> Unit,
    onProto: (CloudProtocolUi) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        TextField(
            value = fName,
            onValueChange = onName,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("显示名") },
        )
        Spacer(Modifier.height(6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            CloudProtocolUi.entries.forEach { proto ->
                SegmentedButton(
                    selected = fProto == proto,
                    onClick = { onProto(proto) },
                    shape = androidx.compose.material3.SegmentedButtonDefaults.itemShape(
                        index = proto.ordinal,
                        count = CloudProtocolUi.entries.size,
                    ),
                ) {
                    Text(proto.label)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        TextField(
            value = fUrl,
            onValueChange = onUrl,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("Base URL") },
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            value = fModel,
            onValueChange = onModel,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("模型 ID（如 deepseek-chat / claude-sonnet-4-5）") },
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            value = fTemp,
            onValueChange = onTemp,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("Temperature（可空）") },
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            value = fKey,
            onValueChange = onKey,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text(if (isEdit) "API Key（留空 = 保持已存密钥）" else "API Key") },
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
            TextButton(onClick = onCancel) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onSave) { Text(if (isEdit) "保存" else "创建") }
        }
    }
}
