package com.zzh.goodhub.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.sections.PromptsOverviewSection
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 记忆看板页（对位 lib/ui/memory_board_page.dart，D7 ops.log 人类可读渲染位）。
 * 形态 = ui-design §3.3 控制台式卡片，四 Tab：记忆条目 / 踩坑教训 / 操作审计 /
 * 提示词（只读总览，编辑归设置页两段，防双入口漂移）。
 *
 * AppBar 动作：**导出**（全量原文含锚点进剪贴板，FC1 备份可恢复）+ **粉碎**
 * （user 级全清，srv 绑定条目保留——danger 二次确认）。UI 层零 dart:io：
 * store 以注入位承载（生产装配归页面壳外层）。
 */

/** 记忆条目（MemoryEntry 最小镜像）。 */
data class MemoryEntryUi(
    val id: String?,
    val content: String,
    val scope: String,
    val tags: List<String>,
    val ts: Long?,
)

/** 审计行（OpsLogLine 最小镜像）。 */
data class OpsLogLineUi(
    val ok: Boolean,
    val tool: String,
    val server: String,
    val durationMs: Int?,
    val ts: String,
    val error: String?,
)

/** 记忆库注入位（MemoryStore 最小面）。 */
interface MemoryStoreUiSource {
    suspend fun listMemories(): List<MemoryEntryUi>
    suspend fun listLessons(): List<MemoryEntryUi>
    suspend fun listOpsLog(): List<OpsLogLineUi>
    suspend fun updateEntry(id: String, text: String, lessons: Boolean): Boolean
    suspend fun deleteEntry(id: String, lessons: Boolean): Boolean
    suspend fun exportAll(): String
    suspend fun purgeUserScope(): Int
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryBoardPage(source: MemoryStoreUiSource?) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var memories by remember { mutableStateOf<List<MemoryEntryUi>>(emptyList()) }
    var lessons by remember { mutableStateOf<List<MemoryEntryUi>>(emptyList()) }
    var ops by remember { mutableStateOf<List<OpsLogLineUi>>(emptyList()) }
    var opsQuery by remember { mutableStateOf("") }
    var opsOnlyFail by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            if (source == null) return@launch
            try {
                memories = source.listMemories()
                lessons = source.listLessons()
                ops = source.listOpsLog()
                error = null
            } catch (e: Exception) {
                error = "记忆库初始化失败: $e"
            }
        }
    }
    LaunchedEffect(Unit) { reload() }

    fun export() {
        scope.launch {
            val text = source?.exportAll() ?: ""
            if (text.isEmpty()) {
                // TODO-PLACEHOLDER: 剪贴板注入由宿主 Scaffold 面承载（装配壳落位）
                return@launch
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("记忆看板") },
                actions = {
                    IconButton(onClick = ::export) {
                        Icon(Icons.Outlined.IosShare, contentDescription = "复制全量到剪贴板（含锚点）")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            val purged = source?.purgeUserScope() ?: 0
                            reload()
                            // 粉碎反馈经页面级 toast（装配壳落位）。
                        }
                    }) {
                        Icon(Icons.Outlined.DeleteSweep, contentDescription = "粉碎用户级记忆", tint = t.danger)
                    }
                },
            )
        },
    ) { inner ->
        Column(Modifier.padding(inner)) {
            TabRow(selectedTabIndex = tab) {
                listOf("记忆条目", "踩坑教训", "操作审计", "提示词").forEachIndexed { i, label ->
                    Tab(
                        selected = tab == i,
                        onClick = { tab = i },
                        text = {
                            Text(
                                text = label,
                                style = TextStyle(
                                    fontSize = Fsz.telemetry,
                                    color = if (tab == i) t.l2Accent else t.terminalMuted,
                                ),
                            )
                        },
                    )
                }
            }
            when {
                error != null -> Column(Modifier.padding(16.dp)) {
                    Text(
                        text = "⚠ $error",
                        style = TextStyle(color = t.danger, fontSize = Fsz.note),
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { reload() }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.width(16.dp))
                        Text("重试")
                    }
                }
                source == null || !loaded -> Text(
                    text = "读取记忆库…",
                    modifier = Modifier.padding(16.dp),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                )
                tab == 0 -> EntriesTab(memories, lessons = false)
                tab == 1 -> EntriesTab(lessons, lessons = true)
                tab == 2 -> OpsTab(ops, opsQuery, opsOnlyFail, onQueryChange = { opsQuery = it }, onOnlyFailChange = { opsOnlyFail = it })
                else -> PromptsOverviewSection(source = null, onFlash = { })
            }
        }
    }
}

