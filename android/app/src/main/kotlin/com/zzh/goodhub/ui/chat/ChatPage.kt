package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.track.TrackBreaker
import goodhub.core.track.TrackConfirm
import goodhub.core.track.TrackContextAttribution
import goodhub.core.track.TrackEntry
import goodhub.core.track.TrackElicitation
import goodhub.core.track.TrackError
import goodhub.core.track.TrackFence
import goodhub.core.track.TrackGuide
import goodhub.core.track.TrackMemoryCapsule
import goodhub.core.track.TrackNote
import goodhub.core.track.TrackPlanConfirm
import goodhub.core.track.TrackPlanResult
import goodhub.core.track.TrackText
import goodhub.core.track.TrackThinking
import goodhub.core.track.TrackUser
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 聊天页（对位 lib/ui/chat_page.dart 主体结构，native-migration 聊天批⑦）：
 * 单页主导 + 页面栈 + ConversationDrawer（设计稿 §5 导航形态）。
 *
 * 切片 B/D：状态带与轨道列表经 ChatStatusController 双监听切分——status 变更
 * 仅重建状态带+输入集群，tracks 变更仅重建双轨流，互不打扰；40ms 文本流走
 * TrackText 自管，不触发整页重组。
 *
 * 确认卡触发链（chat_gate_delegates 对位）：TrackConfirm/TrackFence/
 * TrackPlanConfirm/TrackElicitation 待决挂起由注入的编排桥面回填——fail-closed
 * 语义（headless 无确认界面恒拒绝）归聊天批⑥编排桥。
 *
 * 会话/编排面（chat_session_service/chat_run_orchestrator 对位）以 [ChatPageUiSource]
 * 注入位承载：null = 页面仅渲染态可用（发送/会话操作降级提示），归聊天批⑥。
 */

/** 聊天页注入位（会话服务 + 发送链编排；聊天批⑥ Kotlin 桥落位）。 */
interface ChatPageUiSource {
    /** 侧边栏列表投影（updatedAt 倒序）。 */
    suspend fun conversations(): List<ConversationMetaUi>

    /** 当前会话 id（Archive 内核读）。 */
    suspend fun currentId(): String?

    /** 当前会话标题（AppBar）。 */
    suspend fun currentTitle(): String?

    /** 发送链（运行守卫/装配/取消语义归编排桥）。 */
    fun send(prompt: String, sink: ChatStatusController)

