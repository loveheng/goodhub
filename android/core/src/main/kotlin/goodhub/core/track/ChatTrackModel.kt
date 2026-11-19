package goodhub.core.track

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import goodhub.core.mcp.ElicitationAnswer
import goodhub.core.mcp.ElicitationRequest
import goodhub.core.plan.PlanAggregateRecord
import goodhub.core.plan.PlanAggregateStatus
import goodhub.core.plan.PlanLedgerStepView
import goodhub.core.plan.FrozenPlanStep
import goodhub.core.tool.BreakerReport
import goodhub.core.tool.GateDecision
import goodhub.core.tool.StepWallReport
import goodhub.core.tool.ToolPendingConfirmation
import java.util.concurrent.CompletableFuture

/**
 * 会话轨道记录模型 + 序列化（对位 lib/coordinator/chat_track_model.dart，
 * extensibility-hardening S4）：**内核认识轨道语义**的基础件——会话持久化
 * 不再是 UI 模型序列化，PC 回放 / 导入导出 / 内核级测试不绕 UI 层。
 *
 * S4 数据/交互态分离矩阵：待决卡（PlanConfirm/Confirm/Breaker/Fence/Elicitation）
 * 的挂起为**惰性**物化（decode 已决历史条目不建运行时瞬态）；渲染与交互生命周期
 * 仍住 UI（ChatPage 对位件），本件只承载数据 + 归属回调槽位。
 */

/** 卡片生命周期相位（ui-design §3.2 左侧状态竖条语义色的映射源）。 */
enum class CallCardPhase { running, stuck, success, failed, cancelled }

/** 系统通告分类（2026-10-31 后续治理三分口径）。 */
enum class TrackNoticeCategory { fact, error, process }

/** 轨道条目基类（sealed：穷尽匹配）。 */
sealed class TrackEntry

/** 正文气泡（流式 append 自管局部重绘）。 */
class TrackText(initial: String) : TrackEntry() {
    private val sb = StringBuilder(initial)
    var listeners: MutableList<() -> Unit> = mutableListOf()
    val text: String get() = sb.toString()
    fun append(delta: String) {
        if (delta.isEmpty()) return
        sb.append(delta)
        listeners.forEach { it() }
    }
}

/** 思考轨（展示 only：reasoning_content；默认收起，持久化保留展开态）。 */
class TrackThinking(initial: String) : TrackEntry() {
    private val sb = StringBuilder(initial)
    var listeners: MutableList<() -> Unit> = mutableListOf()
    var expanded: Boolean = false
    val text: String get() = sb.toString()
    fun append(delta: String) {
        if (delta.isEmpty()) return
        sb.append(delta)
        listeners.forEach { it() }
    }
    fun toggle() {
        expanded = !expanded
        listeners.forEach { it() }
    }
}

/** 用户轮次（发送即插卡）。 */
class TrackUser(val text: String) : TrackEntry()

/** 操作轨执行卡（CallCard 快照源；终态后页面不再 mutate）。 */
class TrackCall(val tool: String) : TrackEntry() {
    var listeners: MutableList<() -> Unit> = mutableListOf()
    var phase: CallCardPhase = CallCardPhase.running
    var progressNote: String? = null
    var preview: String = ""
    /** 终态结果全文（可展开查看；空 = 仅预览）。 */
    var resultText: String = ""
    /** A2：服务端工具描述全文（run 起步注入；恢复历史经 codec 还原）。 */
    var description: String? = null

    /** 运行期更新：合并写 + 单次自我通知（仅本卡局部重绘）。 */
    fun patch(
        phase: CallCardPhase? = null,
        progressNote: String? = null,
        preview: String? = null,
        resultText: String? = null,
    ) {
        phase?.let { this.phase = it }
        progressNote?.let { this.progressNote = it }
        preview?.let { this.preview = it }
        resultText?.let { this.resultText = it }
        listeners.forEach { it() }
    }
}

/** 计划确认卡快照（PlanProposalCard 最小镜像：goal + 全部步骤行）。 */
data class PlanConfirmCard(
    val goal: String,
    val rows: List<PlanConfirmRow>,
)

