package goodhub.core.tool

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 工具链向量对拍（P1｜9，向量候选以 Dart 源实现行为为锚，待人工过目固化）：
 * 链装配不变式 / 前缀解析围栏 / 路由门控 / Run 边界槽位事务。
 */
class ToolChainVectorTest {
    private fun call(name: String, args: String = "{}") = AssembledToolCall("call_1", name, args)

    private fun face(name: String) = object : McpToolFaceMirror {
        override val cachedSchemas = listOf(
            ToolSchemaMirror(name = name, description = "d", visibility = "shared"),
        )
        override fun execute(call: AssembledToolCall) =
            ToolExecutionResult(content = "face:${call.name}", isError = false)
    }

    // —— 链装配：不变式（架构债 #19 防线） ——

    @Test
    fun chain_all_layers_on_chain_first_is_outermost() {
        val visited = mutableListOf<String>()
        val chain = composeToolExecutorChain(
            listOf(
                ToolExecutorLayer { inner ->
                    ToolExecutor { call ->
                        visited.add("outer")
                        if (call.name == "outer__x") ToolExecutionResult("outer-hit", false)
                        else inner.execute(call)
                    }
                },
                ToolExecutorLayer { inner ->
                    ToolExecutor { call ->
                        visited.add("mid")
                        if (call.name == "mid__x") ToolExecutionResult("mid-hit", false)
                        else inner.execute(call)
                    }
                },
            ),
        )
        // 首位最先命中且短路
        assertEquals(ToolExecutionResult("outer-hit", false), chain.execute(call("outer__x")))
        assertEquals(listOf("outer"), visited)
        // 未命中 → 逐层向内，恰好穿过全部层（内层不被丢弃）
        assertEquals(ToolExecutionResult("mid-hit", false), chain.execute(call("mid__x")))
        assertEquals(listOf("outer", "outer", "mid"), visited)
        // 末端兜底 = 显式拒绝
        val r = chain.execute(call("nobody__x"))
        assertTrue(r.isError && "兜底拒绝" in r.content)
    }

    @Test
    fun chain_explicit_fallback_and_empty_layers() {
        val explicit = ToolExecutor { ToolExecutionResult("fb", false) }
        assertEquals("fb", composeToolExecutorChain(emptyList(), fallback = explicit).execute(call("a__b")).content)
        assertEquals("fb", composeToolExecutorChain(listOf(ToolExecutorLayer { it }), fallback = explicit).execute(call("a__b")).content)
    }

    // —— 前缀解析围栏 ——

    @Test
    fun router_parse_prefixed_name() {
        assertEquals("srv" to "foo", parsePrefixedToolName("srv__foo"))
        assertNull(parsePrefixedToolName("noface")) // 无分隔符
        assertNull(parsePrefixedToolName("__foo")) // 空段（前）
        assertNull(parsePrefixedToolName("srv__")) // 空段（后）
        assertNull(parsePrefixedToolName("a__b__c")) // 段内含 __
    }

    // —— 路由门控：四类拒绝 + 两条放行 ——

    private fun router(): ToolRouter {
        val router = ToolRouter(
            faces = mapOf(
                "pub" to face("p"),
                "priv" to face("q"),
                "other" to face("o"),
            ),
            privateServerIds = setOf("priv"),
        )
        router.activatedServers.add("pub")
        return router
    }

    private fun ToolRouter.run(name: String) = execute(call(name))

    @Test
    fun router_bare_name_is_hallucination_rejected() {
        val r = router().run("bare_tool")
        assertTrue(r.isError && r.content.contains("不是可用工具") && r.content.contains("get_connected_apps"))
    }

    @Test
    fun router_unmounted_server_rejected_not_thrown() {
        val r = router().run("ghost__x")
        assertTrue(r.isError && r.content.contains("ghost 未挂载"))
    }

    @Test
    fun router_public_unactivated_guides_activation() {
        val router = ToolRouter(faces = mapOf("pub2" to face("p")), privateServerIds = emptySet())
        val r = router.run("pub2__x")
        assertTrue(r.isError && r.content.contains("activate_server_tools(server_id: \"pub2\")"))
    }

