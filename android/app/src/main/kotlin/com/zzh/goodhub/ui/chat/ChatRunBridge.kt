package com.zzh.goodhub.ui.chat

import goodhub.core.loop.AgentLoopEvent
import goodhub.core.loop.LoopFinished
import goodhub.core.loop.LoopTextDelta
import goodhub.core.loop.LoopThinkingDelta
import goodhub.core.loop.LoopToolCallFinished
import goodhub.core.loop.LoopToolCallStarted
import goodhub.core.memory.MemoryStoreView
import goodhub.core.memory.WorkspaceStateStoreView
import goodhub.core.memory.WorkspaceStreamFilter
import goodhub.core.track.CallCardPhase
import goodhub.core.track.TrackCall
import goodhub.core.track.TrackNote
import goodhub.core.track.TrackNoticeCategory
import goodhub.core.track.TrackThinking
import goodhub.core.track.TrackUser
import com.zzh.goodhub.chat.ChatRunOrchestratorKt
import com.zzh.goodhub.chat.ChatSessionServiceKt
import com.zzh.goodhub.chat.ConversationMetaKt
import com.zzh.goodhub.chat.RouterView
import com.zzh.goodhub.ui.primitives.CapsuleTone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 聊天页编排桥（native-migration 聊天批⑥ + P5｜1b，chat_run_orchestrator/
 * chat_send_use_case 的 Kotlin 对位最小可跑面）：把 [ChatPageUiSource] 发送链
 * 接到 :core AgentLoop（引擎 + 执行链经 mcpbridge McpRuntimeAssembler 装配），
 * Loop 事件流映射到轨道三件事（窗口角色）。
 *
 * P5｜1b 贯通：send 链经 [ChatRunOrchestratorKt.plan] 组装（In-band 提取面 +
 * 记忆冷热分层 systemTail + 静态前缀 + maskTool）→ executor.run → 事件映射 →
 * Run 收尾（writebackSlot + persistCurrent 存证 + markRunEnded TTL 起点）。
 *
 * 事件→轨道映射（chat-interaction §2 子集）：
 * - LoopTextDelta → 流式文本缓冲（40ms 节拍，保序铁律在 controller 内建）；
 * - LoopToolCallStarted → TrackCall 插卡（running 相位）；
 * - LoopToolCallFinished → patch 终态（success/failed + 结果全文）；
 * - LoopFinished → endRun + done 相位 + 完成通告。
 */

/** AgentLoop 事件面注入位（Run 执行器：装配 + run + abort 归编排核）。 */
interface ChatRunExecutor {
    /** 执行一轮：阻塞至 Run 收口（EOS/步数墙/中止），事件按序回放。 */
    fun run(systemPrompt: String, userPrompt: String, sink: ChatStatusController): List<AgentLoopEvent>

    /** 中止在途 Run（幂等）。 */
    fun abort()

    /** ToolResult 回填（轮间 transcript 配对：Assistant(toolCalls) → ToolResult*）。 */
    fun appendToolResult(call: goodhub.core.loop.ToolCall, result: goodhub.core.loop.ToolResult) {}
}

/** 编排依赖注入位（记忆/路由/会话持久化；null 面 = 降级渲染态）。 */
data class ChatRunDeps(
    val memoryStore: MemoryStoreView,
    val wsStates: WorkspaceStateStoreView?,
    val router: RouterView,
)

