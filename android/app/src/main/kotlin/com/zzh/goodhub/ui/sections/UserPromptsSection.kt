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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页 · 全局 Prompt 管理段（对位 lib/ui/sections/user_prompts_section.dart，
 * prompt-mgmt §3.3/§8.2.4）：user 来源全局 prompt 的编辑/持久化入口——
 * 注册名 `user/<name>`，常驻注入系统提示，对新会话生效。
 *
 * 纪律（口径 SSOT：docs/design/prompt-mgmt.md）：
 * - **Token 水位单源**（§8.2.4）：实时 `N/预算 Tokens` 字符级粗估（与注册闸
 *   同源），超限实时变红 + 禁用保存，拦截时严禁清空输入框；
 * - **存盘边界清洗**（§8.2.5）：伪造系统边界标记落盘前转义/剥除，清洗计数
 *   经 toast 可见通告；
 * - **fail-closed 容灾**（§8.2.3）：存储损坏不打死面板——备份警示 + 按空表
 *   显示（对齐 cow_section P2-1 口径）；
 * - 面板级错误态（Rose + 重试）。
 */

/** 全局 Prompt 条目（UserGlobalPrompt 最小镜像）。 */
data class UserPromptUi(
    val name: String,
    val description: String,
    val content: String,
    val updatedAt: String,
)

/** 全局 Prompt 库注入位（UserGlobalPromptsStore 最小面）。 */
interface UserPromptsUiSource {
    suspend fun load(): List<UserPromptUi>
    /** 存盘（含边界清洗），返回清洗计数。 */
    suspend fun save(name: String, content: String, description: String?): Int
    suspend fun delete(name: String)
    val corruptBackupPath: String?
}

/** 常驻预算（与 Dart kGlobalSkillBudgetTokens 同值）。 */
const val GLOBAL_SKILL_BUDGET_TOKENS = 3000

/** 字符级粗估（与 core/tokens.dart 同口径：CJK 按字、其余按 4 字符 1 token）。 */
fun estimateTokens(text: String): Int {
    var cjk = 0
    var other = 0
    for (c in text) {
        if (c.code > 0x2E80) cjk++ else other++
    }
    return cjk + other / 4
}

/** 名称校验（返回 null = 合法，否则为错误文案；与 validateUserPromptName 同口径）。 */
fun validateUserPromptName(name: String): String? = when {
    name.isEmpty() -> "名称不能为空"
    !name.matches(Regex("[a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+")) -> "名称仅允许字母/数字/下划线/连字符/中文"
    else -> null
}

