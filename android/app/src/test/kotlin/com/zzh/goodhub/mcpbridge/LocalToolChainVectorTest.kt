package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor
import goodhub.core.tool.McpToolFaceMirror
import goodhub.core.tool.PermissionGateway
import goodhub.core.tool.ToolExecutorLayer
import goodhub.core.tool.ToolRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2｜3c 链组装向量候选（源 = local_tool_chain.dart 实测行为锚定；待人工过目固化）。 */
class LocalToolChainVectorTest {

    private class TracingExecutor(val tag: String, val log: MutableList<String>) : ToolExecutor {
        override fun execute(call: AssembledToolCall): ToolExecutionResult {
            log.add(tag)
            return ToolExecutionResult(content = tag, isError = false)
        }
    }

    private fun conn(log: MutableList<String>) = object : GuardedConnectionMirror {
        override fun guardExecute(run: () -> ToolExecutionResult): ToolExecutionResult {
            log.add("guard")
            return run()
        }
    }

    private fun router(): ToolRouter {
        val faces = mapOf("srv1" to object : McpToolFaceMirror {
            override val cachedSchemas: List<goodhub.core.tool.ToolSchemaMirror> = emptyList()
            override fun execute(call: AssembledToolCall) = ToolExecutionResult(content = "face", isError = false)
        })
        return ToolRouter(faces = faces)
    }

    @Test
    fun guardedRoutesPrefixedToolThroughConnectionGuard() {
        val log = mutableListOf<String>()
        val router = router()
        router.activatedServers.add("srv1") // 挂载即默认全激活（T6：public 常驻）
        val chain = composeLocalToolChain(
            connections = mapOf("srv1" to conn(log)),
            router = router,
            skillActivation = ToolExecutorLayer { inner -> TracingExecutor("skill", log).also { } as ToolExecutor }
                .let { layer -> ToolExecutorLayer { inner -> inner } },
            hydration = ToolExecutorLayer { inner -> inner },
            gatewayFactory = { PermissionGateway(inner = it) },
            memoryTool = ToolExecutorLayer { inner -> inner },
        )
        val r = chain.executor.execute(AssembledToolCall("id", "srv1__t", "{}"))
        assertEquals("face", r.content)
        assertTrue(log.contains("guard")) // 前缀工具走连接守门（离线窗口整体丢弃）
    }

    @Test
    fun unprefixedToolPassesGuard() {
        val log = mutableListOf<String>()
        val chain = composeLocalToolChain(
            connections = mapOf("srv1" to conn(log)),
            router = router(),
            skillActivation = ToolExecutorLayer { inner -> inner },
            hydration = ToolExecutorLayer { inner -> inner },
            gatewayFactory = { PermissionGateway(inner = it) },
            memoryTool = ToolExecutorLayer { inner -> inner },
        )
        chain.executor.execute(AssembledToolCall("id", "get_connected_apps", "{}"))
        assertTrue(!log.contains("guard")) // 无前缀工具（JIT 元工具）透传守门
    }

    private fun innerPass() = ToolExecutor { ToolExecutionResult(content = "inner", isError = false) }
}