/** 聊天页编排桥（[ChatPageUiSource] 生产实现骨架）。 */
class ChatRunBridge(
    private val executor: ChatRunExecutor?,
    private val deps: ChatRunDeps? = null,
    private val sessionService: ChatSessionServiceKt? = null,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main),
    /** Run 期前台保活回调（true=运行开始 / false=运行收口）：宿主接 run 级 FGS，
     *  保后台路网络/线程不被 ROM 管控（freezer/Thanox）挂起——2026-11-20 真机
     *  实证：无 FGS 时后台轮云连接恒 ECONNABORTED，L2 全屏呼叫路全阻。 */
    private val runKeepAlive: ((Boolean) -> Unit)? = null,
    /** 模型药丸摘要 + 面板数据 + 云端引擎切换回调（保真A｜2：null = 不挂面板）。 */
    override val modelSummary: String? = null,
    override val modelPickerData: ModelPickerData? = null,
    override val onCloudEngineSelected: ((String) -> Unit)? = null,
    override val onDeviceModelSelected: ((String) -> Unit)? = null,
    /** 任务账本存储（保真B｜1c 账本件：LoopToolCallFinished 记账；null = 不记）。 */
    private val taskLedger: com.zzh.goodhub.mcpbridge.TaskLedgerStore? = null,
    /** 本地插件运行时（会话接线批：绑定上下文投影读快照——单一 owner 只读面）。 */
    private val pluginRuntime: com.zzh.goodhub.mcpbridge.LocalPluginRuntime? = null,
    /** 远程端点运行时（接线③：弹层 privEndpoints 选项投影源）。 */
    private val remoteRuntime: com.zzh.goodhub.mcpbridge.RemoteServerRuntime? = null,
) : ChatPageUiSource {

    private val systemPrompt =
        "你是 GoodHub 宿主助手，调度已挂载服务与宿主能力完成用户任务。" +
            "任务能直接回答的直接以自然语言回答，不强行调用工具；" +
            "只读工具会静默执行，写操作需用户在确认卡批准；用户偏好可写入宿主记忆" +
            "（只记稳定事实，禁记临时数据），回答使用中文。"

    private val orchestrator = ChatRunOrchestratorKt()

    private val _conversations = mutableListOf<ConversationMetaKt>()
    private var _currentId: String? = null

    /** 活跃 Run 的活动工具卡（Started 插卡 / Finished patch 同引用）。 */
    private var activeCall: TrackCall? = null
    /** 思考卡（每 Run 一个：reasoning delta 跨轮累积到同一张可折叠卡）。 */
    private var activeThinking: TrackThinking? = null

    /** D4 卡死判定（保真A｜2 接线：原逻辑完备零实例）。 */
    private val stuckWatcher = StuckWatcher(
        onStuck = {
            activeSink?.addEntry(
                TrackNote(
                    "任务疑似卡死（长时间无进展）。可点停止中止；写操作半程悬挂不自动中止（安全侧）。",
                    danger = true,
                    category = TrackNoticeCategory.process,
                ),
            )
        },
    )

    /** 在途 Run 的 sink 引用（stuckWatcher 回调消费面）。 */
    private var activeSink: ChatStatusController? = null

    override suspend fun conversations(): List<ConversationMetaUi> {
        // 保真A｜1：会话列表真数据源（ChatSessionServiceKt.list 投影，updatedAt 倒序）。
        val svc = sessionService
        if (svc != null) {
            svc.refresh()
            _conversations.clear()
            _conversations.addAll(svc.conversations)
        }
        return _conversations.map {
            ConversationMetaUi(id = it.id, title = it.title, updatedAt = it.updatedAt, messageCount = it.messageCount)
        }
    }

    override suspend fun currentId(): String? = sessionService?.currentId ?: _currentId

    override suspend fun currentTitle(): String? {
        sessionService?.currentTitle?.takeIf { it.isNotEmpty() }?.let { return it }
        return _conversations.firstOrNull { it.id == _currentId }?.title ?: "GoodHub"
    }

    // —— 会话生命周期（保真A｜1：ChatSessionServiceKt 生产装配）——

    override suspend fun newSession(trackJson: List<Map<String, Any?>>, draft: String?) {
        val svc = sessionService ?: return
        svc.persistIfAny(trackJson, draft)
        svc.resetSession()
        _currentId = null
        recentTurns.clear() // ①：跨会话防串味
    }

    override suspend fun loadSession(
        id: String,
        trackJson: List<Map<String, Any?>>,
        draft: String?,
    ): SessionRestoreUi? {
        val svc = sessionService ?: return null
        svc.persistIfAny(trackJson, draft)
        recentTurns.clear() // ①：载入切会话即清（跨会话防串味；历史回放随会话快照批接线）
        val snap = svc.loadSnapshot(id) ?: return null
        svc.adoptSnapshot(snap)
        _currentId = svc.currentId
        return SessionRestoreUi(
            tracks = TrackEntryCodecBridge.decodeTrack(snap.track),
            draft = snap.draft,
        )
    }

    override suspend fun deleteSession(id: String, trackJson: List<Map<String, Any?>>): Boolean {
        val svc = sessionService ?: return false
        val wasCurrent = svc.currentId == id
        val ok = svc.delete(id)
        if (wasCurrent) {
            svc.resetSession()
            _currentId = null
        }
        return ok
    }

    override suspend fun renameSession(id: String, title: String): Boolean =
        sessionService?.rename(id, title) ?: false

    override suspend fun restoreLatest(): SessionRestoreUi? {
        val svc = sessionService ?: return null
        svc.refresh()
        // 恢复目标：显式当前指针缺席（进程重启后 Archive 指针不持久）→ 回退
        // updatedAt 最新的会话——与主流聊天应用「重开显示上次对话」语义一致。
        val id = svc.currentId
            ?: svc.conversations.maxByOrNull { it.updatedAt }?.id
            ?: return null
        val snap = svc.loadSnapshot(id) ?: return null
        svc.adoptSnapshot(snap)
        _currentId = svc.currentId
        return SessionRestoreUi(
            tracks = TrackEntryCodecBridge.decodeTrack(snap.track),
            draft = snap.draft,
        )
    }

    // —— 会话绑定面（会话接线批：挂载菜单弹层 + composer 状态带真数据）——

    override suspend fun sessionBindContext(): SessionBindContextUi? {
        val svc = sessionService ?: return null
        val snapshot = pluginRuntime?.snapshot()
        val summaries = snapshot?.summaries ?: emptyMap()
        val titles = snapshot?.titles ?: emptyMap()
        val remote = remoteRuntime?.snapshot()
        return SessionBindContextUi(
            bound = svc.session.activePrivateServerId,
            plugins = summaries.map { (id, summary) ->
                SessionBindOption(id = id, title = titles[id] ?: id, subtitle = summary)
            },
            remoteEndpoints = (remote?.summaries ?: emptyMap()).map { (id, summary) ->
                SessionBindOption(
                    id = id,
                    title = remote?.titles?.get(id) ?: id,
                    subtitle = summary,
                )
            },
            defaultId = snapshot?.defaultPrivateId ?: remote?.defaultPrivateId,
        )
    }

    override suspend fun bindSessionServer(
        id: String?,
        trackJson: List<Map<String, Any?>>,
        draft: String?,
    ): Boolean {
        val svc = sessionService ?: return false
        // 内核三态绑定（ConversationSession.bindPrivateServer 原值透传）+ 保底落盘
        // （无当前会话 = 懒建前绑定：内核态即真相，persistIfAny 早退口径兜底）。
        svc.session.bindPrivateServer(id)
        svc.persistIfAny(trackJson, draft)
        return true
    }

    /** ① 跨轮历史（进程内会话续接面）：最近数轮 user/assistant 文本，预算收敛
     *  （各 500 字、总量 8 条）。新会话/载入会话即清空——载入不回放历史为已知
     *  限制（防跨会话串味，回放随会话快照批再接线）。 */
    private val recentTurns = ArrayDeque<Pair<String, String>>()

    private fun pushTurn(role: String, text: String) {
        recentTurns.addLast(role to text.take(500))
        while (recentTurns.size > 8) recentTurns.removeFirst()
    }

    private fun renderHistory(): String =
        recentTurns.joinToString("\n\n") { (role, text) -> "[$role] $text" }

    override fun send(prompt: String, sink: ChatStatusController) {
        val exec = executor ?: return
        scope.launch {
            // Run 起步一次性收口：运行态 + connecting 相位 + 计时起点 + 自动跟随。
            activeSink = sink
            currentRun = sink.beginRun(System.currentTimeMillis())
            activeThinking = null
            // 会话懒建（保真A｜1：首个任务起 ensureCurrent 落盘，标题取首行 20 字）。
            sessionService?.let { svc ->
                svc.ensureCurrent(prompt)
                _currentId = svc.currentId
            }
            // 用户轮次插卡（发送即插）。
            sink.addEntry(TrackUser(prompt))
            // —— P5｜1b 编排 plan 组装（记忆内核接线 + 冷热分层 + 静态前缀）——
            var systemPrompt = systemPrompt
            var workspaceFilter = goodhub.core.memory.WorkspaceStreamFilter()
            val deps = deps
            if (deps != null) {
                val plan = orchestrator.plan(
                    router = deps.router,
                    memoryStore = deps.memoryStore,
                    wsStates = deps.wsStates,
                    conversationId = _currentId ?: "",
                    transcriptText = prompt,
                    transcriptRounds = 0,
                    recentHistory = renderHistory(),
                    baseSystemPrompt = systemPrompt,
                    onCapsule = { key, value, action, scope, _ ->
                        sink.addEntry(
                            goodhub.core.track.TrackMemoryCapsule(key = key, value = value),
                        )
                        // 撤销回调挂载归窗口（TrackMemoryCapsule.onUndo 经桥面回填）。
                        if (action == "remove") {
                            sink.addEntry(
                                TrackNote("已撤销记忆：$key", danger = false, category = TrackNoticeCategory.process),
                            )
                        }
                    },
                    onWriteFailure = { key, scope ->
                        sink.addEntry(
                            TrackNote(
                                "记忆写入失败：$key",
                                danger = true,
                                category = TrackNoticeCategory.error,
                            ),
                        )
                    },
                    // 结构化段剥离 FSM（onText 经 plan 构造期注入）：模型尾段
                    // workspace_update 直通流文本（不闪烁在气泡）。
                    onText = { delta -> sink.appendStreamText(delta, runOf()) },
                )
                systemPrompt = plan.systemPrompt + plan.memSection +
                    (plan.contextFooter?.let { "\n\n$it" } ?: "")
                workspaceFilter = plan.workspaceFilter
                plan.slotNotice?.let {
                    sink.addEntry(TrackNote(it, danger = true, category = TrackNoticeCategory.fact))
                }
            }
            // ①：本轮用户消息入跨轮历史（在 plan 组装之后——renderHistory 不含本轮）。
            pushTurn("user", prompt)
            // 发送边界消毒（§9.3 防注入：用户输入 `<` 全量转义）。
            val sanitized = WorkspaceStreamFilter.escapeUserTag(prompt)
            // 云路 HTTP 为阻塞语义：NetworkOnMainThreadException（真机 FATAL 实证）
            // → run 切 IO 线程，事件回放回主线程（Compose 重组安全面）。
            // DEGRADE: 引擎/传输异常降级为轨道错误卡 + failed 胶囊，禁穿透协程
            // FATAL 崩宿主（DNS 瞬断 UnknownHostException 实证 2026-11-20）。
            val events = try {
                // Run 期前台保活：后台/息屏路依赖（GateDelegate 全屏呼叫路前置条件）。
                runKeepAlive?.invoke(true)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    exec.run(systemPrompt, sanitized, sink)
                }
            } catch (e: Exception) {
                android.util.Log.w("ChatRunBridge", "[DEGRADE] run failed: $e")
                sink.addEntry(
                    TrackNote(
                        "推理失败：${e.message ?: e.javaClass.simpleName}",
                        danger = true,
                        category = TrackNoticeCategory.error,
                    ),
                )
                emptyList()
            } finally {
                stuckWatcher.stop()
                runKeepAlive?.invoke(false)
            }
            events.forEach { apply(it, sink, workspaceFilter) }
            // ①：本轮最终回复入跨轮历史（下一轮 plan 注入；失败轮空 events 不记）。
            (events.lastOrNull { it is LoopFinished } as? LoopFinished)?.let { fin ->
                if (fin.text.isNotBlank()) pushTurn("assistant", fin.text)
            }
            // Run 收尾：endRun 内建刷盘（≤40ms 缓冲残余立即落地）。
            sink.endRun()
            sink.setPill(
                if (events.isEmpty()) "failed" else "done",
                if (events.isEmpty()) CapsuleTone.l2 else CapsuleTone.l1,
            )
            // —— P5｜1b Run 收尾三件：slot 写回 + 会话存证 + TTL 起点 ——
            // 存证独立于 deps 闸门（保真A｜1 修复：原 `deps != null &&` 误闸导致
            // 生产装配面持久化从未执行——抽屉恒空的另一半根因）。
            val depsNotNull = deps
            val svc = sessionService
            if (svc != null) {
                svc.persistIfAny(TrackEntryCodecBridge.encodeTrack(sink.flushedTracks))
            }
            if (depsNotNull != null && svc != null) {
                orchestrator.writebackSlot(depsNotNull.router, sessionFor())
                orchestrator.markRunEnded()
            }
        }
    }

    override fun abort() {
        executor?.abort()
    }

    /** 会话内核态（懒建：首个任务起经 archive.ensureCurrent 落盘）。 */
    private fun sessionFor(): goodhub.core.session.ConversationSession = sessionService!!.session

    /** Loop 事件 → 轨道映射（保序铁律由 controller 内建：非文本入轨前先刷缓冲）。 */
    private fun apply(event: AgentLoopEvent, sink: ChatStatusController, filter: WorkspaceStreamFilter) {
        when (event) {
            is LoopTextDelta -> sink.appendStreamText(event.text, runOf())
            is LoopThinkingDelta -> {
                // 思考轨（reasoning_content 展示 only）：每 Run 一个可折叠思考卡，delta 累积。
                val t = activeThinking
                if (t == null) {
                    val created = TrackThinking(event.text)
                    activeThinking = created
                    sink.addEntry(created)
                } else {
                    t.append(event.text)
                }
            }
            is LoopToolCallStarted -> {
                // tool-call 轮结算挂用（§3.3 中止规则）：清缓冲 + 禁止本段提交。
                filter.cancelCommit()
                val call = TrackCall(event.call.name).also { activeCall = it }
                sink.addEntry(call)
                stuckWatcher.start()
            }
            is LoopToolCallFinished -> {
                activeCall?.patch(
                    phase = if (event.result.isError) CallCardPhase.failed else CallCardPhase.success,
                    resultText = event.result.content,
                )
                // 任务账本记账（保真B｜1c：serverId 归因走前缀解析，宿主工具归 host）。
                taskLedger?.append(
                    com.zzh.goodhub.mcpbridge.TaskLedgerStore.Entry(
                        atMs = System.currentTimeMillis(),
                        serverId = goodhub.core.tool.parsePrefixedToolName(event.call.name)?.first ?: "host",
                        serverName = null,
                        action = "工具调用",
                        itemId = event.call.id,
                        ok = !event.result.isError,
                        reason = event.result.content.take(160),
                    ),
                )
                // 轮间 transcript 回填已改由 Loop 轮内 onToolResult 即时承担
                // （2026-11-21 验收③修：run 返回后重放补挂对多轮同步 Loop 是迟到写入，
                // 下一轮 send 前缺 ToolResult——重放只管 UI 轨道与账本）。
            }
            is LoopFinished -> {
                sink.setPill("done", CapsuleTone.l1)
                sink.addEntry(TrackNote(K_TASK_DONE_NOTE, danger = false, category = TrackNoticeCategory.process))
            }
            else -> {
                // LoopToolProgress：进度帧推进 StuckWatcher（30s 窗口重置），不进轨道。
                stuckWatcher.onProgressFrame()
            }
        }
    }

    /** Run 归属令牌：桥面单 Run 语义——beginRun 发号（跨会话单调递增），
     * 事件回放期归属当前 Run（跨轮另起气泡在机制内派生）。 */
    private var currentRun: ChatRunId? = null

    private fun runOf(): ChatRunId {
        currentRun?.let { return it }
        return ChatRunId(0).also { currentRun = it }
    }
}

/** TrackEntry → JSON 编码桥（轨道存证边界；controller 侧零 track 包耦合）。 */
object TrackEntryCodecBridge {
    fun encodeTrack(tracks: List<goodhub.core.track.TrackEntry>): List<Map<String, Any?>> =
        goodhub.core.track.TrackEntryCodec.encode(tracks).map { obj ->
            obj.entrySet().associate { it.key to it.value as? Any }
        }

    /** JSON → TrackEntry 解码桥（会话恢复面消费，保真A｜1）。 */
    fun decodeTrack(raw: List<Any?>): List<goodhub.core.track.TrackEntry> =
        goodhub.core.track.TrackEntryCodec.decode(raw)
}