    /** 中止在途 Run。 */
    fun abort()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatPage(
    source: ChatPageUiSource?,
    onOpenPage: (ChatUtilityPage) -> Unit,
    onFlash: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = remember { ChatStatusController() }
    val scope = rememberCoroutineScope()
    val listState = remember { LazyListState() }
    var input by remember { mutableStateOf("") }
    var conversations by remember { mutableStateOf<List<ConversationMetaUi>>(emptyList()) }
    var currentId by remember { mutableStateOf<String?>(null) }
    var currentTitle by remember { mutableStateOf("GoodHub") }
    // 双监听切分（切片 B/D）：status/tracks 各自 tick 驱动局部重组。
    var statusTick by remember { mutableIntStateOf(0) }
    var tracksTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(status) {
        status.statusListenable { statusTick++ }
        status.tracksListenable { tracksTick++ }
    }
    // 滚动锚定注入位（D：自动跟随时拽回底部）。
    LaunchedEffect(listState) {
        status.attachScroll(object : ChatStatusController.ScrollAnchor {
            override fun atBottom(): Boolean {
                val info = listState.layoutInfo
                val last = info.visibleItemsInfo.lastOrNull() ?: return true
                return last.index == info.totalItemsCount - 1 &&
                    last.offset + last.size <= info.viewportEndOffset + 24
            }
            override fun jumpToBottom() {
                scope.launch {
                    val target = maxOf(0, status.tracks.size - 1)
                    if (status.autoFollow) listState.scrollToItem(target)
                }
            }
        })
    }
    // 首帧拉会话列表投影。
    LaunchedEffect(source) {
        if (source != null) {
            conversations = source.conversations()
            currentId = source.currentId()
            source.currentTitle()?.takeIf { it.isNotEmpty() }?.let { currentTitle = it }
        }
    }

    ModalNavigationShell(
        drawerContent = {
            ConversationDrawer(
                conversations = conversations,
                currentId = currentId,
                onNew = {
                    status.resetForSession()
                    // 会话新建编排（归档/落盘）归聊天批⑥；此处收页面态。
                    if (source == null) onFlash("编排桥未接入（聊天批⑥）：当前仅渲染态")
                },
                onLoad = {
                    // 会话加载编排归聊天批⑥；此处收页面态（切会话即重置）。
                    status.resetForSession()
                    onFlash("会话切换：${it.title}（编排归聊天批⑥）")
                },
                onDelete = { onFlash("删除确认归聊天批⑥") },
                onRename = { _, title -> onFlash("已重命名：$title") },
                onOpenPage = onOpenPage,
            )
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(text = currentTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(onClick = { /* 抽屉开关由 ModalNavigationShell 承载 */ }) {
                            Icon(Icons.Filled.Bolt, contentDescription = "会话")
                        }
                    },
                    actions = {
                        // round-record（2026-10-31）：通告 + 记忆独立一处可查；危险态警示色。
                        IconButton(onClick = { onFlash("本轮记录面板归 P4 收官批") }) {
                            Icon(
                                Icons.Filled.Bolt,
                                contentDescription = "本轮记录",
                                tint = if (status.hasDangerNotice) tDanger() else LocalConsoleTokens.current.terminalMuted,
                            )
                        }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    // —— 双轨流（tracks 变更仅重建此处）——
                    Box(Modifier.weight(1f)) {
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            @Suppress("UNUSED_EXPRESSION") tracksTick
                            if (status.tracks.isEmpty()) {
                                // 空态提示（已配置用户首次指引；未配置引导卡另有 _ensureGuide 对位）。
                                item { EmptyChatHint(onExample = { input = it }) }
                            }
                            items(status.tracks.size, key = { i -> status.tracks[i].hashCode() }) { i ->
                                TrackEntryRender(status.tracks[i])
                            }
                        }
                        // 回到最新浮钮（P1-10：离底未读计数徽标；B2 唯一悬浮钮）。
                        if (!status.autoFollow && status.tracks.isNotEmpty()) {
                            FloatingActionButton(
                                onClick = {
                                    status.setAutoFollow(true)
                                    status.pinToBottom()
                                },
                                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                            ) {
                                Box {
                                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "回到最新")
                                    if (status.missedSinceDetach > 0) {
                                        Badge { Text("${status.missedSinceDetach}") }
                                    }
                                }
                            }
                        }
                    }
                    // —— 底部输入集群（status tick 驱动重建）——
                    @Suppress("UNUSED_EXPRESSION") statusTick
                    ChatComposerBar(
                        input = input,
                        onInputChange = { input = it },
                        running = status.running,
                        pillLabel = status.pillLabel,
                        pillTone = status.pillTone,
                        onSend = {
                            if (status.running) return@ChatComposerBar
                            if (input.isBlank()) {
                                onFlash("先说点什么再发送")
                                return@ChatComposerBar
                            }
                            if (source == null) {
                                onFlash("编排桥未接入（聊天批⑥）：当前仅渲染态")
                                return@ChatComposerBar
                            }
                            val prompt = input.trim()
                            input = ""
                            source.send(prompt, status)
                        },
                        onAbort = { source?.abort() },
                    )
                }
            }
        }
    }
}

/** 危险色访问助手（tokens 经 composition local 单点）。 */
@Composable
private fun tDanger(): Color = LocalConsoleTokens.current.danger

/** 抽屉宿主薄壳（ModalNavigationDrawer 状态收口单点）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalNavigationShell(
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val drawerState = androidx.compose.material3.rememberDrawerState(
        androidx.compose.material3.DrawerValue.Closed,
    )
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = { androidx.compose.material3.ModalDrawerSheet { drawerContent() } },
    ) {
        content()
    }
}

/** 空态提示 + 示例任务（点击即填输入框，不直接发送——用户可改写后再发）。 */
@Composable
private fun EmptyChatHint(onExample: (String) -> Unit) {
    val t = LocalConsoleTokens.current
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        Text(
            text = "下达自然语言任务，宿主调度已挂载服务完成",
            style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
        )
        Spacer(Modifier.height(8.dp))
        listOf("总结一下今天的重要消息", "帮我查一下天气并安排出行").forEach { ex ->
            Text(
                text = ex,
                style = TextStyle(fontSize = Fsz.note, color = t.l1Info),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .background(t.terminalMuted.copy(alpha = 0.06f), RoundedCornerShape(t.cardRadius.dp))
                    .clickable { onExample(ex) }
                    .padding(8.dp),
            )
        }
    }
}

