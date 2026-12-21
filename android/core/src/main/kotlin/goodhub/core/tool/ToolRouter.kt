package goodhub.core.tool

/**
 * ToolRouter——多 Server 前缀隔离路由注册表（Dart `tool_router.dart` 语义镜像，
 * P1 工具链抽纯；M4-T6，规格 SSOT architecture.md §1/§7/§14）。
 *
 * - **不是装饰器**：对外工具名 `<serverId>__<toolName>`（双下划线仅分隔符，
 *   各段自身不含 `__`），[execute] 剥前缀路由——face 收裸名，server 侧零感知；
 * - **激活集会话粒度**（§15）：router 实例随会话建；未激活 server 的调用 →
 *   isError 引导先激活（幻觉调用防线）；
 * - **私有槽位单一独占（D-C）**：Run 内恒消费启动时捕获的不可变快照，Run 中途
 *   变异造成撕裂被构造禁止；切域 pending 提交点 = ToolResultMessage 落历史之后。
 */

/** 前缀分隔符（coding-standards §5.6：双下划线仅作两段分隔符）。 */
const val TOOL_NAMESPACE_SEP = "__"

/** 拆 `<serverId>__<toolName>`；不合规（无分隔符/空段/段内含 `__`）返回 null。 */
fun parsePrefixedToolName(name: String): Pair<String, String>? {
    val i = name.indexOf(TOOL_NAMESPACE_SEP)
    if (i <= 0 || i == name.length - TOOL_NAMESPACE_SEP.length) return null
    val serverId = name.substring(0, i)
    val toolName = name.substring(i + TOOL_NAMESPACE_SEP.length)
    if (TOOL_NAMESPACE_SEP in serverId || TOOL_NAMESPACE_SEP in toolName) return null
    return serverId to toolName
}

/** 工具 schema 镜像（门族判定所需子集；annotations/meta 原文原样保留）。 */
data class ToolSchemaMirror(
    val name: String,
    val description: String,
    val parametersSchema: String? = null,
    val visibility: String? = null,
    /** tools/list annotations 原文（L1/L2 网关 classify 裁决源；缺失 = null）。 */
    val annotations: Map<String, Any?>? = null,
    /** `_meta.goodhub.visibility` 是否显式声明（false = 未声明兜底；UI 三态 pill 判据）。 */
    val visibilityDeclared: Boolean = false,
)

/** 工具面镜像（单 server 直达面：schema 缓存 + 裸名执行）。 */
interface McpToolFaceMirror {
    val cachedSchemas: List<ToolSchemaMirror>
    fun execute(call: AssembledToolCall): ToolExecutionResult
}

