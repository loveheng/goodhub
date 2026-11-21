package goodhub.core.plan

import com.google.gson.JsonParser

/**
 * 编排任务计划契约·第一卷（Dart `task_plan.dart` 语义镜像，P1 大件抽纯；
 * 提议解析 + 可见面校验）。全文件纯逻辑零平台渗透。
 */

/** 计划单步写步骤上限（软上限不熔断——超限拒绝引导拆分）。 */
const val K_MAX_PLAN_WRITE_STEPS = 8

/** step-id 注入/剥离的 schema 属性键。 */
const val K_PLAN_STEP_ID_KEY = "_plan_step_id"

/** 计划提议的单步骤（意图级：目标服务 + 工具名 + 一句话意图，不带参数）。 */
data class PlanProposalStep(
    val id: String,
    val server: String,
    val tool: String,
    val intent: String,
)

/**
 * `propose_task_plan` 入参整体（goal + steps）。畸形入参解析返 null——调用方
 * 回 isError 引导（校验层拒绝、不弹卡）。
 */
class PlanProposal(val goal: String, val steps: List<PlanProposalStep>) {

    companion object {
        /** 工具契约名（单源；DeviceToolFaceAllow 白名单引用——禁再手抄字面量）。 */
        const val TOOL_NAME = "propose_task_plan"

        /** 严格解析：任一步骤缺字段/类型不符即整体畸形返 null（禁 dynamic 渗漏）。 */
        fun fromArgumentsJson(raw: String): PlanProposal? {
            val decoded = try {
                JsonParser.parseString(raw)
            } catch (_: Exception) {
                return null
            }
            if (!decoded.isJsonObject) return null
            val root = decoded.asJsonObject
            val goal = root.get("goal")
            if (goal == null || !goal.isJsonPrimitive) return null
            val goalStr = goal.asString
            if (goalStr.isBlank()) return null
            val rawSteps = root.get("steps")
            if (rawSteps == null || !rawSteps.isJsonArray) return null
            val arr = rawSteps.asJsonArray
            if (arr.size() == 0) return null
            val steps = mutableListOf<PlanProposalStep>()
            for (rawStep in arr) {
                if (!rawStep.isJsonObject) return null
                val o = rawStep.asJsonObject
                val id = o.get("id")?.takeIf { it.isJsonPrimitive }?.asString
                val server = o.get("server")?.takeIf { it.isJsonPrimitive }?.asString
                val tool = o.get("tool")?.takeIf { it.isJsonPrimitive }?.asString
                val intent = o.get("intent")?.takeIf { it.isJsonPrimitive }?.asString
                if (id.isNullOrEmpty() || server.isNullOrEmpty() || tool.isNullOrEmpty() || intent.isNullOrEmpty()) {
                    return null
                }
                steps.add(PlanProposalStep(id, server, tool, intent))
            }
            return PlanProposal(goalStr.trim(), steps.toList())
        }
    }
}

/** 校验后的单步骤行（写步骤 / 读信息行；blockedReason 非空 = 预检置灰）。 */
data class PlanStepRow(
    val step: PlanProposalStep,
    val isWrite: Boolean,
    /** destructiveHint 显式 true（D1：毁坏性不可批量授权，卡面徽标 + 逐条 L2）。 */
    val destructive: Boolean = false,
    /** 起草期预检（未挂载/未信任/离线）：非 null = 卡面置灰 + 原因。 */
    val blockedReason: String? = null,
)

/** 校验三分结果（sealed：调用方穷尽匹配）。 */
sealed class PlanCheckResult {
    /** 校验层拒绝（不弹卡，isError 引导模型自纠）。 */
    data class Rejected(val reason: String) : PlanCheckResult()

    /** 自动降级「无需计划」（单服务写集 / 无写步骤）：零 UI，模型按既有轻确认走。 */
    data class Unnecessary(val reason: String) : PlanCheckResult()

    /** 通过：可进批量确认卡。 */
    data class Ok(val writeSteps: List<PlanStepRow>, val readRows: List<PlanStepRow>) : PlanCheckResult()
}

/** schema 判定与注入所需子集镜像（annotations 原文原样）。 */
data class PlanSchemaMirror(
    val name: String,
    val description: String,
    /** JSON Schema 对象（`{"type":"object","properties":{...}}`）。 */
    val parametersSchema: Map<String, Any?> = emptyMap(),
    val annotations: Map<String, Any?>? = null,
    val meta: Map<String, Any?>? = null,
)