data class PlanConfirmRow(
    val id: String,
    val server: String,
    val tool: String,
    val intent: String,
    val isWrite: Boolean,
    val destructive: Boolean = false,
    val blockedReason: String? = null,
)

/** 任务计划批量确认卡（PlanProposalDelegate 待决挂起；确认/取消后锁定审计行终态）。 */
class TrackPlanConfirm(val card: PlanConfirmCard) : TrackEntry() {
    /** 待决挂起（惰性：decode 已决历史条目不建运行时瞬态）。 */
    val future: CompletableFuture<PlanProposalDecisionUi> by lazy { CompletableFuture() }
    var decision: PlanProposalDecisionUi? = null
    var decidedAt: Long? = null
    /** 终态审计行（「✓ 已批准 N 项 · 剔除 M 项 · HH:mm」）。 */
    var lockedSummary: String? = null
}

/** 计划确认决策（PlanProposalDecision 最小镜像）。 */
data class PlanProposalDecisionUi(
    val approved: Boolean,
    val keptSteps: List<String> = emptyList(),
)

/** 计划执行聚合卡：onResume 不序列化（恢复历史锁定为回看，不可续跑）。 */
class TrackPlanResult(val record: PlanAggregateRecord) : TrackEntry() {
    var onResume: (() -> Unit)? = null
}

/** L2 确认卡（GateDelegate 待决挂起；用户操作后锁定终态）。 */
class TrackConfirm(val pending: ToolPendingConfirmation) : TrackEntry() {
    val future: CompletableFuture<GateDecision> by lazy { CompletableFuture() }
    var decision: GateDecision? = null
    var decidedAt: Long? = null
}

/** 熔断排查卡 / 步数墙卡（二选一构造）。 */
class TrackBreaker : TrackEntry {
    val report: BreakerReport?
    val wall: StepWallReport?

    constructor(report: BreakerReport) {
        this.report = report
        this.wall = null
    }

    constructor(wall: StepWallReport) {
        this.report = null
        this.wall = wall
    }

    /** 待决挂起（惰性；Object? 对位 Dart Completer<Object?>）。 */
    val future: CompletableFuture<Any?> by lazy { CompletableFuture() }
    var lockedText: String? = null
    var decidedAt: Long? = null
}

/** N7 围栏拦截卡（双选项）。 */
class TrackFence(val info: PiiMaskBlockInfo) : TrackEntry() {
    val future: CompletableFuture<Boolean> by lazy { CompletableFuture() }
    var decision: Boolean? = null
    var decidedAt: Long? = null
}

/** 围栏拦截信息（PiiMaskBlockInfo 最小镜像；:core PiiFence 抛出面对位）。 */
data class PiiMaskBlockInfo(
    val engineName: String,
    val failureMessage: String,
    val cause: String? = null,
)

/** 通告行（收尾/错误/状态注记；danger = Rose）。缺省 fact（安全默认）。 */
class TrackNote(
    val text: String,
    val danger: Boolean,
    val category: TrackNoticeCategory = TrackNoticeCategory.fact,
) : TrackEntry()

/** 引导卡（冷启动：正文 + 单一动作按钮；瞬态条目——持久化前页面过滤）。 */
class TrackGuide(
    val text: String,
    val actionLabel: String,
    var onAction: (() -> Unit)? = null,
) : TrackEntry()

/** 错误行动卡：标题 + 建议 + 可复制原始异常 + 「重试」动作。 */
class TrackError(
    val title: String,
    val advice: String,
    val detail: String,
) : TrackEntry() {
    /** 重试回调（null = 锁定态：恢复历史不可重试）。 */
    var onAction: (() -> Unit)? = null
    /** 已点过重试 → 锁定为灰阶「已重试」（终态锁定）。 */
    var retried: Boolean = false
}

/** 记忆胶囊（P2-6 / §3.6）：撤销回调由页面注入；撤销后锁定「已撤销」。 */
class TrackMemoryCapsule(
    val key: String,
    val value: String,
    var onUndo: (() -> Unit)? = null,
) : TrackEntry() {
    var undone: Boolean = false
}

/** 本轮上下文归因条目（展示 only）。 */
data class ContextAttributionItem(val source: String, val text: String)

