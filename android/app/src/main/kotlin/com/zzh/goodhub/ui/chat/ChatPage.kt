package com.zzh.goodhub.ui.chat

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.zzh.goodhub.ui.richtext.RichTextCore
import com.zzh.goodhub.ui.richtext.RichTextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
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

    // —— 模型面板（保真A｜2）：null 面 = 药丸/面板不挂（诚实降级非假数据）——

    /** 模型药丸摘要（如「云端 · <model>」）。 */
    val modelSummary: String? get() = null

    /** 模型面板数据（云端引擎真清单 + 端侧模型清单）。 */
    val modelPickerData: ModelPickerData? get() = null

    /** 云端引擎切换（面板选中即回调落盘，下一 Run 生效）。 */
    val onCloudEngineSelected: ((String) -> Unit)? get() = null

    /** 端侧模型切换（引擎客户端接线批：面板选中即落盘 selectedModel）。 */
    val onDeviceModelSelected: ((String) -> Unit)? get() = null

    // —— 会话生命周期（保真A｜1）：trackJson = 当前轨道快照（切换前保底落盘）——

    /** 新建会话：当前会话保底落盘（含草稿） + 内核态重置（新会话懒建）。 */
    suspend fun newSession(trackJson: List<Map<String, Any?>>, draft: String?) {}

    /** 加载历史会话：保底落盘当前 + adoptSnapshot；返回轨道恢复面（null = 快照缺席）。 */
    suspend fun loadSession(
        id: String,
        trackJson: List<Map<String, Any?>>,
        draft: String?,
    ): SessionRestoreUi? = null

    /** 删除会话（删当前 = 内核态重置回懒建态）。 */
    suspend fun deleteSession(id: String, trackJson: List<Map<String, Any?>>): Boolean = false

    /** 重命名（不动 transcript，当前会话同步内核标题）。 */
    suspend fun renameSession(id: String, title: String): Boolean = false
}

/** 会话恢复面（loadSession 产物：轨道条目已解码 + 输入草稿）。 */
data class SessionRestoreUi(
    val tracks: List<goodhub.core.track.TrackEntry>,
    val draft: String?,
)

