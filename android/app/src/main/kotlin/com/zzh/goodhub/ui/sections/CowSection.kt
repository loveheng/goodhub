package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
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
 * 设置页 · Skill 覆写管理段（对位 lib/ui/sections/cow_section.dart，window-slim
 * P1-A）：覆写库读取、编辑保存、一键重置、新建表单与卡片渲染全部自持。
 *
 * 迁移语义原样保留（含测试锚点 Key）：
 * - 初始化失败置**面板级**错误态（Rose + 重试），不再打死整页；
 * - 覆写优先级最高（同步需 Server 连接，此处不建同步入口）；
 * - 正文空/超防呆上限在写盘前拒绝（保留用户原输入，仅弹提示）；
 * - P2-1：覆写文件损坏 → 备份路径明示，不再无声按空库。
 */

/** appScoped 覆写正文的防呆上限（无硬预算闸，防呆防手滑）。 */
const val COW_OVERRIDE_MAX_CHARS = 10000

/** 覆写库注入位（生产 = 注册中心 cowOverridesStore 对位；测试传假件）。 */
interface CowOverridesUiSource {
    suspend fun overrideNames(): List<String>
    suspend fun overriddenAt(name: String): String?
    suspend fun overrideOf(name: String): String?
    suspend fun setOverride(name: String, content: String)
    suspend fun reset(name: String)
    val corruptBackupPath: String?
}

@Composable
fun CowSection(
    source: CowOverridesUiSource?,
    onFlash: (String) -> Unit,
) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var editingName by remember { mutableStateOf<String?>(null) }
    var editCtrl by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newContent by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var resetTarget by remember { mutableStateOf<String?>(null) }

    // 覆写面板初始化（ux-hardening P0-3）：失败置面板级错误态（Rose + 重试），
    // 不再打死整页；成功即清错误。重试入口 = 本方法自身。
    fun bootstrap() {
        scope.launch {
            if (source == null) return@launch
            try {
                val names = source.overrideNames()
                val map = linkedMapOf<String, String?>()
                for (n in names) {
                    map[n] = source.overriddenAt(n)
                }
                entries = map
                creating = false
                editingName = null
                error = null
            } catch (e: Exception) {
                error = "覆写库读取失败：$e"
            } finally {
                loaded = true
            }
        }
    }
    LaunchedEffect(Unit) { bootstrap() }

    fun save(name: String, content: String) {
        val src = source ?: return
        val trimmed = content.trim()
        if (trimmed.isEmpty()) {
            onFlash("覆写正文不能为空")
            return
        }
        if (trimmed.length > COW_OVERRIDE_MAX_CHARS) {
            onFlash("覆写正文超防呆上限（$COW_OVERRIDE_MAX_CHARS 字符）")
            return
        }
        scope.launch {
            src.setOverride(name, trimmed)
            // 重载（复用 bootstrap 通道：成功即清错误）。
            try {
                val names = src.overrideNames()
                val map = linkedMapOf<String, String?>()
                for (n in names) map[n] = src.overriddenAt(n)
                entries = map
                creating = false
                editingName = null
                error = null
            } catch (e: Exception) {
                error = "覆写库读取失败：$e"
            } finally {
                loaded = true
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "Skill 覆写管理",
                    style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "覆写 ${entries.size} 项",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetrySm,
                        color = t.terminalMuted,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "官方模板（goodshare prompts）的本地覆写副本，优先级最高；" +
                    "官方模板大版本更新时，同步流会弹卡让你选重置或保留本地改法。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
            // P2-1：覆写文件损坏备份警示——备份保留 + 面板明示。
            val backupPath = source?.corruptBackupPath
            if (backupPath != null) {
                Column(Modifier.padding(top = 6.dp)) {
                    Text(
                        text = "⚠ 覆写文件损坏，已备份为 $backupPath；当前按空库显示，可手动找回备份。",
                        style = TextStyle(fontSize = Fsz.telemetry, color = t.danger),
                    )
                }
            }
            when {
                error != null -> PanelErrorRow(message = error ?: "", onRetry = { bootstrap() })
                source == null || !loaded -> Text(
                    text = "读取覆写库…",
                    modifier = Modifier.padding(8.dp),
                    // 静态文案不用动画：本地文件读是瞬时路径，控制台风格无 spin 语义。
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetry,
                    ),
                )
                else -> {
                    for (name in entries.keys) {
                        CowItem(
                            name = name,
                            at = entries[name],
                            editing = editingName == name,
                            editCtrl = editCtrl,
                            onEditCtrlChange = { editCtrl = it },
                            onEdit = {
                                editingName = name
                                editCtrl = ""
                                scope.launch { editCtrl = source.overrideOf(name) ?: "" }
                            },
                            onCancelEdit = { editingName = null },
                            onSave = { save(name, editCtrl) },
                            onReset = { resetTarget = name },
                        )
                    }
                    if (entries.isEmpty()) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(
                                text = "（暂无覆写——模板按 server 版生效）",
                                style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
                            )
                        }
                    }
                    if (creating) {
                        CowNewEditor(
                            newName = newName,
                            newContent = newContent,
                            onNameChange = { newName = it },
                            onContentChange = { newContent = it },
                            onCancel = { creating = false },
                            onCreate = {
                                val name = newName.trim()
                                if (name.isEmpty()) {
                                    onFlash("模板名不能为空")
                                    return@CowNewEditor
                                }
                                save(name, newContent)
                            },
                        )
                    }
                    if (!creating) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                            TextButton(onClick = { creating = true }) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.width(16.dp))
                                Text("新建覆写")
                            }
                        }
                    }
                }
            }
        }
    }

    // 重置确认弹卡（弃用本地覆写副本 → 回 server 版）。
    resetTarget?.let { name ->
        AlertDialog(
            onDismissRequest = { resetTarget = null },
            title = { Text("重置覆写") },
            text = { Text("弃用「$name」的本地覆写副本？下次模板同步将回 server 版。") },
            dismissButton = {
                TextButton(onClick = { resetTarget = null }) { Text("取消") }
            },
            confirmButton = {
                FilledTonalButton(onClick = {
                    resetTarget = null
                    scope.launch {
                        try {
                            source?.reset(name)
                            bootstrap()
                        } catch (e: Exception) {
                            onFlash("⚠ 重置失败：覆写未清除，请稍后重试")
                        }
                    }
                }) { Text("重置") }
            },
        )
    }
}