class TrackContextAttribution(
    val memories: List<ContextAttributionItem>,
    val services: List<ContextAttributionItem>,
    val droppedCount: Int = 0,
) : TrackEntry() {
    /** 预留：单条排除回调（null = 不渲染排除按钮）。 */
    var onItemExclude: ((ContextAttributionItem) -> Unit)? = null
    /** 直达「本轮记录」面板回调（null = 详情按旧样逐条列出）。 */
    var onViewMemories: (() -> Unit)? = null
}

/** elicitation 交互卡（server→宿主结构化提问）。未决弹表单，已决锁定呈现。 */
class TrackElicitation(val request: ElicitationRequest) : TrackEntry() {
    val future: CompletableFuture<ElicitationAnswer> by lazy { CompletableFuture() }
    var answer: ElicitationAnswer? = null
    var decidedAt: Long? = null
}

/** TrackEntry ↔ JSON codec（格式字节级对齐 Dart track codec：字段名/枚举名一致）。 */
object TrackEntryCodec {

    fun encode(entries: List<TrackEntry>): List<JsonObject> = entries.map { encodeOne(it) }

    fun encodeOne(e: TrackEntry): JsonObject {
        val o = JsonObject()
        when (e) {
            is TrackUser -> {
                o.addProperty("type", "user"); o.addProperty("text", e.text)
            }
            is TrackThinking -> {
                o.addProperty("type", "thinking")
                o.addProperty("text", e.text)
                o.addProperty("expanded", e.expanded)
            }
            is TrackText -> {
                o.addProperty("type", "text"); o.addProperty("text", e.text)
            }
            is TrackCall -> {
                o.addProperty("type", "call")
                o.addProperty("tool", e.tool)
                o.addProperty("phase", e.phase.name)
                e.progressNote?.let { o.addProperty("progressNote", it) }
                o.addProperty("preview", e.preview)
                o.addProperty("resultText", e.resultText)
                e.description?.let { o.addProperty("description", it) }
            }
            is TrackPlanConfirm -> {
                o.addProperty("type", "plan_confirm")
                o.addProperty("goal", e.card.goal)
                val rows = com.google.gson.JsonArray()
                e.card.rows.forEach { r ->
                    val row = JsonObject().apply {
                        addProperty("id", r.id)
                        addProperty("server", r.server)
                        addProperty("tool", r.tool)
                        addProperty("intent", r.intent)
                        addProperty("write", r.isWrite)
                        if (r.destructive) addProperty("destructive", true)
                        r.blockedReason?.let { addProperty("blocked", it) }
                    }
                    rows.add(row)
                }
                o.add("rows", rows)
                e.decision?.let { d -> o.addProperty("approved", d.approved) }
                (e.lockedSummary ?: e.decision?.let { "会话中断于计划确认" })
                    ?.let { o.addProperty("summary", it) }
                e.decidedAt?.let { o.addProperty("decidedAt", it) }
            }
            is TrackPlanResult -> {
                o.addProperty("type", "plan_result")
                o.addProperty("goal", e.record.goal)
                o.addProperty("status", e.record.status.name)
                val rows = com.google.gson.JsonArray()
                e.record.rows.forEach { r ->
                    val row = JsonObject().apply {
                        addProperty("id", r.step.id)
                        addProperty("server", r.step.server)
                        addProperty("tool", r.step.tool)
                        addProperty("intent", r.step.intent)
                        r.step.note?.let { addProperty("note", it) }
                        addProperty("calls", r.calls)
                        addProperty("ok", r.ok)
                        addProperty("failed", r.failed)
                        addProperty("skippedByUser", r.skippedByUser)
                        addProperty("closedPending", r.closedPending)
                    }
                    rows.add(row)
                }
                o.add("rows", rows)
                val oob = com.google.gson.JsonArray()
                e.record.outOfBand.forEach { (pair, count) ->
                    val item = JsonObject().apply {
                        addProperty("pair", pair); addProperty("count", count)
                    }
                    oob.add(item)
                }
                o.add("outOfBand", oob)
                val echoes = JsonObject()
                e.record.echoByStep.forEach { (k, v) -> echoes.addProperty(k, v) }
                o.add("echoes", echoes)
            }
            is TrackConfirm -> {
                o.addProperty("type", "confirm")
                o.addProperty("toolName", e.pending.toolName)
                o.addProperty("argumentsJson", e.pending.argumentsJson)
                e.decision?.let { d ->
                    o.addProperty("approved", d.approved)
                    d.reason?.let { o.addProperty("reason", it) }
                }
                e.decidedAt?.let { o.addProperty("decidedAt", it) }
            }
            is TrackBreaker -> {
                o.addProperty("type", if (e.report != null) "breaker" else "wall")
                e.report?.let { r ->
                    o.addProperty("toolName", r.toolName)
                    o.addProperty("consecutiveFailures", r.consecutiveFailures)
                    o.addProperty("lastError", r.lastError)
                    o.addProperty("argumentsJson", r.argumentsJson)
                }
                e.wall?.let { w ->
                    o.addProperty("turnsUsed", w.turnsUsed)
                    o.addProperty("limit", w.limit)
                }
                e.lockedText?.let { o.addProperty("lockedText", it) }
                e.decidedAt?.let { o.addProperty("decidedAt", it) }
            }
            is TrackFence -> {
                o.addProperty("type", "fence")
                o.addProperty("engineName", e.info.engineName)
                o.addProperty("failureMessage", e.info.failureMessage)
                e.decision?.let { o.addProperty("sendRaw", it) }
                e.decidedAt?.let { o.addProperty("decidedAt", it) }
            }
            is TrackElicitation -> {
                o.addProperty("type", "elicitation")
                o.addProperty("message", e.request.message)
                o.add("schema", e.request.schema)
                val a = e.answer
                o.addProperty("action", if (a?.accepted == true) "accept" else "decline")
                a?.content?.let { o.add("content", it) }
                a?.reason?.let { o.addProperty("reason", it) }
                e.decidedAt?.let { o.addProperty("decidedAt", it) }
            }
            is TrackNote -> {
                o.addProperty("type", "note")
                o.addProperty("text", e.text)
                o.addProperty("danger", e.danger)
                o.addProperty("category", e.category.name)
            }
            // 瞬态条目：页面持久化前已过滤；此处兜底防直插（丢动作保文本）。
            is TrackGuide -> {
                o.addProperty("type", "note")
                o.addProperty("text", e.text)
                o.addProperty("danger", false)
            }
            // 错误卡持久化保留（历史保真）：onAction 不序列化（恢复态锁定）。
            is TrackError -> {
                o.addProperty("type", "error")
                o.addProperty("title", e.title)
                o.addProperty("advice", e.advice)
                o.addProperty("detail", e.detail)
                o.addProperty("retried", e.retried)
            }
            is TrackMemoryCapsule -> {
                o.addProperty("type", "memory")
                o.addProperty("key", e.key)
                o.addProperty("value", e.value)
                o.addProperty("undone", e.undone)
            }
            is TrackContextAttribution -> {
                o.addProperty("type", "context")
                o.add("memories", attributionList(e.memories))
                o.add("services", attributionList(e.services))
                o.addProperty("droppedCount", e.droppedCount)
            }
        }
        return o
    }