    @Test
    fun router_public_activated_strips_prefix_to_bare() {
        val r = router().run("pub__x")
        assertEquals("face:x", r.content) // face 收裸名 x（前缀已剥），server 侧零感知
        assertEquals(!r.isError, true)
    }

    @Test
    fun router_private_slot_gating_holder_and_empty() {
        val router = router()
        // 槽位空 → 引导占用
        val r1 = router.run("priv__x")
        assertTrue(r1.isError && r1.content.contains("私有服务 priv 未激活"))
        // 槽位被其他私有域占用 → 引导抢占/清空
        router.activePrivateServerId = "other"
        val r2 = router.run("priv__x")
        assertTrue(r2.isError && r2.content.contains("由 other 占用"))
    }

    @Test
    fun router_private_with_slot_passes() {
        val router = router()
        router.activePrivateServerId = "priv"
        assertEquals("face:x", router.run("priv__x").content) // 裸名 x 透传
    }

    // —— Run 边界槽位事务 ——

    @Test
    fun router_run_snapshot_isolates_mid_run_mutation() {
        val router = router()
        router.activePrivateServerId = "priv"
        router.beginRun()
        router.requestSlot("other") // Run 内切域请求并提交（构造上模拟竞态）
        router.commitPendingSlot()
        assertEquals("priv", router.effectiveSlot) // Run 内恒为启动快照
        router.endRun()
        assertEquals("other", router.effectiveSlot) // Run 外 = 活跃槽位（已提交）
    }

    @Test
    fun router_zombie_slot_self_heals_with_notice() {
        val router = router()
        router.activePrivateServerId = "priv"
        router.markPrivateServerOffline("priv")
        val notice = router.beginRun()
        assertTrue(notice != null && notice.contains("priv 已掉线"))
        assertNull(router.activePrivateServerId) // 降纯公共模式
        router.endRun()
    }

    @Test
    fun router_explicit_switch_overrides_offline_degrade() {
        val router = router()
        router.activePrivateServerId = "priv"
        router.markPrivateServerOffline("priv")
        router.requestSlot("other") // 显式切域请求优先于僵尸降级
        assertNull(router.beginRun()) // 无降级通告
        assertEquals("other", router.activePrivateServerId)
    }

    @Test
    fun router_pending_commit_after_tool_result_lands() {
        val router = router()
        router.requestSlot("priv")
        assertEquals(null, router.activePrivateServerId) // 提交前不动活跃槽位
        router.commitPendingSlot()
        assertEquals("priv", router.activePrivateServerId)
    }

    @Test
    fun router_endrun_discards_uncommitted_pending() {
        val router = router()
        router.requestSlot("priv")
        router.endRun() // 提交前 Abort → pending 丢弃，槽位保持原状
        assertNull(router.activePrivateServerId)
    }

    @Test
    fun router_new_explicit_intent_revokes_zombie_flag() {
        val router = router()
        router.activePrivateServerId = "priv"
        router.markPrivateServerOffline("priv")
        router.commitPendingSlot() // 无 pending → 早退，僵尸标记保留
        assertTrue(router.beginRun()?.contains("掉线") == true)
        // 第二段：掉线标记后显式切域提交 → 撤销僵尸标记，降级不生效
        val router2 = router()
        router2.activePrivateServerId = "priv"
        router2.markPrivateServerOffline("priv")
        router2.requestSlot("priv") // 显式重新占用同域
        router2.commitPendingSlot()
        assertNull(router2.beginRun()) // 显式意图撤销僵尸降级
        assertEquals("priv", router2.activePrivateServerId)
    }

    // —— schema 确定序 ——

    @Test
    fun router_focused_schemas_public_first_sorted_private_tail() {
        val router = ToolRouter(
            faces = mapOf(
                "b_srv" to face("n2"),
                "a_srv" to face("n1"),
                "priv" to face("q"),
            ),
            privateServerIds = setOf("priv"),
        )
        router.activatedServers.addAll(setOf("b_srv", "a_srv"))
        router.activePrivateServerId = "priv"
        assertEquals(
            listOf("a_srv__n1", "b_srv__n2", "priv__q"),
            router.focusedSchemas().map { it.name }, // public 恒前部且有序，私有尾部
        )
        assertEquals(listOf("b_srv", "a_srv", "priv"), router.serverIds) // 注册序不改写
    }
}
