package goodhub.core.tool

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2｜3c JIT 发现元工具向量候选（源 = discovery_executor.dart 实测行为锚定；待人工过目固化）。 */
class DiscoveryExecutorVectorTest {

    private fun face(schemaCount: Int) = object : McpToolFaceMirror {
        override val cachedSchemas: List<ToolSchemaMirror> =
            (1..schemaCount).map { ToolSchemaMirror("t$it", "d") }
        override fun execute(call: AssembledToolCall): ToolExecutionResult =
            ToolExecutionResult(content = "unreachable", isError = false)
    }

    private fun router(): ToolRouter {
        val faces = linkedMapOf<String, McpToolFaceMirror>(
            "pub1" to face(3),
            "priv1" to face(2),
        )
        return ToolRouter(faces = faces, privateServerIds = setOf("priv1"))
    }

    private fun executor(router: ToolRouter, notes: MutableList<String> = mutableListOf()) =
        DiscoveryExecutor(
            router = router,
            inner = ToolExecutor { ToolExecutionResult(content = "inner", isError = false) },
            serverSummaries = mapOf("pub1" to "公共服务", "priv1" to "私有服务"),
            onActivation = { notes.add(it) },
        )

    private fun assemblerExec(ex: DiscoveryExecutor, method: String, serverId: String): ToolExecutionResult =
        ex.execute(AssembledToolCall("id", method, """{"server_id":"$serverId"}"""))

    @Test
    fun listAppsShowsStateMarks() {
        val r = executor(router()).execute(AssembledToolCall("id", "get_connected_apps", "{}"))
        assertTrue(r.content.contains("pub1: 公共服务"))
        assertTrue(r.content.contains("priv1: 私有服务 ［未锁定，需 use_server］"))
    }

    @Test
    fun activatePublicAddsToActivatedSet() {
        val router = router()
        val notes = mutableListOf<String>()
        val r = assemblerExec(executor(router, notes), "activate_server_tools", "pub1")
        assertTrue(r.content.contains("已激活服务 pub1"))
        assertTrue("pub1" in router.activatedServers)
        assertEquals(listOf("pub1"), notes) // 首次激活回调
        // 幂等：再次激活不重复回调
        assemblerExec(executor(router, notes), "activate_server_tools", "pub1")
        assertEquals(listOf("pub1"), notes)
    }

    @Test
    fun activateUnknownServerIdIsError() {
        val r = assemblerExec(executor(router()), "activate_server_tools", "ghost")
        assertTrue(r.isError)
        assertTrue(r.content.contains("未知 server_id: ghost"))
    }

    @Test
    fun activatePrivateGoesThroughPendingSlot() {
        val router = router()
        val r = assemblerExec(executor(router), "activate_server_tools", "priv1")
        assertTrue(r.content.contains("单一私有域"))
        // F5：提交前 Run 内槽位不变（pending 事务），提交点后生效
        assertEquals(null, router.activePrivateServerId)
        router.commitPendingSlot()
        assertEquals("priv1", router.activePrivateServerId)
    }

    @Test
    fun useServerAllRequestsSlotClear() {
        val router = router()
        router.requestSlot("priv1")
        router.commitPendingSlot()
        val r = assemblerExec(executor(router), "use_server", "all")
        assertTrue(r.content.contains("已请求清空私有槽位"))
        router.commitPendingSlot()
        assertEquals(null, router.activePrivateServerId)
    }

    @Test
    fun useServerPublicDegradesToIdempotentActivation() {
        val router = router()
        val r = assemblerExec(executor(router), "use_server", "pub1")
        assertTrue(r.content.contains("公共面（常驻，无需聚焦）"))
        assertTrue("pub1" in router.activatedServers)
    }

    @Test
    fun unknownToolPassesThroughToInner() {
        val r = executor(router()).execute(AssembledToolCall("id", "other_tool", "{}"))
        assertEquals("inner", r.content) // 其余透传 inner
    }

    @Test
    fun staticSchemasDeclareThreeMetaTools() {
        val schemas = DiscoveryExecutor.staticSchemas()
        assertEquals(3, schemas.size)
        assertEquals(listOf("get_connected_apps", "activate_server_tools", "use_server"), schemas.map { it.name })
    }
}
