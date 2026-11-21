package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.DiscoveryExecutor
import goodhub.core.tool.PermissionGateway
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor
import goodhub.core.tool.ToolExecutorLayer
import goodhub.core.tool.composeToolExecutorChain

/**
 * 本机工具执行链组装（语义源 lib/coordinator/local_tool_chain.dart，T6 链路序
 * 唯一 owner，契约逐位镜像；native-migration §4.2 合流三步之「装配枢纽重写」）。
 *
 * 链序（T6 设计）：Loop → Guarded → Discovery → SkillActivation → Hydration →
 * Gateway(PermissionGateway) → LocalResource → MemoryTool → ToolRouter(fallback)。
 *
 * 链构造经唯一装配器（架构债 #19 根治）：层按「优先级高 → 低」给出、折叠方向
 * 固定逐层向外——调用点无法再写出「inner 指向链中段」的丢层形态。
 */

/** 连接韧性路由镜像（guardExecute = 离线窗口整体丢弃、不重放）。 */
interface GuardedConnectionMirror {
    fun guardExecute(run: () -> ToolExecutionResult): ToolExecutionResult
}

/** GuardedExecutor：工具执行按 server 路由到对应连接守门；无前缀工具透传。 */
class GuardedExecutor(
    private val connections: Map<String, GuardedConnectionMirror>,
    private val router: goodhub.core.tool.ToolRouter,
    private val inner: ToolExecutor,
) : ToolExecutor {
    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        val sid = router.serverFor(call.name)
        val conn = sid?.let { connections[it] }
        if (conn != null) return conn.guardExecute { inner.execute(call) }
        return inner.execute(call)
    }
}

/** 链装配产物。 */
class LocalToolChain(
    val executor: ToolExecutor,
    val gateway: PermissionGateway,
)

/**
 * 组装本机工具执行链（T6 链路序唯一 owner）。层按「优先级高 → 低」、折叠方向
 * 固定逐层向外（架构债 #19）；planState == null = 不挂计划围栏层（网关 headless
 * 装配无编排语义，PlanGuard 原生化后挂载）。
 */
fun composeLocalToolChain(
    connections: Map<String, GuardedConnectionMirror>,
    router: goodhub.core.tool.ToolRouter,
    skillActivation: ToolExecutorLayer,
    hydration: ToolExecutorLayer,
    /** 网关层工厂（接收折叠 inner 构造 PermissionGateway——禁预构建实例丢链）。 */
    gatewayFactory: (ToolExecutor) -> PermissionGateway,
    localResource: ToolExecutorLayer? = null,
    memoryTool: ToolExecutorLayer,
    /** serverId → 一行摘要（get_connected_apps 目录；缺省空 = 诚实无摘要）。 */
    serverSummaries: Map<String, String> = emptyMap(),
): LocalToolChain {
    var gatewayRef: PermissionGateway? = null
    val layers = buildList {
        add(ToolExecutorLayer { inner -> GuardedExecutor(connections, router, inner) })
        add(ToolExecutorLayer { inner -> DiscoveryExecutor(router, inner, serverSummaries = serverSummaries) })
        add(skillActivation)
        add(hydration)
        // 计划围栏（编排 B1）：PlanProposalTool → PlanGuard → Gateway（铁律链序
        // ——围栏在网关之前，阶段外写不产生确认卡）——planState 原生化后挂载。
        add(ToolExecutorLayer { inner ->
            gatewayFactory(inner).also { gatewayRef = it }
        })
        if (localResource != null) add(ToolExecutorLayer { inner -> localResource.build(inner) })
        add(memoryTool)
    }
    val executor = composeToolExecutorChain(layers, fallback = router)
    return LocalToolChain(executor = executor, gateway = gatewayRef!!)
}

private fun PermissionGateway.buildLayer(inner: ToolExecutor): ToolExecutor = this.let { gw ->
    object : ToolExecutor {
        override fun execute(call: AssembledToolCall): ToolExecutionResult = gw.execute(call)
    }.let { inner }
}
