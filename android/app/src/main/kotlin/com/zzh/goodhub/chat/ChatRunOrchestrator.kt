package com.zzh.goodhub.chat

import goodhub.core.memory.MemoryGovernor
import goodhub.core.memory.MemoryKernel
import goodhub.core.memory.MemoryStoreView
import goodhub.core.memory.WorkspaceStateStoreView
import goodhub.core.memory.WorkspaceStreamFilter
import goodhub.core.session.ConversationSession

/**
 * Run 编排桥全量面（对位 lib/coordinator/chat_run_orchestrator.dart +
 * chat_send_use_case.dart，window-slim P1-A / P5｜1b）：chat_page._send 内联的
 * 「记忆内核接线 + 记忆冷热分层 + 系统前缀组装 + 归因数据 + maskTool + slot 写回
 * + governor 生命周期」收口至此——窗口回归收集配置、实现 UI 端口、把 Loop 事件
 * 流映射到轨道三件事。
 *
 * - **纯编排，零 UI**：不依赖 ui 层类型，UI 交互经回调签名回窗口；
 * - **路由 slot 面**（beginRun/effectiveSlot/写回）以 [RouterView] 注入位承载——
 *   生产实现接 mcpbridge 装配面（McpAssemblyCore/RoutesBridge）；
 * - **边界纪律**：不新增反向边（信任闸门等 UI 决策仍由窗口先行裁剪后传入）。
 */

/** 路由 slot 最小面（hybrid 路由编排对位；生产实现接 mcpbridge 路由桥）。 */
interface RouterView {
    /** Run 边界收敛：断连 pending 降级生效 + 未提交 pending 兜底收敛；返回降级通告（null = 无）。 */
    fun beginRun(): String?

    /** Run 收尾：丢快照 + 丢弃未提交 pending（§8.2.2 前置 Abort）。 */
    fun endRun()

    /** 切域事务提交点：把 pending 的 use_server 请求落到活跃槽位（Run 正常收尾=显式意图）。 */
    fun commitPendingSlot()

    /** 已激活私有服务快照（Run 启动后与 composeSystemPrompt 同拍同源）。 */
    val effectiveSlot: String?

    val serverIds: List<String>

    val privateServerIds: List<String>

    fun serverFor(toolName: String): String?

    val activatedServers: Set<String>
}

/** 一次 Run 的编排产物：窗口拿它喂 loop.run 与归因轨道。 */
class ChatRunPlan(
    val workspaceFilter: WorkspaceStreamFilter,
    val systemPrompt: String,
    val memSection: String,
    val contextFooter: String?,
    val maskTool: (String) -> Boolean,
    val memoryEntries: List<goodhub.core.memory.MemoryEntryView>,
    val droppedCount: Int,
    /** 断连降级通告（prompt-mgmt §8.2.1）；null = 无降级。 */
    val slotNotice: String?,
)

/** 会话级编排状态 owner（编排 B1）：总管模式开关；Run 收口聚合卡回调。 */
class ChatPlanState {
    /** 总管模式（弱模型兜底而非主路径；armed = phase-0 武装）。 */
    var armed: Boolean = false

    /** Run 收口聚合卡出口（null = 无渲染面）。 */
    var onAggregate: ((goodhub.core.plan.PlanAggregateRecord) -> Unit)? = null

    /** 编排 Run 启动：completed 态未被显式续跑 = 放弃续跑，冻结集清空回 idle。 */
    fun beginRun() { /* 冻结集/台账态归 PlanRunState 对位（编排 B1 深水面，随 P5｜3 接线） */ }
}

/** Run 编排 owner：每次 Run 由窗口经 [plan] 取编排产物、经 [writebackSlot] 收尾、
 * 经 [markRunEnded] 交还 TTL 判定起点。实例无跨 Run 态（除 governor 与 planState）。 */
