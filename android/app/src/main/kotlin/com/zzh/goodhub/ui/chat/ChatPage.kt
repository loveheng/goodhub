package com.zzh.goodhub.ui.chat

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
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

    /** 启动恢复（2026-12-17 修主题切换内容丢失）：装配期不落任何轨道快照，
     *  只把持久层的当前会话轨道/草稿/标题拉回 UI——null = 无可恢复会话。 */
    suspend fun restoreLatest(): SessionRestoreUi? = null

    /** 重命名（不动 transcript，当前会话同步内核标题）。 */
    suspend fun renameSession(id: String, title: String): Boolean = false

    // —— 会话绑定面（会话接线批：挂载菜单弹层 + composer 状态带真数据）——

    /** 会话绑定上下文投影（null = 桥缺席诚实降级，弹层回诚实空态）。 */
    suspend fun sessionBindContext(): SessionBindContextUi? = null

    /**
     * 会话绑定写回（三态，Dart ConversationSession 语义镜像）：
     * null=解除覆盖回钉选默认 / ""=显式公共 / id=绑定私有服务。
     * [trackJson]/[draft] = 当前会话保底落盘载荷（与切换会话同口径）。
     */
    suspend fun bindSessionServer(
        id: String?,
        trackJson: List<Map<String, Any?>>,
        draft: String?,
    ): Boolean = false
}