@Composable
fun UserPromptsSection(source: UserPromptsUiSource?, onFlash: (String) -> Unit) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<UserPromptUi>>(emptyList()) }
    var editingName by remember { mutableStateOf<String?>(null) }
    var editCtrl by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newDesc by remember { mutableStateOf("") }
    var newContent by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<UserPromptUi?>(null) }

    fun bootstrap() {
        scope.launch {
            if (source == null) return@launch
            try {
                entries = source.load()
                creating = false
                editingName = null
                error = null
            } catch (e: Exception) {
                error = "全局 Prompt 库读取失败：$e"
            } finally {
                loaded = true
            }
        }
    }
    LaunchedEffect(Unit) { bootstrap() }

    fun reloadAndClear() {
        scope.launch {
            if (source == null) return@launch
            try {
                entries = source.load()
                creating = false
                editingName = null
                error = null
            } catch (e: Exception) {
                error = "全局 Prompt 库读取失败：$e"
            } finally {
                loaded = true
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "全局 Prompt 管理",
                    style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "user/ ${entries.size} 项",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetrySm,
                        color = t.terminalMuted,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "用户自定义全局 prompt（注册名 user/<名称>），常驻注入系统提示，" +
                    "受 $GLOBAL_SKILL_BUDGET_TOKENS Tokens 常驻预算约束；新建/修改后对新会话生效。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
            // §8.2.3：存储损坏备份警示——不静默按空库，用户可手动找回。
            val backupPath = source?.corruptBackupPath
            if (backupPath != null) {
                Column(Modifier.padding(top = 6.dp)) {
                    Text(
                        text = "⚠ 配置文件损坏，已隔离备份为 $backupPath；" +
                            "当前按空表显示，可手动找回备份或重建。",
                        style = TextStyle(fontSize = Fsz.telemetry, color = t.danger),
                    )
                }
            }
            when {
                error != null -> PanelErrorRow(message = error ?: "", onRetry = { bootstrap() })
                source == null || !loaded -> Text(
                    text = "读取全局 Prompt 库…",
                    modifier = Modifier.padding(8.dp),
                    // 静态文案不用 spinner（对齐 cow_section：本地读为瞬时路径）。
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                )
                else -> {
                    for (e in entries) {
                        UserPromptItem(
                            e = e,
                            editing = editingName == e.name,
                            editCtrl = editCtrl,
                            onEditCtrlChange = { editCtrl = it },
                            onEdit = {
                                editingName = e.name
                                editCtrl = e.content
                            },
                            onCancelEdit = { editingName = null },
                            onSave = {
                                val content = editCtrl
                                if (content.trim().isEmpty()) {
                                    onFlash("Prompt 正文不能为空")
                                    return@UserPromptItem
                                }
                                scope.launch {
                                    try {
                                        val sanitized = source.save(e.name, content, e.description)
                                        reloadAndClear()
                                        onFlash(
                                            if (sanitized > 0) "✓ 已保存 user/${e.name}（已清洗 $sanitized 处伪造边界标记）"
                                            else "✓ 已保存 user/${e.name}"
                                        )
                                    } catch (ex: Exception) {
                                        onFlash("保存失败：${ex.message}")
                                    }
                                }
                            },
                            onDelete = { deleteTarget = e },
                        )
                    }
                    if (entries.isEmpty()) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(
                                text = "（暂无用户全局 prompt——系统提示仅含内置指令）",
                                style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                            )
                        }
                    }
                    if (creating) {
                        UserPromptNewEditor(
                            newName = newName,
                            newDesc = newDesc,
                            newContent = newContent,
                            onNameChange = { newName = it },
                            onDescChange = { newDesc = it },
                            onContentChange = { newContent = it },
                            onCancel = { creating = false },
                            onCreate = {
                                val name = newName.trim()
                                val invalid = validateUserPromptName(name)
                                if (invalid != null) {
                                    onFlash(invalid)
                                    return@UserPromptNewEditor
                                }
                                if (newContent.trim().isEmpty()) {
                                    onFlash("Prompt 正文不能为空")
                                    return@UserPromptNewEditor
                                }
                                // §8.2.4：超限禁用保存已由按钮承担；此处双闸防竞态。
                                if (estimateTokens(newContent.trim()) > GLOBAL_SKILL_BUDGET_TOKENS) {
                                    onFlash("Prompt 正文超过常驻预算（约 $GLOBAL_SKILL_BUDGET_TOKENS tokens），请精简后再保存")
                                    return@UserPromptNewEditor
                                }
                                scope.launch {
                                    try {
                                        val sanitized = source.save(name, newContent, newDesc)
                                        newName = ""
                                        newDesc = ""
                                        newContent = ""
                                        reloadAndClear()
                                        onFlash(
                                            if (sanitized > 0) "✓ 已创建 user/$name（已清洗 $sanitized 处伪造边界标记）"
                                            else "✓ 已创建 user/$name"
                                        )
                                    } catch (ex: Exception) {
                                        onFlash("创建失败：${ex.message}")
                                    }
                                }
                            },
                        )
                    }
                    if (!creating) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                            TextButton(onClick = { creating = true }) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.width(16.dp))
                                Text("新建全局 Prompt")
                            }
                        }
                    }
                }
            }
        }
    }

    // 删除确认弹卡。
    deleteTarget?.let { e ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除全局 Prompt") },
            text = { Text("删除「user/${e.name}」？下一会话起不再注入系统提示。") },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
            confirmButton = {
                FilledTonalButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        try {
                            source?.delete(e.name)
                            reloadAndClear()
                            onFlash("✓ 已删除 user/${e.name}")
                        } catch (ex: Exception) {
                            onFlash("⚠ 删除失败：保存未落盘，请稍后重试")
                        }
                    }
                }) { Text("删除") }
            },
        )
    }
}