/**
 * 计划提议时刻的可见面上下文（装配层组：全部 public + 至多一个已激活 private，
 * SSOT §结论「计划面 = 当前可见面」）。
 */
class PlanFaceContext(
    mountedServerIds: Set<String>,
    privateServerIds: Set<String>,
    activePrivateSlotId: String?,
    /** 裸工具名 → schema（存在性 + annotations 识别源；未知工具返回 null）。 */
    val toolOf: (serverId: String, toolName: String) -> PlanSchemaMirror?,
    /** 服务就绪预检（R6 起草期）：非 null = 置灰原因（离线/未信任等）。 */
    val availabilityIssue: ((serverId: String) -> String?)? = null,
) {
    private val mounted: Set<String> = mountedServerIds.toSet()
    private val private: Set<String> = privateServerIds.toSet()
    private val slot: String? = activePrivateSlotId

    /** server 是否在当前可见面（全部 public + ≤1 已激活 private）。 */
    fun isVisibleServer(serverId: String): Boolean =
        serverId in mounted && (serverId !in private || slot == serverId)

    /** 可见面违规原因（null = 合规）。私有非槽位统一引单槽纪律话术。 */
    fun visibleFaceIssue(serverId: String): String? {
        if (serverId !in mounted) return "服务 $serverId 未挂载"
        if (serverId in private && slot != serverId) {
            return "私有服务单一槽位（计划面 = 全部公共 + 至多一个已激活私有），" +
                "当前私有槽位${if (slot == null) "为空" else "由 $slot 占用"}，" +
                "不可跨私有服务编排——先 use_server 锁定目标服务再提议"
        }
        return null
    }
}

/**
 * 校验 SSOT（验收口径：可见面/跨双 private 拒绝/单服务降级/畸形/超限/未知
 * 服务工具/预检置灰）。写步骤分类与 PermissionGateway.classify 同口径（经
 * [isWriteTool] 注入——gateway tearoff，禁第二判定源）。
 */
fun validatePlanProposal(
    proposal: PlanProposal,
    face: PlanFaceContext,
    isWriteTool: (toolName: String, annotations: Map<String, Any?>?) -> Boolean,
): PlanCheckResult {
    if (proposal.goal.isEmpty()) return PlanCheckResult.Rejected("goal 不能为空")
    if (proposal.steps.isEmpty()) return PlanCheckResult.Rejected("steps 不能为空")
    val ids = mutableSetOf<String>()
    for (s in proposal.steps) {
        if (!ids.add(s.id)) return PlanCheckResult.Rejected("步骤 id 重复: ${s.id}")
    }
    val rows = mutableListOf<PlanStepRow>()
    for (s in proposal.steps) {
        val faceIssue = face.visibleFaceIssue(s.server)
        if (faceIssue != null) return PlanCheckResult.Rejected("步骤 ${s.id}: $faceIssue")
        val schema = face.toolOf(s.server, s.tool)
            ?: return PlanCheckResult.Rejected(
                "步骤 ${s.id}: 服务 ${s.server} 无工具 ${s.tool}" +
                    "（裸名，先经只读工具确认目标服务真实工具名）",
            )
        val blocked = face.availabilityIssue?.invoke(s.server)
        @Suppress("UNCHECKED_CAST")
        val annotations = schema.annotations as Map<String, Any?>?
        val destructiveHint = annotations?.get("destructiveHint")
        rows.add(
            PlanStepRow(
                step = s,
                isWrite = isWriteTool(s.tool, annotations),
                destructive = destructiveHint is Boolean && destructiveHint,
                blockedReason = blocked,
            ),
        )
    }
    val writes = rows.filter { it.isWrite }
    if (writes.size > K_MAX_PLAN_WRITE_STEPS) {
        return PlanCheckResult.Rejected(
            "写步骤 ${writes.size} 个超上限 $K_MAX_PLAN_WRITE_STEPS——" +
                "预期大量调用（逐日建条）请拆分多个计划分批提议",
        )
    }
    if (writes.isEmpty()) {
        return PlanCheckResult.Unnecessary("计划无写步骤（全部为只读探测），无需计划")
    }
    val writeServers = writes.map { it.step.server }.toSet()
    if (writeServers.size == 1) {
        return PlanCheckResult.Unnecessary(
            "写集仅涉单服务 ${writes.first().step.server}，按常规单步确认执行即可",
        )
    }
    return PlanCheckResult.Ok(
        writeSteps = writes,
        readRows = rows.filter { !it.isWrite },
    )
}