class ToolRouter(
    faces: Map<String, McpToolFaceMirror>,
    /** 私有服务 id 集（Provider×Tier）；不在集内 = public（缺省公共，沉默即公共面）。 */
    val privateServerIds: Set<String> = emptySet(),
) : ToolExecutor {
    private val faces: Map<String, McpToolFaceMirror> = faces.toMap()

    /** 已激活 server 集（会话粒度；JIT 元工具写，T6-3 接线）。 */
    val activatedServers = mutableSetOf<String>()

    /** 单一私有槽位（D-C）：抢占即替换，无需额外闸门；public 不进槽位（常驻）。 */
    var activePrivateServerId: String? = null

    // ---- Run 边界快照隔离（prompt-mgmt §8.2.1）----

    private var runSlot: String? = null
    private var hasRunSlot = false

    // ---- pending 切域事务（§8.2.2 提交点 = ToolResultMessage 落历史之后）----

    private var pendingSlot: String? = null
    private var hasPending = false

    // ---- 断连降级 pending 标记（§8.2.1 僵尸槽位自愈）----

    private var pendingSlotInvalid = false

    /** 生效槽位：Run 内恒为启动快照（防 Run 中途变异撕裂）；Run 外 = 活跃槽位。 */
    val effectiveSlot: String?
        get() = if (hasRunSlot) runSlot else activePrivateServerId

    /**
     * Run 边界收敛 + 快照捕获：① 断连 pending 标记生效（僵尸槽位自愈，显式切
     * 域请求优先）；② 应用未提交切域 pending（Run 末未提交场景的兜底收敛）；
     * ③ 捕获本 Run 槽位快照。返回降级通告文本（null = 无降级）。
     */
    fun beginRun(): String? {
        var notice: String? = null
        if (pendingSlotInvalid) {
            val current = activePrivateServerId
            if (hasPending) {
                // 显式切域请求优先：提交到新槽位（新槽存活与否由下一 Run 实测）。
                activePrivateServerId = pendingSlot
            } else if (current != null) {
                activePrivateServerId = null
                notice = "⚠ 私有服务 $current 已掉线，本会话降级纯公共模式" +
                    "（私有工具面已摘除，恢复后需重新 use_server）"
            }
            hasPending = false
            pendingSlot = null
            pendingSlotInvalid = false
        } else if (hasPending) {
            activePrivateServerId = pendingSlot
            hasPending = false
            pendingSlot = null
        }
        runSlot = activePrivateServerId
        hasRunSlot = true
        return notice
    }

    /** Run 收尾：丢弃快照与未提交 pending（提交前 Abort → 槽位保持原状）。 */
    fun endRun() {
        hasRunSlot = false
        runSlot = null
        hasPending = false
        pendingSlot = null
    }

    /** use_server/activate 的槽位请求入口：只写 pending，不动活跃槽位。null = 清空槽位。 */
    fun requestSlot(serverId: String?) {
        pendingSlot = serverId
        hasPending = true
    }

    /** ②（2026-12-21 E2E 实证）：use_server/activate 同轮即时生效——提交 pending
     *  并刷新 Run 内快照，后续 execute 当轮即可走新私有域。maskTool 投影仍锚
     *  Run 启动快照（plan 期捕获），不受本刷新影响。 */
    fun commitSlotNow(serverId: String?) {
        pendingSlot = serverId
        hasPending = true
        commitPendingSlot()
        if (hasRunSlot) runSlot = activePrivateServerId
    }

    /**
     * 切域事务提交点：已 pending 的槽位请求落到活跃槽位。提交前取消/失败不调用
     * 本方法（pending 随 [endRun] 丢弃），提交后取消/失败不回滚（切换是显式意图）。
     */
    fun commitPendingSlot() {
        if (!hasPending) return
        activePrivateServerId = pendingSlot
        hasPending = false
        pendingSlot = null
        pendingSlotInvalid = false // 新槽位 = 显式意图，撤销僵尸降级标记
    }

    /**
     * 断连联动（§8.2.1）：掉线的是当前激活私有服务 → 只写 pending 降级标记，
     * Run 边界（[beginRun]）统一收敛生效——正在执行的 Run 快照不受影响；
     * 禁幽灵上下文（死服务的 prompt + 空工具继续注入）。
     */
    fun markPrivateServerOffline(serverId: String) {
        if (activePrivateServerId == serverId && !hasPending && !pendingSlotInvalid) {
            pendingSlotInvalid = true
        }
    }

    val serverCount: Int get() = faces.size
    val serverIds: List<String> get() = faces.keys.toList()

    fun faceOf(serverId: String): McpToolFaceMirror? = faces[serverId]

    companion object {
        /** 前缀化工具名（装配层下发 tools 列表与 loadCatalog 用）。 */
        fun prefixed(serverId: String, toolName: String): String = "$serverId$TOOL_NAMESPACE_SEP$toolName"
    }

    /** 前缀名 → 来源 serverId；宿主本地工具（无前缀）→ null。 */
    fun serverFor(prefixedName: String): String? = parsePrefixedToolName(prefixedName)?.first

    /** 某服务的前缀化 schema 列表（face.listTools 结果 + 前缀改写，原文原样保留）。 */
    fun schemasFor(serverId: String): List<ToolSchemaMirror> {
        val face = faces[serverId] ?: return emptyList()
        return face.cachedSchemas.map { s ->
            ToolSchemaMirror(
                name = prefixed(serverId, s.name),
                description = s.description,
                parametersSchema = s.parametersSchema,
                visibility = s.visibility,
                annotations = s.annotations,
                visibilityDeclared = s.visibilityDeclared,
            )
        }
    }

    /** 全部服务的激活前缀化 schema（JIT 激活后下发面；T6-3 消费）。 */
    fun activatedSchemas(): List<ToolSchemaMirror> =
        activatedServers.flatMap { schemasFor(it) }

    /**
     * 工具面三段式确定序（P1-4 / SSOT §7.4 / §8.2）：
     * `[全部 public 按 (serverId, toolName) 排序] → [单一 active private 尾部]`
     * ——公共前缀恒定命中缓存，切换私有域只重排尾部块。
     */
    fun focusedSchemas(): List<ToolSchemaMirror> {
        val publics = mutableListOf<ToolSchemaMirror>()
        for (id in faces.keys.filter { it !in privateServerIds }.sorted()) {
            publics += sortedSchemasFor(id)
        }
        val priv = effectiveSlot
        if (priv == null || !faces.containsKey(priv)) return publics
        return publics + sortedSchemasFor(priv)
    }

    /** 单服务 schema 按 toolName 字典序固定（上游 tools/list 返回序不可控）。 */
    private fun sortedSchemasFor(serverId: String): List<ToolSchemaMirror> =
        schemasFor(serverId).sortedBy { it.name }

    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        val parsed = parsePrefixedToolName(call.name)
        if (parsed == null) {
            // 空名调用已在 accumulator 结算层丢弃；能到达这里的必是非空裸名 =
            // 幻觉服务工具。话术双受众：回填模型上下文 + 熔断卡 lastError 给用户。
            return ToolExecutionResult(
                content = "工具名 ${call.name} 不是可用工具——服务工具名须带 " +
                    "<server_id>${TOOL_NAMESPACE_SEP}<tool> 前缀（如 " +
                    "misc${TOOL_NAMESPACE_SEP}foo）；不确定可用工具时先用 " +
                    "get_connected_apps 查看、use_server 锁定服务；" +
                    "无需工具时直接回复文本即可",
                isError = true,
            )
        }
        val (serverId, bareName) = parsed
        val face = faces[serverId]
            ?: return ToolExecutionResult(
                content = "服务 $serverId 未挂载（可能离线）——" +
                    "用 get_connected_apps 查看当前可用服务",
                isError = true,
            )
        if (serverId !in privateServerIds) {
            // public 常驻（§1.6）：仅保留激活集守门（挂载即默认全激活）。
            if (serverId !in activatedServers) {
                return ToolExecutionResult(
                    content = "服务 $serverId 未激活——" +
                        "先调用 activate_server_tools(server_id: \"$serverId\") " +
                        "加载其工具，再重试",
                    isError = true,
                )
            }
        } else if (effectiveSlot != serverId) {
            // 私有槽位门控（D-C）：未占槽 / 被其他私有域抢占 → 引导 use_server。
            // 读快照：Run 内新切域的私有工具下一 Run 才进面，本 Run 幻觉调用被拦。
            val holder = effectiveSlot
            return ToolExecutionResult(
                content = if (holder == null) {
                    "私有服务 $serverId 未激活——" +
                        "用 use_server(server_id: \"$serverId\") 占用私有槽位"
                } else {
                    "私有槽位当前由 $holder 占用（单一私有域独占），" +
                        "不可调用 $serverId——" +
                        "先 use_server(server_id: \"$serverId\") 抢占槽位，" +
                        "或 use_server(server_id: \"all\") 清空"
                },
                isError = true,
            )
        }
        return face.execute(AssembledToolCall(call.id, bareName, call.argumentsJson))
    }
}
