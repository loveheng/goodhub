package com.zzh.goodhub.ui.shell

import androidx.compose.foundation.clickable
import com.zzh.goodhub.ui.chat.ChatPageUiSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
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
    /** L2 确认卡控制器透传（架构债 #29 补线：聊天页挂载应用内确认卡）。 */
    consentController: com.zzh.goodhub.ui.chat.GatewayConsentController? = null,
    /** 记忆板真数据源透传（保真B｜1：null = 页面诚实降级态）。 */
    memorySource: com.zzh.goodhub.ui.pages.MemoryStoreUiSource? = null,
    /** 资源中心真数据源透传（保真B｜1b：null = 文件 Tab 诚实降级态）。 */
    resourceSource: com.zzh.goodhub.ui.sections.ResourceStoreUiSource? = null,
    /** 端侧模型段真数据源透传（余项接线批：null = 诚实降级态）。 */
    onDeviceModelsSource: com.zzh.goodhub.ui.sections.OnDeviceModelUiSource? = null,
    /** 更新页真数据源透传（保真B｜1c：null = 全按钮诚实降级态）。 */
    updateSource: com.zzh.goodhub.ui.pages.UpdateServiceUiSource? = null,
    /** 任务账本真数据源透传（保真B｜1c 账本件：null = 未启用诚实降级态）。 */
    ledgerSource: com.zzh.goodhub.ui.sections.TaskLedgerUiSource? = null,
    /** 设置段真数据源透传（保真B｜1c 余项：Cow 覆写库 + 全局 Prompt 库 + 端侧配置）。 */
    cowSource: com.zzh.goodhub.ui.sections.CowOverridesUiSource? = null,
    userPromptsSource: com.zzh.goodhub.ui.sections.UserPromptsUiSource? = null,
    onDeviceConfigSource: com.zzh.goodhub.ui.sections.OnDeviceConfigUiSource? = null,
    /** PC 网关段控制源透传（网关D：null = 网关段诚实降级态）。 */
    gatewayControlSource: com.zzh.goodhub.ui.sections.GatewayControlSource? = null,
    /** 本地插件段真数据源透传（插件接线批：null = 发现面诚实降级态）。 */
    localPluginsSource: com.zzh.goodhub.ui.sections.LocalPluginsUiSource? = null,
    /** 本地插件卡工具区数据源透传（节点卡 tools 源注入批：null = 卡头计数诚实降级态）。 */
    pluginToolsSource: com.zzh.goodhub.ui.cards.ServerToolsUiSource? = null,
    /** 节点段真数据源透传（接线③：null = 远程服务面诚实降级态）。 */
    nodesSource: com.zzh.goodhub.ui.sections.NodesUiSource? = null,
    /** 云端引擎段真数据源透传（会话接线批②：null = Tab2 诚实降级态）。 */
    byokSource: com.zzh.goodhub.ui.sections.ByokUiSource? = null,
    /** 本地插件变更时钟透传（挂载批：挂载/摘除/治理写递增 → 段重扫热刷新）。 */
    localPluginsChanges: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    /** 聊天页插件变更时钟透传（会话接线批：绑定上下文/插件计数热刷新）。 */
    chatPluginChanges: kotlinx.coroutines.flow.StateFlow<Int>? = null,
) {
    val t = LocalConsoleTokens.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    // 页面栈单源 = ShellNavBus（debug-bridge 全端口适配批）：壳渲染消费 + 调试桥
    // 装配面（debug 源集）观察/驱动共用；Activity 重建不清栈（刻意选择，见总线注释）。
    val stack by ShellNavBus.stack.collectAsState()

    // 抽屉展开态回填调试事实源（overlayStackProvider 口径：/shell/drawer 浮层节点）。
    LaunchedEffect(drawerState) {
        snapshotFlow { drawerState.currentValue }.collect {
            com.zzh.goodhub.debug.DebugFacts.drawerOpen = it == DrawerValue.Open
        }
    }

    fun push(page: ShellPage) {
        ShellNavBus.push(page)
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            // e2e 口径（同五子页批）：抽屉窗格 insets 清零铺满全屏，内容自垫
            // statusBars/navigationBars——默认 systemBars insets 会把面板夹在系统栏之间不贴边。
            ModalDrawerSheet(
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) {
                Column(
                    Modifier
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(12.dp)
                ) {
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
                // 主页（top==null）不渲染壳级顶栏——ChatPage 自带 TopAppBar，
                // 双层嵌套挂账修复；壳级顶栏仅承载压入的子页面（标题+返回）。
                if (top != null) {
                    TopAppBar(
                        title = { Text(top.title) },
                        navigationIcon = {
                            IconButton(onClick = { ShellNavBus.pop() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        },
                        // 页面动作槽：子页经 ShellNavBus 注册（双层顶栏挂账收口）。
                        actions = { ShellNavBus.topActions?.invoke(this) },
                    )
                }
            },
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when (top) {
                    ShellPage.SETTINGS -> com.zzh.goodhub.ui.pages.SettingsPage(
                        onFlash,
                        onOpenUpdate = { push(ShellPage.UPDATE) },
                        cowSource = cowSource,
                        userPromptsSource = userPromptsSource,
                        onDeviceConfigSource = onDeviceConfigSource,
                        gatewaySource = gatewayControlSource,
                    )
                    ShellPage.RESOURCE_CENTER -> com.zzh.goodhub.ui.pages.ResourceCenterPage(
                        onFlash, resourceSource, onDeviceModelsSource, localPluginsSource,
                        localPluginsChanges = localPluginsChanges,
                        byokSource = byokSource,
                        nodesSource = nodesSource,
                        pluginToolsSource = pluginToolsSource,
                    )
                    ShellPage.MEMORY_BOARD -> com.zzh.goodhub.ui.pages.MemoryBoardPage(memorySource, onFlash)
                    ShellPage.TASK_LEDGER -> com.zzh.goodhub.ui.pages.TaskLedgerPage(ledgerSource)
                    ShellPage.UPDATE -> com.zzh.goodhub.ui.pages.UpdatePage(updateSource, onFlash)
                    null -> com.zzh.goodhub.ui.chat.ChatPage(
                        source = chatSource,
                        consentController = consentController,
                        pluginChanges = chatPluginChanges,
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
