package goodhub.core.plan

import com.google.gson.JsonParser
import goodhub.core.tool.parsePrefixedToolName

/**
 * 编排任务计划契约·第二卷（Dart `task_plan.dart` 语义镜像，P1 大件抽纯）：
 * 冻结步骤台账 / 每对调用配额 / step-id Schema 注入剥离 / 会话级编排状态机。
 */

/** 用户确认后的冻结写步骤（剔除步不入此列；note = 单步叮嘱 user_note）。 */
data class FrozenPlanStep(
    val id: String,
    val server: String,
    val tool: String,
    val intent: String,
    /** 单步叮嘱（确认卡输入，执行期随首笔回显给模型；可空）。 */
    val note: String? = null,
)

/** 台账步骤视图（不可变投影，卡面 / 快照 / 归档共用）。 */
data class PlanLedgerStepView(
    val step: FrozenPlanStep,
    val calls: Int,
    val ok: Int,
    val failed: Int,
    /** 用户在计划卡剔除（终态；续跑不重激活，改动须新卡）。 */
    val skippedByUser: Boolean,
    /** Run 收口未执行（聚合卡显示 skipped；续跑快照归「待继续」——毒丸 E）。 */
    val closedPending: Boolean = false,
) {
    /** 展示口径的 skipped（用户剔除 或 收口未执行）。 */
    val skipped: Boolean get() = skippedByUser || closedPending

    /** 状态文案：有成功 ok×k / 全失败 failed / 无调用 pending / 剔除 skipped。 */
    val statusText: String
        get() = when {
            skipped -> "skipped"
            ok > 0 -> "ok×$ok"
            calls > 0 -> "failed"
            else -> "pending"
        }
}

/** 聚合状态（只由写步骤判定）。 */
enum class PlanAggregateStatus { completed, partial, failed }

/**
 * 编排任务的步骤执行账本（术语 PlanLedger，防撞 goodshare task_ledger_page）。
 * 归属协议：step-id 有效且与 (server, tool) 对匹配 → 按 id；缺失/无效 →
 * 「同对最早未终态步骤」启发式（inferred 标记）；同对全部剔除后再调用 =
 * 计划外补调。
 */
class PlanLedger(steps: List<FrozenPlanStep>) {
    private class State(val step: FrozenPlanStep) {
        var calls = 0
        var ok = 0
        var failed = 0
        var skipped = false
        var closedPending = false
    }

    private val states = steps.map { State(it) }
    private val outOfBand = mutableMapOf<String, Int>()

    /** 归属调用到步骤；null = 计划外补调（同对无未剔除步骤）。 */
    fun attribute(serverId: String, toolName: String, stepId: String? = null): Pair<FrozenPlanStep, Boolean>? {
        if (!stepId.isNullOrEmpty()) {
            for (s in states) {
                if (s.step.id == stepId) {
                    if (s.step.server == serverId && s.step.tool == toolName && !s.skipped) {
                        return s.step to false
                    }
                    break // id 存在但对不匹配 / 已剔除 → 启发式兜底
                }
            }
        }
        for (s in states) {
            if (s.step.server == serverId && s.step.tool == toolName && !s.skipped) {
                return s.step to true
            }
        }
        return null
    }

    /** 派发即计数（成败均计——recordResult 另记成败分布）。 */
    fun recordDispatch(step: FrozenPlanStep) {
        stateOf(step)?.let { it.calls++ }
    }

    fun recordResult(step: FrozenPlanStep, isError: Boolean) {
        stateOf(step)?.let { if (isError) it.failed++ else it.ok++ }
    }

    fun markSkipped(stepId: String) {
        for (s in states) {
            if (s.step.id == stepId) s.skipped = true
        }
    }

    /**
     * Run 收口：剩余 pending（无调用且未剔除）记收口未执行——聚合卡显示
     * skipped；续跑快照仍归「待继续」（毒丸 E：不重写已完成条目、待继续清单
     * 不丢）。与用户剔除（markSkipped）严格分立。
     */
    fun markPendingSkipped() {
        for (s in states) {
            if (!s.skipped && s.calls == 0) s.closedPending = true
        }
    }

    fun recordOutOfBand(serverId: String, toolName: String) {
        val key = "$serverId|$toolName"
        outOfBand[key] = (outOfBand[key] ?: 0) + 1
    }

    fun outOfBandCount(serverId: String, toolName: String): Int =
        outOfBand["$serverId|$toolName"] ?: 0

    val outOfBandAll: Map<String, Int> get() = outOfBand.toMap()

    fun view(): List<PlanLedgerStepView> = states.map {
        PlanLedgerStepView(
            step = it.step, calls = it.calls, ok = it.ok, failed = it.failed,
            skippedByUser = it.skipped, closedPending = it.closedPending,
        )
    }

