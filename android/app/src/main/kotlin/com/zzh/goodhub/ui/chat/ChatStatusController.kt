package com.zzh.goodhub.ui.chat

import goodhub.core.track.TrackEntry
import goodhub.core.track.TrackMemoryCapsule
import goodhub.core.track.TrackNote
import goodhub.core.track.TrackNoticeCategory
import goodhub.core.track.TrackText
import com.zzh.goodhub.ui.primitives.CapsuleTone
import com.zzh.goodhub.ui.primitives.StreamTextBuffer

/**
 * chat_page 状态与副作用收敛件（对位 lib/ui/chat_status_controller.dart，
 * window-slim P1-B/C/D 二轮下沉）。
 *
 * 把散落在 ChatPage 的三类职责收口到一处，与 UI 渲染解耦：
 * - **状态带（B）**：pill 标签/相位、运行态、已耗时起点、自动跟随标志——经
 *   [statusListenable] 仅状态带 + 底部输入集群局部重建；
 * - **轨道列表（B）**：结构性变更（增/删/清）经 [tracksListenable] 仅双轨流重建，
 *   条目内部细粒度刷新由条目自身承担（C：TrackText/TrackCall 自管）；
 * - **副作用（D）**：滚动锚定、会话切换生命周期（resetForSession）。
 *
 * 双监听切分是「状态流转/UI 分离」的关键：pill/elapsed 高频变更不牵连轨道列表
 * 重建，轨道新增/删除也不牵连底部输入集群。
 *
 * **流式文本缓冲（stream-perf §3）**：delta 经 40ms 节拍批量刷盘；保序铁律——
 * **任何非文本条目入轨（addEntry）前必须先刷空文本缓冲**。否则缓冲期内到达的
 * 尾帧会被同步入轨的 note/工具卡/错误卡甩到后面（真机实证：「✓ 任务完成」插到
 * 回复正文中间，尾帧另起气泡落到标记之后）。
 */
class ChatStatusController {

    // —— 状态带（statusListenable）—————————————————————————————
    var pillLabel: String = "idle"
        private set
    var pillTone: CapsuleTone = CapsuleTone.idle
        private set
    var running: Boolean = false
        private set
    var runStartedAtMs: Long? = null
        private set
    var autoFollow: Boolean = true
        private set

    /** 离底期间新增的条目数（P1-10：浮钮计数判别是否有新内容）。纯视图态，随会话重置清零。 */
    var missedSinceDetach: Int = 0
        private set

    /** Run 发号器（逐 Run 递增，跨会话不复用——切会话不得复用旧令牌）。 */
    private var runSeq: Int = 0

    private val statusListeners = mutableListOf<() -> Unit>()
    private val tracksListeners = mutableListOf<() -> Unit>()

    /** 状态带变更端口：pill/运行态/已耗时/自动跟随变化 → 仅状态带与输入集群重建。 */
    fun statusListenable(listener: () -> Unit) {
        statusListeners.add(listener)
    }

    /** 轨道列表结构性变更端口：增/删/清 → 仅双轨流重建（条目内部刷新另走自管）。 */
    fun tracksListenable(listener: () -> Unit) {
        tracksListeners.add(listener)
    }

    private fun notifyStatus() = statusListeners.forEach { it() }
    private fun notifyTracks() = tracksListeners.forEach { it() }

    fun setPill(label: String, tone: CapsuleTone) {
        if (pillLabel == label && pillTone == tone) return
        pillLabel = label
        pillTone = tone
        notifyStatus()
    }

    fun setRunning(v: Boolean) {
        if (running == v) return
        running = v
        notifyStatus()
    }

    fun setRunStartedAt(v: Long?) {
        if (runStartedAtMs == v) return
        runStartedAtMs = v
        notifyStatus()
    }

    fun setAutoFollow(v: Boolean) {
        if (autoFollow == v) return
        autoFollow = v
        // 回到自动跟随（用户滚回底部 / 点「回到最新」）即清零未读计数——两件事
        // 同一个语义站位（见 missedSinceDetach）。
        if (autoFollow) missedSinceDetach = 0
        notifyStatus()
    }

