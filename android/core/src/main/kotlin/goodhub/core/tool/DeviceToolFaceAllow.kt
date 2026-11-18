package goodhub.core.tool

import goodhub.core.ref.LocalResourceToolExecutor

/**
 * 端侧工具面判据（语义源 lib/coordinator/hybrid_assembly.dart，S2 纯聊天收口，
 * HybridCloudEngine.deviceToolPolicy 注入源，契约逐位镜像）：tools 全为宿主
 * 本地元工具 → 放行（端侧单发不产工具调用，元工具静默缺席 = 离线降级的可接受
 * 语义）；出现任何 MCP 服务端工具仍走云端编排（§2 硬约束本意不变）。
 *
 * 工具名一律引用各 owner 的单源常量（防字符串双源漂移——query_memory 曾漏单
 * 致纯聊天永不可端侧，回归钉 = 白名单覆盖测试）。
 */
fun deviceToolFaceAllow(tools: List<ToolSchemaMirror>): Boolean = tools.all { t ->
    val n = t.name
    n == DiscoveryExecutor.GET_CONNECTED_APPS ||
        n == DiscoveryExecutor.ACTIVATE_SERVER_TOOLS ||
        n == DiscoveryExecutor.USE_SERVER ||
        n == MemoryToolExecutor.UPDATE_TOOL_NAME ||
        n == MemoryToolExecutor.QUERY_TOOL_NAME ||
        n == LocalResourceToolExecutor.TOOL_NAME ||
        n == SkillActivationExecutor.TOOL_NAME ||
        n == "propose_task_plan" // PlanProposalTool.toolName 单源（plan 包常量待接线时收敛）
    }