/** 原生自有偏好文件（与 Dart 双栈键域隔离；路由偏好等 UI 态）。 */
const val NATIVE_PREFS = "goodhub_native_prefs"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatPage(
    source: ChatPageUiSource?,
    onOpenPage: (ChatUtilityPage) -> Unit,
    onFlash: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** L2 确认卡控制器（架构债 #29 补线：AppGateDelegate 前台路裁决面；null = 不挂）。 */
    consentController: GatewayConsentController? = null,
) {
    val status = remember { ChatStatusController() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val listState = remember { LazyListState() }
    var input by remember { mutableStateOf("") }
    // 弹层三态（保真A｜2）：挂载菜单 / 模型选择 / 本轮记录。
    var showSessionMenu by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showRoundRecord by remember { mutableStateOf(false) }
    val preferOnDevice = remember {
        mutableStateOf(
            context.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean("routing.preferOnDevice", false),
        )
    }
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
        drawerContent = { closeDrawer ->
            ConversationDrawer(
                conversations = conversations,
                currentId = currentId,
                onNew = {
                    scope.launch {
                        // 对位旧版：点条目/新会话即关抽屉（原生侧漏关，会话在抽屉后加载不可见）。
                        closeDrawer()
                        // 保真A｜1：当前会话保底落盘 + 内核态重置（新会话懒建）。
                        source?.newSession(TrackEntryCodecBridge.encodeTrack(status.flushedTracks), input)
                        status.resetForSession()
                        currentId = source?.currentId()
                        currentTitle = source?.currentTitle() ?: "GoodHub"
                        conversations = source?.conversations() ?: conversations
                        if (source == null) onFlash("编排桥未接入：当前仅渲染态")
                    }
                },
                onLoad = { meta ->
                    scope.launch {
                        // 对位旧版：选中即关抽屉，加载的会话才可见。
                        closeDrawer()
                        // 保真A｜1：保底落盘当前 + adoptSnapshot + 轨道恢复。
                        val restore = source?.loadSession(meta.id, TrackEntryCodecBridge.encodeTrack(status.flushedTracks), input)
                        status.resetForSession()
                        if (restore != null) {
                            restore.tracks.forEach { status.addEntry(it) }
                            input = restore.draft ?: ""
                        }
                        currentId = source?.currentId() ?: meta.id
                        currentTitle = source?.currentTitle() ?: meta.title
                        conversations = source?.conversations() ?: conversations
                        if (source == null) onFlash("会话切换：${meta.title}（编排桥未接入）")
                    }
                },
                onDelete = { meta ->
                    scope.launch {
                        // 保真A｜1：删除（删当前 = 内核态回懒建态 + 轨道焚）。
                        val ok = source?.deleteSession(meta.id, TrackEntryCodecBridge.encodeTrack(status.flushedTracks)) ?: false
                        if (ok) {
                            if (currentId == meta.id) status.resetForSession()
                            conversations = source?.conversations() ?: conversations
                            currentId = source?.currentId()
                            currentTitle = source?.currentTitle() ?: "GoodHub"
                        } else {
                            onFlash("删除失败（编排桥未接入或文件缺席）")
                        }
                    }
                },
                onRename = { meta, title ->
                    scope.launch {
                        // 保真A｜1：重命名（不动 transcript；当前会话同步内核标题）。
                        val ok = source?.renameSession(meta.id, title) ?: false
                        if (ok) {
                            conversations = source?.conversations() ?: conversations
                            if (currentId == meta.id) currentTitle = title
                        } else {
                            onFlash("重命名失败（编排桥未接入）")
                        }
                    }
                },
                onOpenPage = onOpenPage,
            )
        },
    ) { openDrawer ->
        // insets 清零理由同五子页：壳级已消费系统栏 insets——本页 Scaffold 的
        // contentWindowInsets 与 TopAppBar 的 windowInsets 再各自垫一次，即主页
        // 顶/底双份留白（标题下坠 141px、composer 悬离手势条 84px）。
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    title = {
                        Text(text = currentTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(onClick = openDrawer) {
                            Icon(Icons.Filled.Menu, contentDescription = "会话")
                        }
                    },
                    actions = {
                        // round-record（2026-10-31）：通告 + 记忆独立一处可查；危险态警示色。
                        IconButton(onClick = { showRoundRecord = true }) {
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
            // 键盘弹出时完整顶起 composer：壳层 Scaffold 默认 insets 不含 ime、
            // composer 自身也无 ime 消费——原状下键盘盖住输入框下半截。
            // ime 从屏底计（含导航栏区），此处补 max(ime - inner.bottom, 0)
            // 避免与系统栏 padding 双算。
            // 键盘弹出时完整顶起 composer：壳层 Scaffold 默认 insets 不含 ime、
            // composer 自身也无 ime 消费——原状下键盘盖住输入框下半截。
            // ime 从屏底计（含导航栏区），此处补 max(ime - navBar, 0) 避免与
            // 系统栏 padding 双算。ViewCompat 监听取 Int 像素（Compose 1.7 的
            // Dp 算术/Comparable 面收窄，不踩其坑）。
            val imeView = LocalView.current
            var extraBottomPx by remember { mutableIntStateOf(0) }
            DisposableEffect(imeView) {
                val listener = androidx.core.view.OnApplyWindowInsetsListener { _, insets ->
                    val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
                    val nav = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                    extraBottomPx = (ime - nav).coerceAtLeast(0)
                    insets
                }
                androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(imeView, listener)
                onDispose { androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(imeView, null) }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(bottom = (extraBottomPx / LocalDensity.current.density).dp),
            ) {
                Column(Modifier.fillMaxSize()) {
                    // —— 双轨流正式件（保真A｜3 换装：卡族五件经其内部分发上钩，
                    // tracks 变更仅重建此处）——
                    Box(Modifier.weight(1f)) {
                        @Suppress("UNUSED_EXPRESSION") tracksTick
                        DualTrackStream(
                            entries = status.tracks,
                            modifier = Modifier.fillMaxSize(),
                            listState = listState,
                            structuralTick = tracksTick,
                            emptyHint = "下达自然语言任务，宿主调度已挂载服务完成",
                            emptyExamples = listOf("总结一下今天的重要消息", "帮我查一下天气并安排出行"),
                            onExampleTap = { input = it },
                        )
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
                    // —— 底部输入集群（status tick 驱动重建；保真A｜2 换装全功能件）——
                    @Suppress("UNUSED_EXPRESSION") statusTick
                    ChatComposer(
                        input = input,
                        onInputChange = { input = it },
                        running = status.running,
                        hasContext = false, // 会话绑定面随 RouterView 装配批接通（诚实缺省非假数据）
                        contextId = null,
                        localPluginCount = 0,
                        hasEndpoints = false,
                        pillTone = status.pillTone,
                        pillLabel = status.pillLabel,
                        runStartedAtMs = status.runStartedAtMs,
                        onOpenMenu = { showSessionMenu = true },
                        onSend = {
                            if (status.running) return@ChatComposer
                            if (input.isBlank()) {
                                onFlash("先说点什么再发送")
                                return@ChatComposer
                            }
                            if (source == null) {
                                onFlash("编排桥未接入（聊天批⑥）：当前仅渲染态")
                                return@ChatComposer
                            }
                            val prompt = input.trim()
                            input = ""
                            source.send(prompt, status)
                        },
                        onAbort = { source?.abort() },
                        modelSummary = source?.modelSummary,
                        onOpenModelPicker = source?.modelPickerData?.let { { showModelPicker = true } },
                    )
                }
                // —— 挂载菜单弹层（保真A｜2 接线；端点清单随 RouterView 装配批进真数据）——
                if (showSessionMenu) {
                    ModalBottomSheet(onDismissRequest = { showSessionMenu = false }) {
                        SessionContextSheetBody(
                            bound = null,
                            privEndpoints = emptyList(),
                            localPlugins = emptyList(),
                            defaultId = null,
                            endpointName = { it },
                            onBind = { showSessionMenu = false },
                            onClear = { showSessionMenu = false },
                            onPickResource = {
                                showSessionMenu = false
                                onOpenPage(ChatUtilityPage.RESOURCE_CENTER)
                            },
                            onManageResources = {
                                showSessionMenu = false
                                onOpenPage(ChatUtilityPage.RESOURCE_CENTER)
                            },
                            bindLocked = status.running,
                        )
                    }
                }
                // —— 模型选择弹层（保真A｜2 接线：云端引擎真清单，选中即落盘下 Run 生效）——
                source?.modelPickerData?.let { pickerData ->
                    if (showModelPicker) {
                        ModalBottomSheet(onDismissRequest = { showModelPicker = false }) {
                            ModelPickerBody(
                                data = pickerData.copy(preferOnDevice = preferOnDevice.value),
                                onSourceChanged = { prefer ->
                                    preferOnDevice.value = prefer
                                    context.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
                                        .edit().putBoolean("routing.preferOnDevice", prefer).apply()
                                },
                                onDeviceModelSelected = { dir ->
                                    source.onDeviceModelSelected?.invoke(dir)
                                    showModelPicker = false
                                },
                                onCloudEngineSelected = { id ->
                                    source.onCloudEngineSelected?.invoke(id)
                                    showModelPicker = false
                                },
                                onDismiss = { showModelPicker = false },
                            )
                        }
                    }
                }
                // —— 本轮记录面板（保真A｜2 接线：事实类单槽 + 本轮记忆注入，真数据）——
                if (showRoundRecord) {
                    AlertDialog(
                        onDismissRequest = { showRoundRecord = false },
                        confirmButton = {
                            TextButton(onClick = { showRoundRecord = false }) { Text("关闭") }
                        },
                        title = { Text("本轮记录") },
                        text = {
                            Column {
                                val fact = status.latestFactNotice
                                Text(
                                    text = "系统通告：${fact?.text ?: "（本轮无）"}",
                                    style = TextStyle(fontSize = Fsz.note),
                                )
                                Spacer(Modifier.height(8.dp))
                                val caps = status.tracks
                                    .filterIsInstance<goodhub.core.track.TrackMemoryCapsule>()
                                Text(
                                    text = if (caps.isEmpty()) "本轮无记忆注入"
                                    else caps.joinToString("\n") { "· ${it.key}: ${it.value}" },
                                    style = TextStyle(fontSize = Fsz.note, color = LocalConsoleTokens.current.terminalMuted),
                                )
                            }
                        },
                    )
                }
                // L2 确认卡挂载位（架构债 #29 补线：AppGateDelegate 前台路——
                // pending 非空即渲染；45s 超时/裁决收口归 GatewayConsentController）。
                consentController?.pending?.let { pending ->
                    GatewayConsentDialog(pending = pending, controller = consentController)
                }
            }
        }
    }
}

/** 危险色访问助手（tokens 经 composition local 单点）。 */
@Composable
private fun tDanger(): Color = LocalConsoleTokens.current.danger

/** 抽屉宿主薄壳（ModalNavigationDrawer 状态收口单点；openDrawer 回调供 AppBar 钮）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalNavigationShell(
    drawerContent: @Composable (closeDrawer: () -> Unit) -> Unit,
    content: @Composable (openDrawer: () -> Unit) -> Unit,
) {
    val drawerState = androidx.compose.material3.rememberDrawerState(
        androidx.compose.material3.DrawerValue.Closed,
    )
    val scope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            // e2e 口径（同五子页批）：M3 ModalNavigationDrawer 的抽屉槽位盒被
            // DrawerDefaults.windowInsets（systemBars）内缩，windowInsets 参数只垫
            // 内容、动不了槽位——layout 层把窗格测量扩回全屏、放置上移 statusBars，
            // 系统栏留白由 ConversationDrawer 自垫。保真 UI 债：原版抽屉 ~82% 宽。
            val view = LocalView.current
            androidx.compose.material3.Surface(
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .layout { measurable, constraints ->
                        val rootInsets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                        val top = rootInsets
                            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())
                            ?.top?.takeIf { it > 0 } ?: 0
                        val bottom = rootInsets
                            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
                            ?.bottom?.takeIf { it > 0 } ?: 0
                        val placeable = measurable.measure(
                            Constraints(
                                minWidth = constraints.maxWidth,
                                maxWidth = constraints.maxWidth,
                                minHeight = 0,
                                maxHeight = constraints.maxHeight + top + bottom,
                            )
                        )
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.placeRelative(0, -top)
                        }
                    },
                shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                drawerContent { scope.launch { drawerState.close() } }
            }
        },
    ) {
        content {
            scope.launch { drawerState.open() }
        }
    }
}

/** 轨道条目渲染分发（卡族件接线 + 基础条目薄渲染；悬浮交互归各卡自管）。 */
@Composable
fun TrackEntryView(entry: TrackEntry) {
    val t = LocalConsoleTokens.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        when (entry) {
            is TrackText -> Column(
                Modifier
                    .background(t.terminalMuted.copy(alpha = 0.08f), RoundedCornerShape(t.cardRadius.dp))
                    .padding(8.dp),
            ) {
                // 对位旧 streaming_rich_text：轨道文本走富文本渲染（粗体/行内代码/列表），
                // 纯 Text 会把 **内容** 级 Markdown 原样裸露。
                RichTextView(remember(entry.text) { RichTextCore.parse(entry.text) })
            }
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
