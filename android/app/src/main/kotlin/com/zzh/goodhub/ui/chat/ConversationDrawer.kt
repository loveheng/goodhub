package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 会话侧边栏（对位 lib/ui/components/conversation_drawer.dart，D13 步 4）：
 * 会话历史列表 + 标题搜索 + 重命名 + 删除 + 全局入口横排工具带（设置/资源中心/
 * 任务对账/记忆库，2026-10-19 起为底部横排——竖排 ListTile 改横排，空间让位
 * 会话列表）。交互经回调回页面（运行守卫/删除确认对话框/导航编排留窗口）；
 * 搜索词与重命名对话框为本地 UI 态。
 *
 * ux-hardening P1-5：补重命名 + 搜索 + 列表元信息（时间 · 条数）。
 */

/** 会话元信息（ConversationMeta 最小镜像；updatedAt = epoch 毫秒）。 */
data class ConversationMetaUi(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int = 0,
)

/** epoch 毫秒 → 人话时间（今天 HH:mm，否则 M/d HH:mm）。 */
fun fmtTime(epochMs: Long): String {
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = epochMs }
    val now = java.util.Calendar.getInstance()
    val sameDay = cal.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
        cal.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    val hh = "%02d".format(cal.get(java.util.Calendar.HOUR_OF_DAY))
    val mm = "%02d".format(cal.get(java.util.Calendar.MINUTE))
    return if (sameDay) "$hh:$mm" else "${cal.get(java.util.Calendar.MONTH) + 1}/${cal.get(java.util.Calendar.DAY_OF_MONTH)} $hh:$mm"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationDrawer(
    conversations: List<ConversationMetaUi>,
    currentId: String?,
    onNew: () -> Unit,
    onLoad: (ConversationMetaUi) -> Unit,
    onDelete: (ConversationMetaUi) -> Unit,
    onRename: (ConversationMetaUi, String) -> Unit,
    onOpenPage: (ChatUtilityPage) -> Unit,
) {
    val t = LocalConsoleTokens.current
    var query by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<ConversationMetaUi?>(null) }

    // 标题子串匹配（大小写不敏感；本地过滤，会话量小无需后端检索）。
    val visible = conversations.filter {
        query.isBlank() || it.title.lowercase().contains(query.trim().lowercase())
    }

    // 抽屉窗格已 insets 清零铺满全屏——内容自垫状态栏/导航栏（e2e 口径）。
    // fillMaxHeight 稳定高度：空态/搜索无匹配时结构不变，底部工具带恒贴底，
    // 不随会话条数伸缩（用户反馈 2026-12-17：高度随内容变化有不稳定感）。
    Column(
        Modifier
            .fillMaxHeight()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        ) {
            Text(
                text = "会话",
                style = TextStyle(fontSize = Fsz.body, fontWeight = FontWeight.SemiBold, color = t.terminalMuted),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onNew) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("新会话")
            }
        }
        // P1-5：标题搜索（本地过滤；清空钮仅在 query 非空时出现）。
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).fillMaxWidth(),
            textStyle = TextStyle(fontSize = Fsz.note),
            placeholder = { Text("搜索会话标题…", fontSize = Fsz.note) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Filled.Close, contentDescription = "清空搜索", modifier = Modifier.size(16.dp))
                    }
                }
            },
            singleLine = true,
            colors = TextFieldDefaults.colors(),
        )
        Divider()
        if (visible.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = if (conversations.isEmpty()) {
                        "暂无历史会话\n（首次发送任务后自动保存）"
                    } else {
                        "无匹配「$query」的会话"
                    },
                    textAlign = TextAlign.Center,
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(visible.size, key = { visible[it].id }) { i ->
                    val meta = visible[i]
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            // 删除改长按（盘点 2026-11-06 #9）：trailing 双图标紧贴，
                            // 单手误触删除概率高——长按 + 确认卡双闸。
                            .combinedClickable(
                                onClick = { onLoad(meta) },
                                onLongClick = { onDelete(meta) },
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            tint = t.terminalMuted,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = meta.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = Fsz.body,
                                    fontWeight = if (meta.id == currentId) FontWeight.Bold else FontWeight.Normal,
                                ),
                            )
                            // P1-5：元信息 = 更新时间 · 消息条数（0 条旧数据只显时间）。
                            Text(
                                text = if (meta.messageCount > 0) {
                                    "${fmtTime(meta.updatedAt)} · ${meta.messageCount} 条"
                                } else {
                                    fmtTime(meta.updatedAt)
                                },
                                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                            )
                        }
                        IconButton(onClick = { renameTarget = meta }) {
                            Icon(
                                Icons.Filled.Edit,
                                contentDescription = "重命名",
                                tint = t.terminalMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
        Divider()
        // 全局入口横排工具带（2026-10-19 用户拍板）：抽屉主任务 = 会话切换（一级），
        // 全局入口为二级；图标 + 文字标签双通道（§6），tokens 灰阶弱化（§4.7）。
        // 导航编排（关抽屉 → push 目标页）由回调侧承载。
        Row(Modifier.padding(vertical = 8.dp)) {
            DrawerUtilityItem(Icons.Outlined.Settings, "设置") { onOpenPage(ChatUtilityPage.SETTINGS) }
            DrawerUtilityItem(Icons.Outlined.FolderOpen, "资源中心") { onOpenPage(ChatUtilityPage.RESOURCE_CENTER) }
            DrawerUtilityItem(Icons.Outlined.FactCheck, "任务对账") { onOpenPage(ChatUtilityPage.TASK_LEDGER) }
            DrawerUtilityItem(Icons.Outlined.Inventory2, "记忆库") { onOpenPage(ChatUtilityPage.MEMORY_BOARD) }
        }
    }

    // 重命名对话框（空标题禁存；trim 后与原标题同则不提交）。
    renameTarget?.let { meta ->
        var renameText by remember(meta.id) { mutableStateOf(meta.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名会话") },
            text = {
                TextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("会话标题") },
                    colors = TextFieldDefaults.colors(),
                )
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
            confirmButton = {
                val next = renameText.trim()
                Button(
                    enabled = next.isNotEmpty() && next != meta.title,
                    onClick = {
                        renameTarget = null
                        onRename(meta, next)
                    },
                ) { Text("保存") }
            },
        )
    }
}

/** 抽屉全局入口目标（导航编排由壳承载：关抽屉 → push 目标页）。 */
enum class ChatUtilityPage { SETTINGS, RESOURCE_CENTER, TASK_LEDGER, MEMORY_BOARD }

/** 抽屉底部全局入口横排项：图标 + 小字标签双通道（§6）+ ≥44dp 热区（§4.4）。
 * `weight(1f)` 四等分抽屉宽；标签 10.5sp micro 遥测轨。 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.DrawerUtilityItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onTap: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .weight(1f)
            .clickable(onClick = onTap)
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .background(
                color = androidx.compose.ui.graphics.Color.Transparent,
                shape = RoundedCornerShape(t.cardRadius.dp),
            ),
    ) {
        Icon(icon, contentDescription = null, tint = t.terminalMuted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = Fsz.microSm, color = t.terminalMuted),
        )
    }
}