class ChatRunOrchestratorKt(
    val memGovernor: MemoryGovernor = MemoryGovernor(),
    private val onPlanAggregate: ((goodhub.core.plan.PlanAggregateRecord) -> Unit)? = null,
) {

    /** 会话级编排状态 owner（多插件任务编排 B1）。 */
    val planState = ChatPlanState().also { it.onAggregate = onPlanAggregate }

    /**
     * Run 编排（Dart ChatRunPlan 组装语义）：
     * Run 边界收敛（slotNotice）→ planState.beginRun → In-band 提取面（workspace
     * filter）→ 记忆注入（D8 三层作用域）→ 冷热分层 systemTail → 静态前缀组装。
     */
    suspend fun plan(
        router: RouterView,
        memoryStore: MemoryStoreView,
        wsStates: WorkspaceStateStoreView?,
        conversationId: String,
        transcriptText: String,
        transcriptRounds: Int,
        recentHistory: String = "",
        baseSystemPrompt: String,
        onCapsule: (key: String, value: String, action: String, scope: String, undo: () -> Unit) -> Unit,
        onWriteFailure: ((key: String, scope: String) -> Unit)? = null,
        onText: ((String) -> Unit)? = null,
    ): ChatRunPlan {
        val slotNotice = router.beginRun()
        planState.beginRun()
        val slot = router.effectiveSlot
        // In-band 提取面（P2-6）：session 域落 wsStates；user/srv 域走 MemoryStore
        // keyed 映射（G1）；UI 胶囊与写失败经回调回窗口。
        val kernel = MemoryKernel(memoryStore)
        val workspaceFilter = kernel.buildFilter(
            wsStates = wsStates,
            conversationId = conversationId,
            onText = onText,
            onCapsule = { key, value, action, scope, undo ->
                // 记忆增量日志（§6.3/§6.7）：user/srv 域入 pending 池；session 域不进。
                if (scope != "session") {
                    memGovernor.record(action = action, scope = scope, key = key, value = value)
                }
                onCapsule(key, value, action, scope, undo)
            },
            onWriteFailure = onWriteFailure,
        )

        // M4-T2 记忆注入（D8 三层作用域）+ 超限可观测：作用域 = 全部已连服务。
        val memView = memoryStore.memoryView(router.serverIds)
        // 记忆冷热分层（§6）：transcript 测量（轮数/体量）由窗口传入。
        val transcriptTokens = goodhub.core.memory.estimateTokens(transcriptText)
        val memSection = memGovernor.assembleSystemTail(
            store = memoryStore,
            serverScopes = router.serverIds,
            transcriptRounds = transcriptRounds,
            transcriptTokens = transcriptTokens,
        )
        val contextFooter = memGovernor.renderFooter()
        val mountedSection = mountedServicesSection(router, emptyMap())

        // ①（2026-12-21 E2E 实证）：AgentLoop 每轮只吃单条 userPrompt——跨轮续做
        //（如 use_server 占槽后请用户「继续」）时下一轮模型看不到前文，续做结构性
        // 不可达。注入最近数轮对话（桥面预算收敛）+ 会话状态行。
        val historySection = recentHistory.takeIf { it.isNotEmpty() }
            ?.let { "## 会话近期上下文（仅供续接参考；本轮用户消息见对话末尾）\n$it" } ?: ""
        val sessionStateSection = buildString {
            append("## 会话状态\n")
            append("- 私有槽位：").append(router.effectiveSlot ?: "未占用").append("\n")
            append("- 已挂载服务：").append(router.serverIds.joinToString("、").ifEmpty { "无" })
        }
        return ChatRunPlan(
            workspaceFilter = workspaceFilter,
            // P1-3b（§8.1 断点 A）：静态角色前缀 + plan 约定段 + workspace 提取指令
            //（固定静态区追加）。SkillRegistry 组合面（skills.composeSystemPrompt）
            // 以静态直拼对位——skills 覆写面随 P5 收口批接线。
            systemPrompt = baseSystemPrompt +
                ChatRunOrchestratorKt.planConventionSection(armed = planState.armed) +
                WorkspaceStreamFilter.PROMPT_INSTRUCTIONS +
                listOf(historySection, sessionStateSection)
                    .filter { it.isNotEmpty() }
                    .joinToString(separator = "\n\n", prefix = "\n\n"),
            memSection = memSection,
            contextFooter = contextFooter.ifEmpty { null },
            // P3-2（D-H/§9.1）：已让位私有域的历史调用发送边界合成桩脱敏——
            // 判定源 = Run 启动快照（Run 中途切域不改写本 Run 投影）。
            maskTool = { name ->
                val sid = router.serverFor(name)
                sid != null && router.privateServerIds.contains(sid) && slot != sid
            },
            memoryEntries = memView.entries,
            droppedCount = memView.droppedCount,
            slotNotice = slotNotice,
        )
    }

    /** 会话绑定捕获（收尾）：本轮 use_server/activate 改写经三态写回契约落到会话元数据。 */
    fun writebackSlot(router: RouterView, session: ConversationSession) {
        // 先提交 pending 再丢快照（2026-11-22 真机缺陷修复）：endRun 先行会丢弃
        // use_server 的 pending——effectiveSlot 回退旧槽位并覆盖会话绑定，占槽
        // 跨轮不持久（下轮回钉选/旧域，模型被迫每轮重占槽）。
        router.commitPendingSlot()
        router.endRun() // Run 收尾：丢快照 + 丢弃未提交 pending（§8.2.2 前置 Abort）
        val slot = router.effectiveSlot
        if (slot != null) {
            session.bindPrivateServer(slot)
        } else if (!session.activePrivateServerId.isNullOrEmpty()) {
            session.unbindToPublic() // 曾绑定 → 本轮 use_server('all') 清空 = 显式公共
        }
    }

    /** §6.4 TTL 机会主义压实的判定起点：Run 结束时刻（governor 持有）。 */
    fun markRunEnded() = memGovernor.markRunEnded()

    companion object {
        /**
         * T6 静态首级摘要「## 已挂载服务」：状态分叉（2026-10-19，防幻觉直调熔断链）
         * ——无锁槽时按纯聊天模式定性（明示「工具不可用 + 可直接纯对话」正向出路）。
         */
        fun mountedServicesSection(router: RouterView, summaries: Map<String, String>): String {
            val slot = router.effectiveSlot
            val lines = router.serverIds.map { id ->
                "- $id: ${summaries[id] ?: "(无摘要)"}${lockMark(router, id)}"
            }
            val unboundPrivate = router.serverIds
                .filter { router.privateServerIds.contains(it) && it != slot }
            // 纯对话出路段仅在「完全无锁槽」时注入（用户拍板：未选中私有服务就当纯聊天）。
            val noPrivateLocked = slot == null && unboundPrivate.isNotEmpty()
            val first = router.serverIds.firstOrNull() ?: "server_id"
            val buffer = StringBuilder("\n\n## 已挂载服务（自动生成）\n")
                .append("工具名带服务前缀，格式 `<server_id>__<tool>`，例如 `${first}__get_item`。\n")
            if (noPrivateLocked) {
                buffer.append(
                    "当前会话未锁定私有服务，按纯聊天模式处理：能直接回答的" +
                        "直接以自然语言文本回答，不主动调用工具；宿主基础能力（公共面" +
                        "工具、记忆、技能）常驻可用。仅当任务确需某插件能力时，才用 " +
                        "use_server(server_id) 锁定其中一个后调用。\n",
                )
            }
            buffer
                .append("服务列表：\n${lines.joinToString("\n")}\n")
                .append(
                    if (noPrivateLocked) "未锁定服务用 get_connected_apps 查看、use_server 锁定。"
                    else "未激活服务用 get_connected_apps 查看、activate_server_tools 激活。",
                )
            return buffer.toString()
        }

        /** 多插件任务编排系统提示约定段（B1/D2 双入口之一：约定为主路径，总管开关为兜底）。 */
        fun planConventionSection(armed: Boolean): String {
            val header = "\n\n## 多插件任务编排（跨服务写任务）\n"
            val body = "当任务需要 ≥2 个不同服务的写操作配合完成时：先用各服务只读" +
                "工具探测并备齐写工具必填上下文（目标账本/分类/笔记本等 ID），" +
                "在发起首个跨服务写操作之前调用 propose_task_plan 提议计划——" +
                "每步 {id, server, tool 裸名, intent 一句话}，不带参数；写步骤 ≤8；" +
                "只列写步骤。计划确认后逐步执行剩余写步骤，调用带 _plan_step_id " +
                "标注归属。单服务写任务无需计划，直接调用（逐条确认）。\n"
            val armedLine = if (armed) {
                "当前为总管模式：计划确认前一切写操作会被拒绝并引导提议，" +
                    "严禁在计划确认前直接发起写操作。\n"
            } else {
                ""
            }
            return "$header$body$armedLine"
        }

        /** 服务行状态标记：私有看槽位（占槽无标记；未锁 = use_server），公共看激活集。 */
        private fun lockMark(router: RouterView, id: String): String =
            if (router.privateServerIds.contains(id)) {
                if (router.effectiveSlot == id) "" else " ［未锁定，需 use_server］"
            } else if (router.activatedServers.contains(id)) {
                ""
            } else {
                " ［未激活，需 activate_server_tools］"
            }
    }
}