    /** 聚合状态（只由写步骤判定；frozen 全为写步骤）：全部有成功 = 完成 / 部分有成功 = 部分完成 / 全无成功 = 失败。 */
    fun aggregateStatus(): PlanAggregateStatus {
        val okAny = states.any { it.ok > 0 }
        val allOk = states.all { it.ok > 0 }
        return when {
            allOk -> PlanAggregateStatus.completed
            okAny -> PlanAggregateStatus.partial
            else -> PlanAggregateStatus.failed
        }
    }

    /** 续跑台账快照文本（防重写三件套①）：已完成步带「已写部分勿重复」。 */
    fun snapshotText(goal: String): String {
        val done = mutableListOf<String>()
        val todo = mutableListOf<String>()
        for (s in states) {
            when {
                s.skipped && s.calls == 0 ->
                    done.add("${s.step.id} skipped（已剔除勿重做）")
                s.ok > 0 -> {
                    done.add("${s.step.id} ok×${s.ok}（已写部分勿重复）")
                    if (s.failed > 0) done[done.lastIndex] += " failed×${s.failed}"
                }
                s.calls > 0 -> done.add("${s.step.id} failed×${s.calls}（此前失败，视情补做）")
                else -> todo.add(s.step.id)
            }
        }
        val buffer = StringBuilder("[计划台账快照] 目标：$goal\n")
        for (d in done) buffer.append("- $d\n")
        buffer.append(
            if (todo.isEmpty()) "- 全部步骤已有产出，仅收尾汇报"
            else "- 待继续：${todo.joinToString("、")}（仅补剩余，勿重写已完成条目）",
        )
        return buffer.toString()
    }

    private fun stateOf(step: FrozenPlanStep): State? = states.firstOrNull { it.step.id == step.id }
}

/** 冻结集内每 (server, tool) 对总调用软配额：派发即计数、成败均计、**跨续跑累计**。超限不熔断。 */
class PlanQuota(val pairLimit: Int = K_PLAN_PAIR_QUOTA_DEFAULT) {
    private val counts = mutableMapOf<String, Int>()

    companion object {
        const val K_PLAN_PAIR_QUOTA_DEFAULT = 4

        fun keyOf(serverId: String, toolName: String): String = "$serverId|$toolName"
    }

    /** 派发即计数（成败均计）；返回累计值。 */
    fun register(serverId: String, toolName: String): Int {
        val key = keyOf(serverId, toolName)
        val next = (counts[key] ?: 0) + 1
        counts[key] = next
        return next
    }

    fun countOf(serverId: String, toolName: String): Int = counts[keyOf(serverId, toolName)] ?: 0

    fun isOverLimit(count: Int): Boolean = count > pairLimit
}

/** 冻结集激活期对冻结集写工具注入可选属性 `_plan_step_id`（每轮经既有 toolsProvider 重取——propose 回填后首轮即生效、Run 收口自然消失）。非编排会话与冻结集外恒干净（禁全天候静态注入）。 */
fun injectPlanStepIdSchema(
    schemas: List<PlanSchemaMirror>,
    inFrozenSet: (serverId: String, toolName: String) -> Boolean,
): List<PlanSchemaMirror> = schemas.map { s ->
    val parsed = parsePrefixedToolName(s.name)
    if (parsed == null || !inFrozenSet(parsed.first, parsed.second)) return@map s
    val original = s.parametersSchema
    @Suppress("UNCHECKED_CAST")
    val props = (original["properties"] as? Map<String, Any?>)?.toMutableMap() ?: mutableMapOf()
    props[K_PLAN_STEP_ID_KEY] =
        mapOf("type" to "string", "description" to "属于已确认计划的步骤 id，如 s1")
    val params = original.toMutableMap()
    params["properties"] = props
    s.copy(parametersSchema = params)
}

/**
 * PlanGuard 无条件剥离 `_plan_step_id`（含无计划态误填）后下路由——插件
 * `additionalProperties: false` 亦无感。解析失败原样透传（下游工具自拒）。
 * 返回 (argumentsJson, stepId)。
 */
fun stripPlanStepId(raw: String): Pair<String, String?> {
    val decoded = try {
        JsonParser.parseString(raw)
    } catch (_: Exception) {
        return raw to null
    }
    if (!decoded.isJsonObject || !decoded.asJsonObject.has(K_PLAN_STEP_ID_KEY)) {
        return raw to null
    }
    val root = decoded.asJsonObject
    val id = root.get(K_PLAN_STEP_ID_KEY)
    val cleaned = com.google.gson.JsonObject()
    for (entry in root.entrySet()) {
        if (entry.key != K_PLAN_STEP_ID_KEY) cleaned.add(entry.key, entry.value)
    }
    return cleaned.toString() to (id.takeIf { it.isJsonPrimitive }?.asString)
}

/** 编排阶段。awaitingProposal 挂起卡片期由 per-Run guard 内部状态承载（单 guard 单 Run），不进会话态。 */
enum class PlanRunPhase { idle, active, completed }

