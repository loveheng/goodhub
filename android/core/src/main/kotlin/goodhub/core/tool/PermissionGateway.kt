package goodhub.core.tool

import com.google.gson.JsonObject
import goodhub.core.actor.Actor
import goodhub.core.tool.parsePrefixedToolName

/**
 * L1/L2 权限网关（语义源 lib/coordinator/permission_gateway.dart，M2-T4a，
 * ToolExecutor 装饰器，契约逐位镜像）——模型发起的 tools/call 进入执行环前的
 * 唯一权限裁决点。
 *
 * - L1（只读）静默执行，onNotice 通告药丸反馈；
 * - L2（写操作）经 [GateDelegate] 弹确认卡；拒绝包装 user_rejected Tool Result
 *   原地回传（isError=false：拒绝≠系统错误，T4b 熔断据此豁免）；
 * - 裁决按「是否显式声明」（2026-10-21 修订，原 C2「双缺从严」条款下线）：
 *   显式 destructiveHint:true / readOnlyHint:false → L2，readOnlyHint:true → L1，
 *   **未声明 hints → L1**（hints 选择性下发，缺席 ≠ 有副作用——classify 为裁决 SSOT）；
 * - 会话豁免（拍板 C7）：内存态不落盘，resetSessionGrants 供会话结束/Abort 调用；
 * - 管辖边界（拍板 C5）：只管 AgentLoop 内模型发起的调用；任务管道不经本网关。
 */

/** 权限级：L1 只读（静默+药丸）/ L2 写操作（拦截+确认卡）。 */
enum class GatewayLevel { L1_READ_ONLY, L2_WRITE }

/** L1 静默执行 / 会话豁免放行 / planGrant 放行的药丸通告（L2 确认卡不经此通道）。 */
data class ToolNotice(
    val toolName: String,
    val viaSessionGrant: Boolean,
    /** true = 凭已确认计划授权放行（planGrant 免卡 ≠ 免视，UI 仍展示弱化）。 */
    val viaPlanGrant: Boolean = false,
)

/** 计划授权源（编排 B1）：planGrant 在位时，冻结集内非毁坏写免卡放行。 */
fun interface PlanGrantSource {
    /** (serverId, toolName) 是否在已确认计划的冻结集内（用户未剔除步）。 */
    fun grants(serverId: String, toolName: String): Boolean
}

/** 提交用户确认的 L2 待决调用（确认卡参数区数据源）。 */
data class ToolPendingConfirmation(val toolName: String, val argumentsJson: String)

/** L2 确认卡的裁决回执。 */
data class GateDecision(
    val approved: Boolean,
    /** false 时为拒绝理由（Rejected(reason) 回传模型原地修正）。 */
    val reason: String? = null,
    /** 拍板 C7：本会话记住该工具（仅 approved 时生效）。 */
    val rememberSession: Boolean = false,
)

/**
 * 确认卡委托（UI T4c 实现；测试注入假件）。null delegate = 无确认界面（AI
 * 入口/无人值守），L2 一律拒绝——保守缺省，严禁静默放行。
 */
fun interface GateDelegate {
    fun confirm(pending: ToolPendingConfirmation): GateDecision
}

/** tools/list 注解目录条目镜像（loadCatalog 输入最小面）。 */
interface CatalogEntry {
    val name: String
    val annotations: Map<String, Any?>?
}