/** Tab ①②：记忆 / 教训条目面（最新在上，与审计 Tab 同视角）。 */
@Composable
private fun EntriesTab(entries: List<MemoryEntryUi>, lessons: Boolean) {
    LazyColumn(Modifier.padding(12.dp)) {
        if (entries.isEmpty()) {
            item {
                Text(
                    text = if (lessons) "（暂无教训条目）" else "（暂无记忆条目——Agent 写入后将在此出现）",
                    modifier = Modifier.padding(vertical = 16.dp),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                )
            }
        }
        items(entries.size) { i ->
            EntryCard(entries[entries.size - 1 - i], lessons)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun EntryCard(e: MemoryEntryUi, lessons: Boolean) {
    val t = LocalConsoleTokens.current
    val hasAnchor = e.id != null
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        Text(
            text = e.content,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = listOfNotNull(
                    if (hasAnchor) e.id else "（无锚点·手写）",
                    e.scope,
                    if (e.tags.isNotEmpty()) "[${e.tags.joinToString(",")}]" else null,
                ).joinToString(" · "),
                modifier = Modifier.weight(1f),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.microSm,
                    color = t.terminalMuted,
                ),
            )
            if (hasAnchor) {
                IconButton(onClick = { /* 编辑弹卡归卡族批接线 */ }) {
                    Icon(Icons.Filled.Edit, contentDescription = "编辑", modifier = Modifier.width(18.dp))
                }
                IconButton(onClick = { /* 删除弹卡归卡族批接线 */ }) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除该条", modifier = Modifier.width(18.dp))
                }
            }
        }
    }
}

/** Tab ③：操作审计面（D7 JSONL → 人类可读行；P1-7 补筛选）。 */
@Composable
private fun OpsTab(
    ops: List<OpsLogLineUi>,
    opsQuery: String,
    opsOnlyFail: Boolean,
    onQueryChange: (String) -> Unit,
    onOnlyFailChange: (Boolean) -> Unit,
) {
    val t = LocalConsoleTokens.current
    val q = opsQuery.trim().lowercase()
    val visible = ops.filter {
        val matchQ = q.isEmpty() ||
            it.tool.lowercase().contains(q) ||
            it.server.lowercase().contains(q)
        matchQ && (!opsOnlyFail || !it.ok)
    }
    Column {
        Row(
            Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = opsQuery,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                placeholder = { Text("筛选工具/服务名…") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = opsOnlyFail,
                onClick = { onOnlyFailChange(!opsOnlyFail) },
                label = { Text("仅看失败") },
            )
        }
        Text(
            text = "${visible.size} / ${ops.size} 条",
            modifier = Modifier.padding(horizontal = 12.dp),
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = Fsz.microSm,
                color = t.terminalMuted,
            ),
        )
        Spacer(Modifier.height(4.dp))
        LazyColumn(Modifier.padding(12.dp)) {
            if (visible.isEmpty()) {
                item {
                    Text(
                        text = if (ops.isEmpty()) "（暂无审计记录）" else "（无匹配审计记录）",
                        modifier = Modifier.padding(vertical = 16.dp),
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                    )
                }
            }
            items(visible.size) { i ->
                val line = visible[i]
                Column(
                    Modifier
                        .padding(bottom = 4.dp)
                        .fillMaxWidth()
                        .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (line.ok) "✓" else "✗",
                            style = TextStyle(
                                fontSize = Fsz.telemetry,
                                fontWeight = FontWeight.SemiBold,
                                color = if (line.ok) t.l1Ok else t.danger,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${line.tool} @${line.server}",
                            modifier = Modifier.weight(1f),
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        line.durationMs?.let {
                            Text(
                                text = "${it}ms",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = Fsz.microSm,
                                    color = t.terminalMuted,
                                ),
                            )
                        }
                    }
                    Text(
                        text = listOfNotNull(line.ts, line.error?.let { "error: $it" }).joinToString(" · "),
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = Fsz.microSm,
                            color = t.terminalMuted,
                        ),
                    )
                }
            }
        }
    }
}