/** 水位计（§8.2.4）：超预算变红，正常遥测灰。 */
@Composable
private fun WaterLevel(content: String) {
    val t = LocalConsoleTokens.current
    val tokens = estimateTokens(content)
    Text(
        text = "$tokens/$GLOBAL_SKILL_BUDGET_TOKENS Tokens",
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = Fsz.telemetrySm,
            color = if (tokens > GLOBAL_SKILL_BUDGET_TOKENS) t.danger else t.terminalMuted,
        ),
    )
}

@Composable
private fun UserPromptItem(
    e: UserPromptUi,
    editing: Boolean,
    editCtrl: String,
    onEditCtrlChange: (String) -> Unit,
    onEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        if (editing) {
            Text(
                text = "user/${e.name}",
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            )
            Spacer(Modifier.height(6.dp))
            TextField(
                value = editCtrl,
                onValueChange = onEditCtrlChange, // 水位计实时刷新
                modifier = Modifier.fillMaxWidth(),
                minLines = 6,
                maxLines = 6,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                placeholder = { Text("全局 prompt 正文（将常驻注入系统提示）") },
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                WaterLevel(editCtrl)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCancelEdit) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                // §8.2.4：超预算禁用保存（输入框内容保留，禁清空）。
                val over = estimateTokens(editCtrl.trim()) > GLOBAL_SKILL_BUDGET_TOKENS
                FilledTonalButton(enabled = !over, onClick = onSave) { Text("保存") }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "user/${e.name}",
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                    )
                    Text(
                        text = e.description.ifEmpty { "（无描述）" },
                        style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
                    )
                    Text(
                        text = "${estimateTokens(e.content)}/$GLOBAL_SKILL_BUDGET_TOKENS Tokens" +
                            " · 更新于 ${e.updatedAt}",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = Fsz.micro,
                            color = t.terminalMuted,
                        ),
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "编辑", modifier = Modifier.width(18.dp))
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除", modifier = Modifier.width(18.dp))
                }
            }
        }
    }
}

@Composable
private fun UserPromptNewEditor(
    newName: String,
    newDesc: String,
    newContent: String,
    onNameChange: (String) -> Unit,
    onDescChange: (String) -> Unit,
    onContentChange: (String) -> Unit,
    onCancel: () -> Unit,
    onCreate: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    val nameInvalid = newName.trim().isNotEmpty() && validateUserPromptName(newName) != null
    val overBudget = estimateTokens(newContent.trim()) > GLOBAL_SKILL_BUDGET_TOKENS
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        TextField(
            value = newName,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("名称（注册名 user/<名称>）") },
            supportingText = {
                if (nameInvalid) Text(validateUserPromptName(newName) ?: "")
            },
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            value = newDesc,
            onValueChange = onDescChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("一句话描述（可选）") },
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            value = newContent,
            onValueChange = onContentChange, // 水位计实时刷新
            modifier = Modifier.fillMaxWidth(),
            minLines = 6,
            maxLines = 6,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            placeholder = { Text("全局 prompt 正文（将常驻注入系统提示）") },
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            WaterLevel(newContent)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onCancel) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            // §8.2.4：超预算/名称非法禁用保存（输入保留，禁清空）。
            FilledTonalButton(enabled = !nameInvalid && !overBudget, onClick = onCreate) {
                Text("创建")
            }
        }
    }
}