class PermissionGateway(
    /** 被装饰的真实执行环（McpToolFace）。 */
    private val inner: ToolExecutor,
    /** null delegate = 无确认界面（L2 一律拒绝——保守缺省）。 */
    private val delegate: GateDelegate? = null,
    private val onNotice: ((ToolNotice) -> Unit)? = null,
    /** 计划授权源（编排 B1；null = 无计划授权，全部走既有 L1/L2 裁决）。 */
    private val planGrants: PlanGrantSource? = null,
    /** 调用主体（W1-S05；null = 宿主 owner 语义）。 */
    private val actor: Actor? = null,
    /**
     * 外置会话豁免集（owner = 调用方声明作用域；null = 实例自持）。跨请求重建
     * 链的路径（PC 网关每请求 buildGuardedChain）必须外置，否则「本网关会话
     * 记住该工具」随请求即弃（T3.11 联调实证复选框落空）。C7 语义不变：内存态
     * 不落盘，清空权在外置 owner（网关 stop 即清）。
     */
    sessionGrantsStore: MutableSet<String>? = null,
) : ToolExecutor {

    /** tools/list annotations 目录（loadCatalog 全量刷新，§8 缓存失效语义）。 */
    private val annotationsCatalog = mutableMapOf<String, Map<String, Any?>?>()

    /** 会话豁免集（C7：内存态，会话结束/Abort 清空）。 */
    private val sessionGrants: MutableSet<String> = sessionGrantsStore ?: mutableSetOf()

    /** tools/list 后全量刷新注解目录（§8：目录变更即全量重挂，不留旧能力）。 */
    fun loadCatalog(tools: List<CatalogEntry>) {
        annotationsCatalog.clear()
        for (t in tools) annotationsCatalog[t.name] = t.annotations
    }

    /** 注解目录查询面（PlanGuard 围栏复用同一份目录——禁第二判定源）。 */
    fun annotationsFor(prefixedName: String): Map<String, Any?>? = annotationsCatalog[prefixedName]

    /** 会话结束 / Abort 时清空豁免（C7：豁免不跨会话存活）。 */
    fun resetSessionGrants() {
        sessionGrants.clear()
    }

    /**
     * 裁决矩阵（§8 缺口1，公开供单测直测）：显式声明优先——destructiveHint:true
     * → L2（破坏性最严，压过 readOnlyHint）；readOnlyHint:false → L2；
     * readOnlyHint:true → L1；**未声明 hints → L1**（hints 选择性下发，缺席
     * ≠ 有副作用）。
     */
    fun classify(toolName: String, annotations: Map<String, Any?>?): GatewayLevel {
        val destructive = annotations?.get("destructiveHint")
        if (destructive is Boolean && destructive) return GatewayLevel.L2_WRITE
        val hintReadOnly = (annotations?.get("readOnlyHint") as? Boolean)
        return if (hintReadOnly != null) {
            if (hintReadOnly) GatewayLevel.L1_READ_ONLY else GatewayLevel.L2_WRITE
        } else {
            GatewayLevel.L1_READ_ONLY
        }
    }

    /**
     * 主体感知的有效裁决（W1-S05）：跨 App 主体不适用「未声明 hints → L1 静默
     * 放行」缺省——该缺省是宿主自有生态的信任推定，外部 App 场景下未打标服务
     * 的写操作必进确认层；显式 readOnlyHint:true 仍 L1（打标面跨主体通用）。
     */
    fun effectiveLevel(toolName: String, annotations: Map<String, Any?>?): GatewayLevel {
        val level = classify(toolName, annotations)
        val isCrossApp = actor != null && actor != Actor.Owner
        if (!isCrossApp) return level
        val explicitReadOnly = (annotations?.get("readOnlyHint") as? Boolean) == true
        if (level == GatewayLevel.L1_READ_ONLY && !explicitReadOnly) {
            return GatewayLevel.L2_WRITE // 未声明 hints：跨 App 主体必进确认层
        }
        return level
    }

    /**
     * 子动作级精判（GoodHub 私有扩展 `annotations.readOnlyActions`）：混合分类
     * （destructiveHint=true 因含 W 档子动作）中，R 档子动作凭插件显式清单免
     * L2 确认卡——清单是插件对自己动作只读性的权威声明；action 不在清单内，
     * 一律维持原裁决不降级（default-deny）。
     *
     * 坏形调用直通（拍板 2026-12-21）：args 可解析但**缺 action 键**时同样放行
     * 直达插件——插件派发层对缺 action 恒拒（MISSING_ACTION + 枚举清单，无任何
     * 执行），模型据此快速自纠；清单缺席 / args 不可解析 / action 在清单外，
     * 维持原裁决不降级。
     */
    private fun refineByAction(
        level: GatewayLevel,
        call: AssembledToolCall,
        annotations: Map<String, Any?>?,
    ): GatewayLevel {
        if (level != GatewayLevel.L2_WRITE) return level
        val readOnly = annotations?.get("readOnlyActions") as? List<*> ?: return level
        val args = runCatching {
            com.google.gson.JsonParser.parseString(call.argumentsJson).asJsonObject
        }.getOrNull() ?: return level
        val action = args.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: run {
            // 坏形调用（缺 action）：插件侧恒拒不执行，直通换错误反馈提速自纠
            onNotice?.invoke(ToolNotice(toolName = call.name, viaSessionGrant = false))
            return GatewayLevel.L1_READ_ONLY
        }
        return if (action in readOnly) GatewayLevel.L1_READ_ONLY else level
    }

    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        val annotations = annotationsCatalog[call.name]
        val level = refineByAction(effectiveLevel(call.name, annotations), call, annotations)
        if (level == GatewayLevel.L1_READ_ONLY) {
            onNotice?.invoke(ToolNotice(toolName = call.name, viaSessionGrant = false))
            return inner.execute(call)
        }
        // planGrant 通道（编排 B1）：冻结集内非毁坏写免卡放行。毁坏性显式排除
        // （D1）；授权按 (serverId, toolName) 裸对判定。放行≠免视。
        if (planGrants != null) {
            val parsed = parsePrefixedToolName(call.name)
            val destructive = (annotationsCatalog[call.name]?.get("destructiveHint") as? Boolean) == true
            if (parsed != null && !destructive && planGrants.grants(parsed.first, parsed.second)) {
                onNotice?.invoke(ToolNotice(toolName = call.name, viaSessionGrant = false, viaPlanGrant = true))
                return inner.execute(call)
            }
        }
        if (call.name in sessionGrants) {
            onNotice?.invoke(ToolNotice(toolName = call.name, viaSessionGrant = true))
            return inner.execute(call)
        }
        val gate = delegate ?: return rejected("宿主无确认界面（L2 写操作需人工确认，无人值守一律拒绝）")
        val decision = try {
            gate.confirm(ToolPendingConfirmation(toolName = call.name, argumentsJson = call.argumentsJson))
        } catch (e: Exception) {
            // DEGRADE: 确认界面异常按拒绝处理（保守缺省防静默放行），不留痕会丢现场。
            return rejected("确认界面异常: $e")
        }
        if (decision.approved) {
            if (decision.rememberSession) sessionGrants.add(call.name)
            return inner.execute(call)
        }
        return rejected(decision.reason)
    }

    /** §12 Rejected(reason)：user_rejected 包装为正常 Tool Result 原地回传——
     * isError=false（拒绝非系统错误，模型读 status 自行修正重调，不计熔断）。 */
    private fun rejected(reason: String?) = ToolExecutionResult(
        content = JsonObject().apply {
            addProperty("status", "user_rejected")
            addProperty("reason", reason ?: "用户拒绝")
        }.toString(),
        isError = false,
    )
}