/** 会话绑定上下文投影（快照一次读取；弹层/状态带消费）。 */
data class SessionBindContextUi(
    /** 当前会话绑定三态原值（null=未绑定 / ""=显式公共 / id=绑定）。 */
    val bound: String?,
    /** 本地插件选项（挂载批快照投影：title=serverTitle，subtitle=发现摘要）。 */
    val plugins: List<SessionBindOption>,
    /** 远程端点选项（接线③：目录 enabled 投影：title=展示名，subtitle=摘要）。 */
    val remoteEndpoints: List<SessionBindOption>,
    /** 钉选默认私有服务 id（不在池 = null）。 */
    val defaultId: String?,
)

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
    /** 本地插件变更时钟（挂载批：挂载/摘除/治理写递增 → 绑定上下文重拉热刷新）。 */
    pluginChanges: kotlinx.coroutines.flow.StateFlow<Int>? = null,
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
    // 会话删除确认目标（抽屉长按 → 确认卡双闸；删除不可逆，禁单闸直删）。
    var deleteTarget by remember { mutableStateOf<ConversationMetaUi?>(null) }
    val preferOnDevice = remember {
        mutableStateOf(
            context.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean("routing.preferOnDevice", false),
        )
    }
    // 选中端侧模型即时态（2026-12-18 修「选优先端侧后药丸仍显示自动云端」）：
    // 装配期快照不随落盘回刷——回调同步本状态供药丸/面板读。
    var selectedDeviceDir by remember {
        mutableStateOf(source?.modelPickerData?.selectedDeviceDir)
    }
    // 药丸文案（即时计算）：端侧来源显示选中端侧模型；云端口径仍走装配快照。
    fun pillSummary(): String? {
        if (!preferOnDevice.value) return source?.modelSummary
        val dir = selectedDeviceDir ?: source?.modelPickerData?.selectedDeviceDir
        val name = source?.modelPickerData?.deviceModels
            ?.firstOrNull { it.dirName == dir }?.displayName ?: dir
        return "端侧  " + (name ?: "未选择")
    }
    var conversations by remember { mutableStateOf<List<ConversationMetaUi>>(emptyList()) }
    var currentId by remember { mutableStateOf<String?>(null) }
    var currentTitle by remember { mutableStateOf("GoodHub") }
    // 会话绑定上下文（会话接线批：会话切换/插件变更时钟/绑定写回三处触发重拉）。
    var bindCtx by remember { mutableStateOf<SessionBindContextUi?>(null) }
    val pluginTick = pluginChanges?.collectAsState()?.value ?: 0
    LaunchedEffect(source) {
        // 启动恢复（2026-12-17 修：主题切换等 Activity 重建后轨道不丢失——
        // 装配快照无轨道，restoreLatest 把持久层当前会话拉回 UI）。
        val restored = source?.restoreLatest() ?: return@LaunchedEffect
        restored.tracks.forEach { status.addEntry(it) }
        input = restored.draft ?: input
        currentId = source?.currentId()
        currentTitle = source?.currentTitle() ?: currentTitle
        conversations = source?.conversations() ?: conversations
    }
    LaunchedEffect(source, currentId, pluginTick) {
        bindCtx = source?.sessionBindContext()
    }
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
                    // 删除不可逆——先弹确认卡（双闸之二），裁决后执行真删除。
                    deleteTarget = meta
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
                                Icons.Filled.History,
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
            // padding = ime.bottom（屏底到键盘顶的绝对距离）：Scaffold 底部
            // contentWindowInsets 已清零（无系统栏 padding 可双算），减 nav 反而在
            // 「键盘弹出时 nav insets 仍非零」的 ROM 上留出 nav 高度的悬空间隙——
            // composer 须紧贴键盘顶。Manifest 显式 adjustResize（防 adjustUnspecified
            // 退化 adjustPan 整窗上移顶飞输入框）。ViewCompat 监听取 Int 像素
            // （Compose 1.7 的 Dp 算术/Comparable 面收窄，不踩其坑）。
            val imeView = LocalView.current
            var extraBottomPx by remember { mutableIntStateOf(0) }
            DisposableEffect(imeView) {
                val listener = androidx.core.view.OnApplyWindowInsetsListener { _, insets ->
                    val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
                    extraBottomPx = ime.coerceAtLeast(0)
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
                Column(
                    Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp)
                        .align(Alignment.TopCenter),
                ) {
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
                        // 控制台风格（总纲③/§4.2）：surface 底 + hairline 边框 + cardRadius
                        // 扁平卡——禁 M3 FAB 默认主题色大圆钮 + 弥散投影。
                        if (!status.autoFollow && status.tracks.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(16.dp)
                                    .clip(RoundedCornerShape(tCardRadius().dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(1.dp, tHairline(), RoundedCornerShape(tCardRadius().dp))
                                    .clickable {
                                        status.setAutoFollow(true)
                                        status.pinToBottom()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.KeyboardArrowDown,
                                        contentDescription = "回到最新",
                                        tint = tL1Info(),
                                    )
                                    if (status.missedSinceDetach > 0) {
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "${status.missedSinceDetach}",
                                            style = TextStyle(fontSize = Fsz.micro, color = Color.White),
                                            modifier = Modifier
                                                .background(tTerminalMuted(), RoundedCornerShape(8.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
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
                        // 会话绑定面（会话接线批）：仅真绑定私有服务才展开状态带
                        // （显式公共 "" 不展开——P0-2 零信息常驻行口径）。
                        hasContext = !bindCtx?.bound.isNullOrEmpty(),
                        contextId = bindCtx?.bound?.takeIf { it.isNotEmpty() }?.let { id ->
                            bindCtx?.remoteEndpoints?.firstOrNull { it.id == id }?.title
                                ?: bindCtx?.plugins?.firstOrNull { it.id == id }?.title
                                ?: id
                        },
                        localPluginCount = bindCtx?.plugins?.size ?: 0,
                        hasEndpoints = !bindCtx?.remoteEndpoints.isNullOrEmpty(), // 接线③：远程端点真值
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
                        modelSummary = pillSummary(),
                        onOpenModelPicker = source?.modelPickerData?.let { { System.out.println("[qa-debug] pill clicked, pickerData!=null"); showModelPicker = true } },
                    )
                }
                // —— 挂载菜单弹层（保真A｜2 接线；会话绑定面随接线批进真数据）——
                if (showSessionMenu) {
                    ModalBottomSheet(onDismissRequest = { showSessionMenu = false }) {
                        SessionContextSheetBody(
                            bound = bindCtx?.bound,
                            privEndpoints = bindCtx?.remoteEndpoints ?: emptyList(),
                            localPlugins = bindCtx?.plugins ?: emptyList(),
                            defaultId = bindCtx?.defaultId,
                            endpointName = { id ->
                                bindCtx?.remoteEndpoints?.firstOrNull { it.id == id }?.title
                                    ?: bindCtx?.plugins?.firstOrNull { it.id == id }?.title
                                    ?: id
                            },
                            onBind = { id ->
                                showSessionMenu = false
                                scope.launch {
                                    // 三态写回 + 保底落盘 + 上下文重拉（写后读一致性）。
                                    val ok = source?.bindSessionServer(
                                        id,
                                        TrackEntryCodecBridge.encodeTrack(status.flushedTracks),
                                        input,
                                    ) ?: false
                                    bindCtx = source?.sessionBindContext()
                                    if (!ok) onFlash("绑定失败（编排桥未接入）")
                                }
                            },
                            onClear = {
                                showSessionMenu = false
                                scope.launch {
                                    val ok = source?.bindSessionServer(
                                        null,
                                        TrackEntryCodecBridge.encodeTrack(status.flushedTracks),
                                        input,
                                    ) ?: false
                                    bindCtx = source?.sessionBindContext()
                                    if (!ok) onFlash("解除绑定失败（编排桥未接入）")
                                }
                            },
                            onPickResource = {
                                showSessionMenu = false
                                onOpenPage(ChatUtilityPage.RESOURCE_CENTER)
                            },
                            onManageResources = {
                                showSessionMenu = false
                                onOpenPage(ChatUtilityPage.RESOURCE_CENTER)
                            },
                            bindLocked = status.running,
                            modelSummary = pillSummary(),
                            onOpenModelPicker = source?.modelPickerData?.let { { System.out.println("[qa-debug] pill clicked, pickerData!=null"); showModelPicker = true } },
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
                                    System.out.println("[qa-debug] source changed: $prefer")
                                    preferOnDevice.value = prefer
                                    context.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
                                        .edit().putBoolean("routing.preferOnDevice", prefer).apply()
                                },
                                onDeviceModelSelected = { dir ->
                                    source.onDeviceModelSelected?.invoke(dir)
                                    preferOnDevice.value = true
                                    selectedDeviceDir = dir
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
                // —— 会话删除确认卡（抽屉长按双闸之二：不可逆破坏性操作禁直删）——
                deleteTarget?.let { meta ->
                    AlertDialog(
                        onDismissRequest = { deleteTarget = null },
                        title = { Text("删除会话") },
                        text = {
                            Text(
                                text = deleteSessionNotice(meta.title),
                                style = TextStyle(fontSize = Fsz.note),
                            )
                        },
                        dismissButton = {
                            TextButton(onClick = { deleteTarget = null }) { Text("取消") }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val target = meta
                                deleteTarget = null
                                scope.launch {
                                    // 保真A｜1：删除（删当前 = 内核态回懒建态 + 轨道焚）。
                                    val ok = source?.deleteSession(
                                        target.id,
                                        TrackEntryCodecBridge.encodeTrack(status.flushedTracks),
                                    ) ?: false
                                    if (ok) {
                                        if (currentId == target.id) status.resetForSession()
                                        conversations = source?.conversations() ?: conversations
                                        currentId = source?.currentId()
                                        currentTitle = source?.currentTitle() ?: "GoodHub"
                                    } else {
                                        onFlash("删除失败（编排桥未接入或文件缺席）")
                                    }
                                }
                            }) { Text("删除", color = tDanger()) }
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

/** 非 Composable 位可用的 token 取值助手（悬浮钮/确认卡共用）。 */
@Composable
private fun tCardRadius(): Float = LocalConsoleTokens.current.cardRadius

@Composable
private fun tHairline(): Color = LocalConsoleTokens.current.hairline

@Composable
private fun tL1Info(): Color = LocalConsoleTokens.current.l1Info

@Composable
private fun tTerminalMuted(): Color = LocalConsoleTokens.current.terminalMuted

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