/** 底部输入集群（ChatComposer 对位薄壳：输入 + 发送/中止 + 状态胶囊）。
 * 限宽/SafeArea/留白自持（ui-design §5 布局 owner 单一化口径）。 */
@Composable
private fun ChatComposerBar(
    input: String,
    onInputChange: (String) -> Unit,
    running: Boolean,
    pillLabel: String,
    pillTone: com.zzh.goodhub.ui.primitives.CapsuleTone,
    onSend: () -> Unit,
    onAbort: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        com.zzh.goodhub.ui.primitives.StatusCapsule(label = pillLabel, tone = pillTone)
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("下达任务…", fontSize = Fsz.note) },
                singleLine = true,
                maxLines = 4,
                colors = TextFieldDefaults.colors(),
            )
            Spacer(Modifier.width(8.dp))
            if (running) {
                TextButton(onClick = onAbort) { Text("停止", color = t.danger) }
            } else {
                TextButton(onClick = onSend) { Text("发送") }
            }
        }
    }
}

/** 轨道条目渲染分发（卡族件接线 + 基础条目薄渲染；悬浮交互归各卡自管）。 */
@Composable
fun TrackEntryView(entry: TrackEntry) {
    val t = LocalConsoleTokens.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        when (entry) {
            is TrackText -> Text(
                text = entry.text,
                style = TextStyle(fontSize = Fsz.body),
                modifier = Modifier
                    .background(t.terminalMuted.copy(alpha = 0.08f), RoundedCornerShape(t.cardRadius.dp))
                    .padding(8.dp),
            )
            is TrackThinking -> Column {
                Text(
                    text = if (entry.expanded) "思考过程 ▾" else "思考过程 ▸",
                    style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                )
                if (entry.expanded) {
                    Text(
                        text = entry.text,
                        style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                    )
                }
            }
            is TrackUser -> Text(
                text = entry.text,
                style = TextStyle(fontSize = Fsz.body, color = t.l1Info),
                modifier = Modifier
                    .background(t.l1Info.copy(alpha = 0.08f), RoundedCornerShape(t.cardRadius.dp))
                    .padding(8.dp),
            )
            is goodhub.core.track.TrackCall -> Text(
                text = "⚙ ${entry.tool} · ${entry.phase.name}" +
                    (entry.preview.takeIf { it.isNotEmpty() }?.let { " — $it" } ?: ""),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
            )
            is TrackNote -> Text(
                text = (if (entry.danger) "‼ " else "") + entry.text,
                style = TextStyle(
                    fontSize = Fsz.note,
                    color = if (entry.danger) t.danger else t.terminalMuted,
                ),
            )
            is TrackError -> Column {
                Text(text = entry.title, style = TextStyle(fontWeight = FontWeight.SemiBold, color = t.danger))
                Text(text = entry.advice, style = TextStyle(fontSize = Fsz.note))
            }
            is TrackPlanResult -> TaskResultCard(record = entry.record)
            is TrackPlanConfirm -> Text(
                text = "⚠ 任务计划确认卡（交互接线归聊天批⑥）",
                style = TextStyle(fontSize = Fsz.note, color = t.l2Warn),
            )
            is TrackConfirm -> Text(
                text = "⚠ L2 确认卡：${entry.pending.toolName}（交互接线归聊天批⑥）",
                style = TextStyle(fontSize = Fsz.note, color = t.l2Warn),
            )
            is TrackBreaker -> Text(
                text = "‼ 熔断/步数墙卡（交互接线归聊天批⑥）",
                style = TextStyle(fontSize = Fsz.note, color = t.danger),
            )
            is TrackFence -> Text(
                text = "‼ 围栏拦截卡（交互接线归聊天批⑥）",
                style = TextStyle(fontSize = Fsz.note, color = t.danger),
            )
            is TrackElicitation -> Text(
                text = "❓ ${entry.request.message}",
                style = TextStyle(fontSize = Fsz.note),
            )
            is TrackMemoryCapsule -> Text(
                text = "⚡ 已记录 ${entry.key}=${entry.value}" + if (entry.undone) "（已撤销）" else "",
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            )
            is TrackGuide -> Text(
                text = "${entry.text}（${entry.actionLabel}）",
                style = TextStyle(fontSize = Fsz.note, color = t.l1Info),
            )
            is TrackContextAttribution -> Text(
                text = "≡ 本轮携带 ${entry.memories.size} 条记忆 · ${entry.services.size} 个服务" +
                    (if (entry.droppedCount > 0) " · 截断 ${entry.droppedCount} 条" else ""),
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            )
        }
    }
}
