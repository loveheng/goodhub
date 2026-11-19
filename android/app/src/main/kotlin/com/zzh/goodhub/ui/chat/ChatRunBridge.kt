package com.zzh.goodhub.ui.chat

import goodhub.core.loop.AgentLoopEvent
import goodhub.core.loop.LoopFinished
import goodhub.core.loop.LoopTextDelta
import goodhub.core.loop.LoopToolCallFinished
import goodhub.core.loop.LoopToolCallStarted
import goodhub.core.track.CallCardPhase
import goodhub.core.track.TrackCall
import goodhub.core.track.TrackNote
import goodhub.core.track.TrackNoticeCategory
import goodhub.core.track.TrackUser
import com.zzh.goodhub.ui.primitives.CapsuleTone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 聊天页编排桥（native-migration 聊天批⑥，chat_run_orchestrator/
 * chat_send_use_case 的 Kotlin 对位最小可跑面）：把 [ChatPageUiSource] 发送链
 * 接到 :core AgentLoop（引擎 + 执行链经 mcpbridge McpRuntimeAssembler 装配），
 * Loop 事件流映射到轨道三件事（窗口角色）。
 *
 * 事件→轨道映射（chat-interaction §2 子集）：
 * - LoopTextDelta → 流式文本缓冲（40ms 节拍，保序铁律在 controller 内建）；
 * - LoopToolCallStarted → TrackCall 插卡（running 相位）；
 * - LoopToolCallFinished → patch 终态（success/failed + 结果全文）；
 * - LoopFinished → endRun + done 相位 + 完成通告。
 *
 * 记忆内核/冷热分层/slot 写回/混合路由编排（orchestrator 全量面）随 P5 收口批
 * 接线——当前桥走 AgentLoop 直连最小环（文本轮 + 工具轮可见）。
 */

/** AgentLoop 事件面注入位（Run 执行器：装配 + run + abort 归编排核）。 */
interface ChatRunExecutor {
    /** 执行一轮：阻塞至 Run 收口（EOS/步数墙/中止），事件按序回放。 */
    fun run(systemPrompt: String, userPrompt: String, sink: ChatStatusController): List<AgentLoopEvent>

    /** 中止在途 Run（幂等）。 */
    fun abort()
}

/** 聊天页编排桥（[ChatPageUiSource] 生产实现骨架）。 */
class ChatRunBridge(
    private val executor: ChatRunExecutor?,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main),
) : ChatPageUiSource {

    private val systemPrompt =
        "你是 GoodHub 宿主助手，调度已挂载服务与宿主能力完成用户任务。" +
            "任务能直接回答的直接以自然语言回答，不强行调用工具；" +
            "只读工具会静默执行，写操作需用户在确认卡批准；用户偏好可写入宿主记忆" +
            "（只记稳定事实，禁记临时数据），回答使用中文。"

    private val _conversations = mutableListOf<ConversationMetaUi>()
    private var _currentId: String? = null

    /** 活跃 Run 的活动工具卡（Started 插卡 / Finished patch 同引用）。 */
    private var activeCall: TrackCall? = null

    override suspend fun conversations(): List<ConversationMetaUi> = _conversations.toList()

    override suspend fun currentId(): String? = _currentId

    override suspend fun currentTitle(): String? =
        _conversations.firstOrNull { it.id == _currentId }?.title ?: "GoodHub"

    override fun send(prompt: String, sink: ChatStatusController) {
        val exec = executor ?: return
        scope.launch {
            // Run 起步一次性收口：运行态 + connecting 相位 + 计时起点 + 自动跟随。
            currentRun = sink.beginRun(System.currentTimeMillis())
            // 用户轮次插卡（发送即插）。
            sink.addEntry(TrackUser(prompt))
            val events = exec.run(systemPrompt, prompt, sink)
            events.forEach { apply(it, sink) }
            // Run 收尾：endRun 内建刷盘（≤40ms 缓冲残余立即落地）。
            sink.endRun()
            sink.setPill("done", CapsuleTone.l1)
        }
    }

    override fun abort() {
        executor?.abort()
    }

    /** Loop 事件 → 轨道映射（保序铁律由 controller 内建：非文本入轨前先刷缓冲）。 */
    private fun apply(event: AgentLoopEvent, sink: ChatStatusController) {
        when (event) {
            is LoopTextDelta -> sink.appendStreamText(event.text, runOf())
            is LoopToolCallStarted -> {
                val call = TrackCall(event.call.name).also { activeCall = it }
                sink.addEntry(call)
            }
            is LoopToolCallFinished -> {
                activeCall?.patch(
                    phase = if (event.result.isError) CallCardPhase.failed else CallCardPhase.success,
                    resultText = event.result.content,
                )
            }
            is LoopFinished -> {
                sink.setPill("done", CapsuleTone.l1)
                sink.addEntry(TrackNote(K_TASK_DONE_NOTE, danger = false, category = TrackNoticeCategory.process))
            }
            else -> { /* LoopToolProgress：进度帧只推进 StuckWatcher，不进轨道 */ }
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