    /** Run 起步一次性收口：运行态 + connecting 相位 + 已耗时起点 + 恢复自动跟随。
     * 返回本次 Run 的**归属令牌**（文本气泡的跨轮边界据此派生——令牌由状态机发号）。 */
    fun beginRun(startedAt: Long): ChatRunId {
        val id = ChatRunId(++runSeq)
        running = true
        pillLabel = "connecting"
        pillTone = CapsuleTone.l1
        // A07（review-fix-2026-10）：直写 autoFollow 须与 setAutoFollow 同口径——
        // 清未读计数（原残留旧值，离底徽标跨轮累加）。
        autoFollow = true
        missedSinceDetach = 0
        runStartedAtMs = startedAt
        notifyStatus()
        return id
    }

    /** Run 收尾：仅落运行态与计时（相位由调用处显式 setPill 决定，如 done/failed）。
     * 内建刷盘：Run 边界由状态机收口——收尾时刻的 ≤40ms 缓冲残余立即落地。 */
    fun endRun() {
        streamBuf.flush()
        running = false
        runStartedAtMs = null
        notifyStatus()
    }

    // —— 轨道列表（tracksListenable）—————————————————————————————
    val tracks = mutableListOf<TrackEntry>()

    fun addEntry(entry: TrackEntry) {
        // 保序铁律（stream-perf §3）：非文本条目入轨前先刷空文本缓冲。
        streamBuf.flush()
        // 通告按三分路由：错误类回对话流内联、事实类进账本单槽、过程类不收纳。
        if (entry is TrackNote) {
            routeNotice(entry)
            return
        }
        // 气泡边界派生：任何入轨的非文本条目 = 阅读流块级打断 → 关闭活动文本段。
        if (entry !is TrackText) closeTextSegment()
        tracks.add(entry)
        // P1-10：脱离跟随期间入轨 = 用户还没看到的条目（浮钮据此显示未读计数）。
        if (!autoFollow) missedSinceDetach++
        notifyTracks()
    }

    /** 本会话轨道是否存在记忆胶囊（悬浮 ≡ 按钮的显隐依据）。 */
    val hasMemoryCapsules: Boolean
        get() = tracks.any { it is TrackMemoryCapsule }

    fun addEntries(entries: List<TrackEntry>) {
        // A08（review-fix-2026-10）：与 addEntry 同守保序铁律——批量入轨前先刷空。
        streamBuf.flush()
        // 还原口径须与在线口径一致：按分类路由——错误类留阅读轨内联、事实类进
        // 账本单槽、过程类丢弃不收纳，否则一恢复历史会话就退回旧口径刷屏。
        val kept = mutableListOf<TrackEntry>()
        val factNotes = mutableListOf<TrackNote>()
        for (e in entries) {
            if (e is TrackNote) {
                when (e.category) {
                    TrackNoticeCategory.error -> {
                        kept.add(e) // 错误内联阅读轨
                        if (e.danger) sessionHadDanger = true
                    }
                    TrackNoticeCategory.process -> { /* 过程类不收纳：丢弃 */ }
                    TrackNoticeCategory.fact -> {
                        factNotes.add(e) // 事实进账本单槽
                        if (e.danger) sessionHadDanger = true
                    }
                }
            } else {
                kept.add(e)
            }
        }
        tracks.addAll(kept)
        // 恢复快照 = 轨道整体替换 → 活动文本段随之关闭（后续 delta 另起气泡）。
        closeTextSegment()
        factNotes.forEach {
            latestFactNotice = it // 单槽：仅留最后一条事实
            factNoticeCount++
        }
        notifyTracks()
    }

    fun removeWhere(predicate: (TrackEntry) -> Boolean) {
        tracks.removeAll(predicate)
        // 事实类单槽账本同步出账：撤下即从未发生过。
        if (latestFactNotice?.let(predicate) == true) latestFactNotice = null
        notifyTracks()
    }