    private fun attributionList(
        items: List<ContextAttributionItem>,
    ): com.google.gson.JsonArray {
        val arr = com.google.gson.JsonArray()
        items.forEach { i ->
            arr.add(JsonObject().apply {
                addProperty("s", i.source); addProperty("t", i.text)
            })
        }
        return arr
    }

    /** 恢复轨道（终态锁定呈现）：进行态收敛 cancelled；未决交互卡降级 Rose 通告行。 */
    fun decode(raw: List<Any?>): List<TrackEntry> {
        val out = mutableListOf<TrackEntry>()
        raw.forEach { item ->
            if (item !is Map<*, *>) {
                out.add(
                    TrackNote(
                        "⚠ 存在无法恢复的轨道条目（格式未知）",
                        danger = true, category = TrackNoticeCategory.error,
                    ),
                )
                return@forEach
            }
            val m = item.entries.associate { (k, v) -> "$k" to v }
            val decidedAt = (m["decidedAt"] as? Number)?.toLong()
            when (m["type"]) {
                "plan_confirm" -> {
                    val summary = m["summary"] as? String
                    out.add(
                        TrackNote(
                            summary ?: "⚠ 计划卡无决策记录（会话中断）",
                            danger = summary == null || m["approved"] != true,
                            category = TrackNoticeCategory.error,
                        ),
                    )
                }
                "plan_result" -> {
                    val status = PlanAggregateStatus.entries
                        .firstOrNull { it.name == m["status"] } ?: PlanAggregateStatus.failed
                    val rows = (m["rows"] as? List<*> ?: emptyList<Any?>()).mapNotNull { r ->
                        (r as? Map<*, *>)?.let { raw ->
                            PlanLedgerStepView(
                                step = FrozenPlanStep(
                                    id = raw["id"] as? String ?: "",
                                    server = raw["server"] as? String ?: "",
                                    tool = raw["tool"] as? String ?: "",
                                    intent = raw["intent"] as? String ?: "",
                                    note = raw["note"] as? String,
                                ),
                                calls = (raw["calls"] as? Number)?.toInt() ?: 0,
                                ok = (raw["ok"] as? Number)?.toInt() ?: 0,
                                failed = (raw["failed"] as? Number)?.toInt() ?: 0,
                                skippedByUser = raw["skippedByUser"] == true,
                                closedPending = raw["closedPending"] == true,
                            )
                        }
                    }
                    val oob = (m["outOfBand"] as? List<*> ?: emptyList<Any?>())
                        .mapNotNull { e ->
                            (e as? Map<*, *>)?.let { m2 ->
                                val pair = m2["pair"] as? String ?: return@let null
                                pair to ((m2["count"] as? Number)?.toInt() ?: 0)
                            }
                        }.toMap()
                    val echoes = (m["echoes"] as? Map<*, *>)
                        ?.mapKeys { "${it.key}" }?.mapValues { "${it.value}" } ?: emptyMap()
                    out.add(
                        TrackPlanResult(
                            record = PlanAggregateRecord(
                                goal = m["goal"] as? String ?: "",
                                status = status,
                                rows = rows,
                                outOfBand = oob,
                                echoByStep = echoes,
                            ),
                        ),
                    )
                }
                "user" -> out.add(TrackUser(m["text"] as? String ?: ""))
                "thinking" -> out.add(TrackThinking(m["text"] as? String ?: "").apply {
                    expanded = m["expanded"] == true
                })
                "text" -> out.add(TrackText(m["text"] as? String ?: ""))
                "call" -> {
                    val phase = CallCardPhase.entries
                        .firstOrNull { it.name == m["phase"] } ?: CallCardPhase.cancelled
                    val settled =
                        phase == CallCardPhase.running || phase == CallCardPhase.stuck
                    out.add(TrackCall(m["tool"] as? String ?: "?").apply {
                        this.phase = if (settled) CallCardPhase.cancelled else phase
                        this.preview = if (settled) "(会话中断)" else m["preview"] as? String ?: ""
                        this.progressNote = m["progressNote"] as? String
                        this.resultText = m["resultText"] as? String ?: ""
                        this.description = m["description"] as? String
                    })
                }
                "note" -> out.add(
                    TrackNote(
                        m["text"] as? String ?: "",
                        danger = m["danger"] == true,
                        category = decodeCategory(m["category"] as? String),
                    ),
                )
                "error" -> out.add(
                    TrackError(
                        title = m["title"] as? String ?: "任务中断",
                        advice = m["advice"] as? String ?: "",
                        detail = m["detail"] as? String ?: "",
                    ).apply { retried = m["retried"] == true },
                )
                "memory" -> out.add(
                    TrackMemoryCapsule(
                        key = m["key"] as? String ?: "?",
                        value = m["value"] as? String ?: "",
                    ).apply { undone = m["undone"] == true },
                )
                "context" -> {
                    fun items(rawList: Any?): List<ContextAttributionItem> =
                        (rawList as? List<*> ?: emptyList<Any?>()).mapNotNull { e ->
                            (e as? Map<*, *>)?.let {
                                ContextAttributionItem(
                                    source = it["s"] as? String ?: "?",
                                    text = it["t"] as? String ?: "",
                                )
                            }
                        }
                    out.add(
                        TrackContextAttribution(
                            memories = items(m["memories"]),
                            services = items(m["services"]),
                            droppedCount = (m["droppedCount"] as? Number)?.toInt() ?: 0,
                        ),
                    )
                }
                "confirm" -> {
                    val approved = m["approved"] as? Boolean ?: run {
                        out.add(interruptedNote(m["toolName"] as? String ?: "确认卡"))
                        return@forEach
                    }
                    out.add(
                        TrackConfirm(
                            ToolPendingConfirmation(
                                toolName = m["toolName"] as? String ?: "?",
                                argumentsJson = m["argumentsJson"] as? String ?: "{}",
                            ),
                        ).apply {
                            decision = GateDecision(approved = approved, reason = m["reason"] as? String)
                            this@apply.decidedAt = decidedAt
                        },
                    )
                }
                "breaker" -> {
                    val toolName = m["toolName"] as? String
                    if (toolName == null) {
                        out.add(TrackNote("⚠ 会话中断于排查卡", danger = true, category = TrackNoticeCategory.error))
                        return@forEach
                    }
                    out.add(
                        TrackBreaker(
                            BreakerReport(
                                toolName = toolName,
                                consecutiveFailures = (m["consecutiveFailures"] as? Number)?.toInt() ?: 0,
                                lastError = m["lastError"] as? String ?: "",
                                argumentsJson = m["argumentsJson"] as? String ?: "{}",
                            ),
                        ).apply {
                            lockedText = m["lockedText"] as? String
                            this@apply.decidedAt = decidedAt
                        },
                    )
                }
                "wall" -> out.add(
                    TrackBreaker(
                        StepWallReport(
                            turnsUsed = (m["turnsUsed"] as? Number)?.toInt() ?: 0,
                            limit = (m["limit"] as? Number)?.toInt() ?: 0,
                        ),
                    ).apply {
                        lockedText = m["lockedText"] as? String
                        this@apply.decidedAt = decidedAt
                    },
                )
                "fence" -> {
                    val sendRaw = m["sendRaw"] as? Boolean ?: run {
                        out.add(TrackNote("⚠ 会话中断于围栏拦截卡", danger = true, category = TrackNoticeCategory.error))
                        return@forEach
                    }
                    out.add(
                        TrackFence(
                            PiiMaskBlockInfo(
                                engineName = m["engineName"] as? String ?: "?",
                                failureMessage = m["failureMessage"] as? String ?: "",
                                cause = "（历史会话：原始异常不可序列化，恢复期以消息文本为准）",
                            ),
                        ).apply {
                            decision = sendRaw
                            this@apply.decidedAt = decidedAt
                        },
                    )
                }
                "elicitation" -> {
                    val action = m["action"] as? String ?: run {
                        out.add(interruptedNote(m["message"] as? String ?: "elicitation"))
                        return@forEach
                    }
                    out.add(
                        TrackElicitation(
                            ElicitationRequest(
                                message = m["message"] as? String ?: "",
                                schema = m["schema"] as? JsonObject ?: JsonObject(),
                            ),
                        ).apply {
                            answer = if (action == "accept") {
                                ElicitationAnswer(
                                    accepted = true,
                                    content = m["content"] as? JsonObject ?: JsonObject(),
                                )
                            } else {
                                ElicitationAnswer(accepted = false, reason = m["reason"] as? String)
                            }
                            this@apply.decidedAt = decidedAt
                        },
                    )
                }
                else -> out.add(TrackNote("⚠ 存在无法恢复的轨道条目（类型未知）", danger = true))
            }
        }
        return out
    }

    private fun interruptedNote(what: String) = TrackNote(
        "⚠ 会话中断于待决卡片（$what 未裁决）",
        danger = true, category = TrackNoticeCategory.error,
    )

    /** 恢复存档的 category 还原（兼容旧存档无此字段：按 danger 推断兜底）。 */
    private fun decodeCategory(name: String?): TrackNoticeCategory =
        TrackNoticeCategory.entries.firstOrNull { it.name == name } ?: TrackNoticeCategory.fact
}