/** Run 收口聚合记录（聚合卡 / 归档数据源）。 */
data class PlanAggregateRecord(
    val goal: String,
    val status: PlanAggregateStatus,
    val rows: List<PlanLedgerStepView>,
    val outOfBand: Map<String, Int>,
    /** 逐步骤首笔写调用实参摘要（R1 实参透明化；PlanGuard 写入）。 */
    val echoByStep: Map<String, String> = emptyMap(),
)

/** 计划授权源契约（Dart PlanGrantSource 镜像；PermissionGateway 消费）。 */
interface PlanGrantSource {
    /** (serverId, toolName) 是否在已确认计划的冻结集内（用户未剔除步）。 */
    fun grants(serverId: String, toolName: String): Boolean
}

/**
 * 会话级编排状态 owner（kernel 会话件，生命周期层级：会话级）：冻结集 / 台账 /
 * 配额跨续跑累计；planGrant 本体仍 Run 级（Run 收口即销毁，续跑仅经显式手势
 * 重激活，不落盘、不跨 Run 存活——红线 6）。
 */
class PlanRunState(
    /** Run 收口聚合卡出口（广播端口：窗口插轨道卡；null = 无渲染面）。 */
    val onAggregate: ((PlanAggregateRecord) -> Unit)? = null,
    /** 每对调用配额（跨续跑累计——实例随本状态存活；注入位供测试小配额）。 */
    val quota: PlanQuota = PlanQuota(),
) : PlanGrantSource {
    private var phase: PlanRunPhase = PlanRunPhase.idle
    private var goal: String? = null
    private var ledger: PlanLedger? = null

    /** 逐步骤首笔写调用实参摘要（R1；PlanGuard 写入，endRun 进聚合记录）。 */
    val stepEchoes = mutableMapOf<String, String>()

    // ---- 同批伴随写协调（批内标志；propose 拦截同步登记、裁决后清除）----
    private var proposalPending = false

    fun markProposalPending() { proposalPending = true }

    fun clearProposalPending() { proposalPending = false }

    val isProposalPending: Boolean get() = proposalPending

    /** 总管模式开关（窗口置入；B1 藏于上下文胶囊菜单，非持久化设置项）。 */
    var armed = false

    /** 每对调用配额（跨续跑累计——实例随本状态存活；注入位供测试小配额）。 */
    val currentPhase: PlanRunPhase get() = phase
    val currentGoal: String? get() = goal
    val currentLedger: PlanLedger? get() = ledger

    /** phase-1 判据：本 Run 内 grant 生效（确认手势后 / 续跑重激活）。 */
    val isActive: Boolean get() = phase == PlanRunPhase.active

    /** 续跑重激活的冻结集 = 用户确认集剔除用户剔除步（剔除步重纳入须新卡）。 */
    val frozenSteps: List<FrozenPlanStep>
        get() = (ledger?.view() ?: emptyList())
            .filter { !it.skippedByUser }
            .map { it.step }

    /** 用户确认：冻结步骤落账、phase → active（grant 随本 Run 生效）。 */
    fun adoptProposal(goal: String, steps: List<FrozenPlanStep>) {
        this.goal = goal
        ledger = PlanLedger(steps)
        phase = PlanRunPhase.active
    }

    /** Run 启动（编排层 plan() 前调用）：completed 态未被显式续跑即放弃——用户直接发新消息 = 不续跑，冻结集清空、回到 idle。 */
    fun beginRun() {
        if (phase == PlanRunPhase.completed) clear()
    }

    /**
     * Run 收口（机械挂钩 McpAssembly.close，含 abort 路径）：剩余 pending 归
     * skipped、销毁 grant（phase → completed）、经 [onAggregate] 渲染聚合卡。
     * 幂等；无活跃计划返 false。
     */
    fun endRun(): Boolean {
        if (phase != PlanRunPhase.active) return false
        val l = ledger!!
        l.markPendingSkipped()
        phase = PlanRunPhase.completed
        onAggregate?.invoke(
            PlanAggregateRecord(
                goal = goal ?: "",
                status = l.aggregateStatus(),
                rows = l.view(),
                outOfBand = l.outOfBandAll,
                echoByStep = stepEchoes.toMap(),
            ),
        )
        return true
    }

    /** 续跑手势（聚合卡按钮）：completed → active，冻结集原样重激活、不重弹全量卡；返回台账快照文本（合成续跑消息体）。非 completed 返 null。 */
    fun resume(): String? {
        if (phase != PlanRunPhase.completed || ledger == null) return null
        phase = PlanRunPhase.active
        return ledger!!.snapshotText(goal ?: "")
    }

    /** 计划作废（卡片取消 / user_rejected）：不产生任何围栏与授权语义。 */
    fun abandon() = clear()

    /** PlanGrantSource（PermissionGateway 消费）：冻结集内（用户未剔除步）非毁坏写免卡。毁坏性排除在网关侧显式判定（D1）。 */
    override fun grants(serverId: String, toolName: String): Boolean =
        isActive && frozenSteps.any { it.server == serverId && it.tool == toolName }

    private fun clear() {
        phase = PlanRunPhase.idle
        goal = null
        ledger = null
    }
}