    // —— 本轮记录：事实类单槽账本（2026-10-31 后续治理）——
    /** 本会话**最新一份**事实类通告——AppBar「本轮记录」面板的数据源。
     * 生命周期 = 会话级（resetForSession/clearTracks 随轨焚）。 */
    var latestFactNotice: TrackNote? = null
        private set

    /** 事实类通告累计发生次数（面板标题展示「共 N 次」）。 */
    var factNoticeCount: Int = 0
        private set

    /** 本会话是否出现过危险通告（§6 双通道：入口配色之外另有 tooltip/文案明示）。 */
    var hasDangerNotice: Boolean = false
        private set
    private var sessionHadDanger = false

    /** 通告快照（只读）：事实类单槽——空或仅含最新一份。 */
    val sessionNotices: List<TrackNote>
        get() = latestFactNotice?.let { listOf(it) } ?: emptyList()

    /** 通告三分路由：错误类入阅读轨、事实类进单槽账本、过程类不收纳。 */
    private fun routeNotice(note: TrackNote) {
        when (note.category) {
            TrackNoticeCategory.error -> {
                // 错误回对话流内联：发生当场即见，不被后到的良性事实覆盖吞掉。
                tracks.add(note)
                if (!autoFollow) missedSinceDetach++
                if (note.danger) sessionHadDanger = true
            }
            TrackNoticeCategory.process -> {
                // 过程类不收纳：瞬态展示由页面层拦截转瞬态 pill，本件零存储。
                if (note.danger) sessionHadDanger = true // 过程危险仍记告警档（极少）
                return
            }
            TrackNoticeCategory.fact -> {
                // 事实类单槽覆盖式入账：同文案重复轮次只留最新一份。
                latestFactNotice = note
                factNoticeCount++
                if (note.danger) sessionHadDanger = true
            }
        }
        notifyTracks()
    }

    fun clearTracks() {
        if (tracks.isEmpty() && latestFactNotice == null && factNoticeCount == 0) return
        tracks.clear()
        latestFactNotice = null // 记录随轨焚（同会话轨道一并弃）
        factNoticeCount = 0
        hasDangerNotice = false
        sessionHadDanger = false
        notifyTracks()
    }

    /** 会话切换/重置：清轨道 + 复位状态带到 idle + 复位自动跟随（D：生命周期归拢）。
     * 流控残余先刷盘（落旧轨随 clear 一并弃）——禁直接丢缓冲：节拍定时器迟到的
     * flush 会把旧会话尾帧写进新会话轨道。 */
    fun resetForSession() {
        streamBuf.flush()
        activeTextEntry = null
        activeTextRun = null // 归属令牌随会话焚（新会话新令牌，不复用）
        pendingTextRun = null
        tracks.clear()
        latestFactNotice = null // 事实留痕随会话焚（记录 = 本轮口径）
        factNoticeCount = 0
        hasDangerNotice = false
        sessionHadDanger = false
        claimedNotices.clear() // 会话级通告记账随会话焚（新会话可重告）
        missedSinceDetach = 0 // 未读计数随会话焚
        pillLabel = "idle"
        pillTone = CapsuleTone.idle
        running = false
        runStartedAtMs = null
        autoFollow = true
        notifyStatus()
        notifyTracks()
    }

    // —— 会话级通告去重（P0-3 降噪）——————————————————————
    /** 已通告过的主题键集合（同会话内同一语义只通告一次）。视图态，随会话清账。 */
    private val claimedNotices = mutableSetOf<String>()

    /** 申领一次通告额度：true = 本会话尚未说过（可入轨）。键须随内容变。 */
    fun claimSessionNotice(key: String): Boolean = claimedNotices.add(key)

    // —— 流式文本（stream-perf §3）———————————————————————————
    private val streamBuf = StreamTextBuffer()

    /** 活动文本条目（自管重绘）+ 归属 Run 令牌：气泡边界由状态机派生——
     * ① Run 归属（跨轮必另起气泡）② 轨道结构（块级条目入轨即关闭本段）。 */
    private var activeTextEntry: TrackText? = null
    private var activeTextRun: ChatRunId? = null

