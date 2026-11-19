package com.zzh.goodhub.ui.shell

import androidx.compose.foundation.clickable
import com.zzh.goodhub.ui.chat.ChatPageUiSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 装配壳（对位 Dart 导航形态：单页 ChatPage 主导 + Navigator.push 页面栈 +
 * ConversationDrawer 四入口，设计稿 §5 导航形态）。
 *
 * ChatPage 原生对位归 P5——主页当前为占位区（聊天仍走 Flutter 宿主）；
 * 页面栈 = 状态栈推进（无命名路由，对齐 Dart Navigator.push 形态），各页面
 * 数据源注入位由装配面后接（现为 null 降级态，页面自持空/错态）。
 *
 * 会话列表（ConversationDrawer 上半区）依赖原生会话源，归 P5 聊天批；
 * 本壳抽屉仅承载四入口 + 更新。
 */

/** 壳内可导航页面（四入口 + 更新）。 */
enum class ShellPage(val title: String) {
    SETTINGS("设置"),
    RESOURCE_CENTER("资源中心"),
    MEMORY_BOARD("记忆板"),
    TASK_LEDGER("任务账本"),
    UPDATE("更新"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoodhubShell(
    onFlash: (String) -> Unit = {},
    chatSource: ChatPageUiSource? = null,
) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var stack by remember { mutableStateOf(listOf<ShellPage>()) }

    fun push(page: ShellPage) {
        stack = stack + page
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = "GoodHub",
                        style = TextStyle(
                            fontSize = Fsz.sectionTitle,
                            fontWeight = FontWeight.SemiBold,
                            color = t.terminalMuted,
                        ),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    ShellPage.entries.forEach { page ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { drawerState.close() }
                                    push(page)
                                }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        ) {
                            Icon(
                                imageVector = when (page) {
                                    ShellPage.SETTINGS -> Icons.Outlined.Settings
                                    ShellPage.RESOURCE_CENTER -> Icons.Outlined.Public
                                    ShellPage.MEMORY_BOARD -> Icons.Outlined.Memory
                                    ShellPage.TASK_LEDGER -> Icons.Outlined.ReceiptLong
                                    ShellPage.UPDATE -> Icons.Outlined.SystemUpdate
                                },
                                contentDescription = null,
                                tint = t.l1Info,
                            )
                            Text(
                                text = page.title,
                                style = TextStyle(fontSize = Fsz.note),
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                }
            }
        },
    ) {
        val top = stack.lastOrNull()
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(top?.title ?: "GoodHub") },
                    navigationIcon = {
                        if (top != null) {
                            IconButton(onClick = { stack = stack.dropLast(1) }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        } else {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Filled.Menu, contentDescription = "菜单")
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when (top) {
                    ShellPage.SETTINGS -> com.zzh.goodhub.ui.pages.SettingsPage(onFlash)
                    ShellPage.RESOURCE_CENTER -> com.zzh.goodhub.ui.pages.ResourceCenterPage(onFlash)
                    ShellPage.MEMORY_BOARD -> com.zzh.goodhub.ui.pages.MemoryBoardPage(null)
                    ShellPage.TASK_LEDGER -> com.zzh.goodhub.ui.pages.TaskLedgerPage(null)
                    ShellPage.UPDATE -> com.zzh.goodhub.ui.pages.UpdatePage(null, onFlash)
                    null -> com.zzh.goodhub.ui.chat.ChatPage(
                        source = chatSource,
                        onOpenPage = { page ->
                            push(
                                when (page) {
                                    com.zzh.goodhub.ui.chat.ChatUtilityPage.SETTINGS -> ShellPage.SETTINGS
                                    com.zzh.goodhub.ui.chat.ChatUtilityPage.RESOURCE_CENTER -> ShellPage.RESOURCE_CENTER
                                    com.zzh.goodhub.ui.chat.ChatUtilityPage.TASK_LEDGER -> ShellPage.TASK_LEDGER
                                    com.zzh.goodhub.ui.chat.ChatUtilityPage.MEMORY_BOARD -> ShellPage.MEMORY_BOARD
                                }
                            )
                        },
                        onFlash = onFlash,
                    )
                }
            }
        }
    }
}
