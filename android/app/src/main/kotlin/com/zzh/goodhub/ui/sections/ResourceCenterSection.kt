package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页/资源中心 · 资源中心段（对位 lib/ui/sections/resource_center_section.dart，
 * 本地文件资产面）。
 *
 * 职责：消费 ResourceStore 快照（清单 + 占用 RC5）、导入（text-only/10MB 拒收
 * 文案由内核透出）、改名、删除、外部打开（RC6 唯一临时副本 → 系统应用零内建
 * 查看器）；初始化失败置**面板级**错误态（Rose + 重试）不打死整页。
 *
 * 依赖面（store/picker/externalOpener）以注入位承载（生产装配归页面壳 #7）。
 */

/** 资源条目（ResourceEntry 最小镜像）。 */
data class ResourceEntryUi(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val headPreview: String,
)

/** 资源库注入位（ResourceStore 最小面）。 */
interface ResourceStoreUiSource {
    suspend fun load()
    suspend fun import(path: String): Pair<ResourceEntryUi, Boolean> // entry to reused
    suspend fun rename(id: String, newName: String)
    suspend fun delete(id: String)
    suspend fun prepareExternalOpen(id: String, cachePath: String): String
    suspend fun reconcileOrphans(cachePath: String): Int
    val entries: List<ResourceEntryUi>
}

/** 字节量展示（RC5 占用 / 条目副标题共用）。 */
fun fmtBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return "%.1f KB".format(bytes / 1024.0)
    return "%.1f MB".format(bytes / 1024.0 / 1024.0)
}

@Composable
fun ResourceCenterSection(
    source: ResourceStoreUiSource?,
    filePicker: suspend () -> String?,
    externalOpener: suspend (String) -> Unit,
    onFlash: (String) -> Unit,
) {
    val t = LocalConsoleTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<ResourceEntryUi>>(emptyList()) }
    var reconcileRemoved by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ResourceEntryUi?>(null) }
    var deleteTarget by remember { mutableStateOf<ResourceEntryUi?>(null) }
    var renameText by remember { mutableStateOf("") }

    fun bootstrap() {
        scope.launch {
            if (source == null) return@launch
            try {
                source.load()
                entries = source.entries
                error = null
                // 孤儿对账（启动/进入段触发，后台不阻断渲染）。
                val removed = runCatching { source.reconcileOrphans("") }.getOrDefault(0)
                if (removed > 0) {
                    reconcileRemoved = removed
                    source.load()
                    entries = source.entries
                }
            } catch (e: Exception) {
                error = "资源库读取失败: $e"
            }
        }
    }
    LaunchedEffect(Unit) { bootstrap() }

    fun importFile() {
        if (busy || source == null) return
        busy = true
        scope.launch {
            try {
                val path = filePicker()
                if (path == null) return@launch // 用户取消
                val (entry, reused) = source.import(path)
                source.load()
                entries = source.entries
                // 复用命中 = 该内容已在册（改名产生的「同名不同内容」不在此列）。
                onFlash(
                    if (reused) "✓ 内容已在资源中心：《${entry.name}》"
                    else "✓ 已导入：${entry.name}"
                )
            } catch (e: Exception) {
                onFlash("⚠ 导入失败：${e.message}")
            } finally {
                busy = false
            }
        }
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("资源中心", style = TextStyle(fontSize = Fsz.listPrimary))
            Spacer(Modifier.weight(1f))
            Text(
                text = "${entries.size} 项 · 已占用 ${fmtBytes(entries.sumOf { it.sizeBytes })}",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetry,
                    color = t.terminalMuted,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 图标分化（挂载点复盘 #12）：语义 = 上传入库，非 composer「+」。
            IconButton(enabled = !busy, onClick = ::importFile) {
                Icon(Icons.Filled.UploadFile, contentDescription = "导入文本文件", modifier = Modifier.padding(0.dp))
            }
        }
        if (reconcileRemoved > 0) {
            Text(
                text = "已清理 $reconcileRemoved 个失效临时/孤儿文件",
                modifier = Modifier.padding(bottom = 2.dp),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetry,
                    color = t.terminalMuted,
                ),
            )
        }
        error?.let {
            PanelErrorRow(message = it, onRetry = { bootstrap() })
        }
        if (source != null && entries.isEmpty() && error == null) {
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(
                    text = "暂无资源。点本行上方「资源中心」行尾的导入图标导入文本文件（txt/md/json/csv 等，≤10MB）。",
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                )
            }
        }
        for (e in entries) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(text = e.name, style = TextStyle(fontSize = Fsz.body))
                    Text(
                        text = "${fmtBytes(e.sizeBytes)} · ${e.headPreview}",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = Fsz.telemetry,
                            color = t.terminalMuted,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = {
                    // RC6：prepareExternalOpen 唯一临时副本 → 系统应用打开。
                    scope.launch {
                        try {
                            val path = source?.prepareExternalOpen(e.id, "") ?: return@launch
                            externalOpener(path)
                            onFlash("✓ 已唤起系统应用打开：${e.name}")
                        } catch (ex: Exception) {
                            onFlash("⚠ 打开失败：${ex.message}")
                        }
                    }
                }) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = "用系统应用打开", modifier = Modifier.padding(0.dp))
                }
                IconButton(onClick = {
                    renameText = e.name
                    renameTarget = e
                }) {
                    Icon(Icons.Filled.Edit, contentDescription = "重命名", modifier = Modifier.padding(0.dp))
                }
                IconButton(onClick = { deleteTarget = e }) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除", tint = t.danger, modifier = Modifier.padding(0.dp))
                }
            }
        }
    }

    // 重命名弹卡。
    renameTarget?.let { e ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名资源") },
            text = {
                TextField(value = renameText, onValueChange = { renameText = it })
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = e
                    val newName = renameText
                    renameTarget = null
                    scope.launch {
                        try {
                            source?.rename(target.id, newName)
                            source?.load()
                            entries = source?.entries ?: entries
                            onFlash("✓ 已重命名")
                        } catch (ex: Exception) {
                            onFlash("⚠ 重命名失败：${ex.message}")
                        }
                    }
                }) { Text("确定") }
            },
        )
    }

    // 删除确认弹卡（会话内已注入的附件引用将失效）。
    deleteTarget?.let { e ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除资源") },
            text = { Text("确定删除「${e.name}」？会话内已注入的附件引用将失效。") },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        try {
                            source?.delete(e.id)
                            source?.load()
                            entries = source?.entries ?: entries
                            onFlash("✓ 已删除：${e.name}")
                        } catch (ex: Exception) {
                            onFlash("⚠ 删除失败：${ex.message}")
                        }
                    }
                }) { Text("删除") }
            },
        )
    }
}