    /** 刷盘时待归属的 Run 令牌（add 时记账，flush 时判定）。 */
    private var pendingTextRun: ChatRunId? = null

    /** delta 入池（40ms 节拍批量刷盘）。[run] = 归属 Run 令牌。dispose 后静默丢弃。 */
    fun appendStreamText(delta: String, run: ChatRunId) {
        if (pendingTextRun != run && streamBuf.hasPending) {
            streamBuf.flush() // Run 切换：上一 Run 残余先刷进其条目，保序
        }
        pendingTextRun = run
        streamBuf.add(delta)
    }

    /** 强制刷盘（Run 收尾/中止/异常三路径 + 快照读路径）：残余立即落地。 */
    fun flushStreamText() = streamBuf.flush()

    /** 关闭活动文本段（下一段正文另起气泡）：块级条目入轨即调用。 */
    private fun closeTextSegment() {
        activeTextEntry = null
    }

    /** 轨道快照读取（读即刷盘）：任何要落盘/编码轨道视图的路径都经此取值。 */
    val flushedTracks: List<TrackEntry>
        get() {
            streamBuf.flush()
            return tracks.toList()
        }

    /** 刷盘回调（缓冲装配期一次性设置）：归属 Run 令牌与活动条目不符 = 跨 Run
     * 边界 → 自动另起气泡；同 Run 续接（仅自身重绘），无条目则新建并入轨。 */
    init {
        streamBuf.onFlush = { text ->
            val run = pendingTextRun
            if (activeTextRun != run) {
                activeTextEntry = null
                activeTextRun = run
            }
            val active = activeTextEntry
            if (active != null) {
                active.append(text)
            } else {
                val created = TrackText(text)
                activeTextEntry = created
                addEntry(created) // 缓冲已在 drain 后为空，无重入递归
            }
            pinToBottom()
        }
    }

    // —— 滚动锚定（D）———————————————————————————————————
    /** 注入滚动面（页面持有生命周期，仅把锚定逻辑收口本件）；null 即解绑。
     * Dart 侧为 ScrollController；Compose 侧经 LazyListState 适配注入。 */
    interface ScrollAnchor {
        /** 用户是否位于滚动底部附近（Dart 口径：pixels ≥ max - 24dp）。 */
        fun atBottom(): Boolean

        /** 程序性跳底（post-frame 语义由实现面承载）。 */
        fun jumpToBottom()
    }

    private var scrollAnchor: ScrollAnchor? = null

    fun attachScroll(c: ScrollAnchor?) {
        scrollAnchor = c
    }

    /** 用户滚动监听：离开底部即暂停自动跟随（流式输出不劫持滚动），回到底部恢复。 */
    fun onUserScroll() {
        val a = scrollAnchor ?: return
        val atBottom = a.atBottom()
        if (atBottom != autoFollow) setAutoFollow(atBottom)
    }

    /** 自动跟随时拽回底部。键盘升降经页面 metrics 回调本方法再锚定（D：键盘遮挡收敛）。 */
    fun pinToBottom() {
        if (!autoFollow) return // 用户上翻看历史中：不拽回
        scrollAnchor?.jumpToBottom()
    }

    fun dispose() {
        streamBuf.dispose() // 取消节拍定时器（widget 已销毁，残余无处可刷）
        statusListeners.clear()
        tracksListeners.clear()
        scrollAnchor = null
    }
}

/** Run 归属令牌（文本气泡的归属键）：由 [ChatStatusController.beginRun] 逐 Run
 * 发号，按值可比、跨会话单调递增。
 *
 * 设计要点（2026-10-31 气泡边界修正）：气泡边界由「Run 归属 + 轨道结构」在
 * 状态机内派生，调用方零纪律——跨轮追加在机制上不可能发生。 */
data class ChatRunId(val seq: Int) {
    override fun toString(): String = "run#$seq"
}