@Composable
private fun CowItem(
    name: String,
    at: String?,
    editing: Boolean,
    editCtrl: String,
    onEditCtrlChange: (String) -> Unit,
    onEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(t.codeBg, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        if (editing) {
            Text(
                text = name,
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            )
            Spacer(Modifier.height(6.dp))
            TextField(
                value = editCtrl,
                onValueChange = onEditCtrlChange,
                modifier = Modifier.fillMaxWidth(),
                minLines = 6,
                maxLines = 6,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                placeholder = { Text("覆写正文（markdown，与模板同构）") },
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                TextButton(onClick = onCancelEdit) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = onSave) { Text("保存") }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = name,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                    )
                    if (at != null) {
                        Text(
                            text = "覆写于 $at",
                            style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                        )
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "编辑", modifier = Modifier.width(18.dp))
                }
                IconButton(onClick = onReset) {
                    Icon(Icons.Filled.RestartAlt, contentDescription = "一键重置", modifier = Modifier.width(18.dp))
                }
            }
        }
    }
}

@Composable
private fun CowNewEditor(
    newName: String,
    newContent: String,
    onNameChange: (String) -> Unit,
    onContentChange: (String) -> Unit,
    onCancel: () -> Unit,
    onCreate: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(t.codeBg, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        TextField(
            value = newName,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            label = { Text("模板名（prompts/list 的 name）") },
        )
        Spacer(Modifier.height(6.dp))
        TextField(
            value = newContent,
            onValueChange = onContentChange,
            modifier = Modifier.fillMaxWidth(),
            minLines = 6,
            maxLines = 6,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            placeholder = { Text("覆写正文（markdown，与模板同构）") },
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
            TextButton(onClick = onCancel) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onCreate) { Text("创建") }
        }
    }
}
