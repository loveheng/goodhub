package com.zzh.goodhub.chat

import goodhub.core.plugin.LocalPluginInfo
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.GateDecision
import goodhub.core.tool.GateDelegate
import goodhub.core.tool.McpToolFaceMirror
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolSchemaMirror
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插件挂载批·链路接线向量：快照消费（faces/连接/摘要/私有单槽门控/会话绑定/
 * 注解目录进网关）+ 引擎与网关投影面。撤接线规则即红。
 */
class ChatRunExecutorFactoryPluginChainTest {

    private class FakeFace(private val reply: String) : McpToolFaceMirror {
        override val cachedSchemas = listOf(
            ToolSchemaMirror(
                name = "toolA",
                description = "A 工具",
                parametersSchema = """{"type":"object","properties":{"q":{"type":"string"}}}""",
                visibility = "private",
                annotations = mapOf<String, Any?>("readOnlyHint" to false),
            ),
            ToolSchemaMirror(
                name = "toolB",
                description = "B 工具",
                visibility = "shared",
            ),
        )

        override fun execute(call: AssembledToolCall) = ToolExecutionResult(reply, isError = false)
    }

    private fun snapshot(
        defaultPrivateId: String? = null,
        face: McpToolFaceMirror = FakeFace("OK-B"),
    ) = com.zzh.goodhub.mcpbridge.LocalPluginRuntime.Snapshot(
        faces = mapOf("goodshare" to face),
        connections = mapOf("goodshare" to com.zzh.goodhub.mcpbridge.LocalPluginConnection()),
        summaries = mapOf("goodshare" to "GoodShare (本地) Tier 2"),
        privateServerIds = setOf("goodshare"),
        defaultPrivateId = defaultPrivateId,
    )

    private fun info() = LocalPluginInfo("goodshare", "GoodShare", "com.zzh.goodshare", "Svc", "sha", true)

    @Test
    fun `private plugin gated behind use_server without binding`() {
        val executor = ChatRunExecutorFactory.buildGuardedChain(null, null, null, snapshot())
        val r = executor.execute(AssembledToolCall("c1", "goodshare__toolB", "{}"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("use_server"))
    }

    @Test
    fun `pinned default binding opens the private slot`() {
        val executor = ChatRunExecutorFactory.buildGuardedChain(null, null, null, snapshot(defaultPrivateId = "goodshare"))
        val r = executor.execute(AssembledToolCall("c1", "goodshare__toolB", "{}"))
        assertFalse(r.isError)
        assertEquals("OK-B", r.content)
    }

    // —— 会话绑定三态合并（会话接线批：Dart ConversationSession 语义镜像）——

    @Test
    fun `session binding overrides pinned default`() {
        // 会话绑定 id 覆盖钉选：defaultPrivateId 缺席也开门（绑定即真相）。
        val executor = ChatRunExecutorFactory.buildGuardedChain(
            null, null, null,
            snapshot(defaultPrivateId = null),
            sessionBound = "goodshare",
        )
        val r = executor.execute(AssembledToolCall("c1", "goodshare__toolB", "{}"))
        assertFalse(r.isError)
        assertEquals("OK-B", r.content)
    }

    @Test
    fun `session explicit public clears pinned default`() {
        // 显式公共（""）压过钉选：钉选在位也关门（用户主动回公共语义）。
        val executor = ChatRunExecutorFactory.buildGuardedChain(
            null, null, null,
            snapshot(defaultPrivateId = "goodshare"),
            sessionBound = "",
        )
        val r = executor.execute(AssembledToolCall("c1", "goodshare__toolB", "{}"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("use_server"))
    }

    @Test
    fun `session unbound falls back to pinned default`() {
        // 未绑定（null）→ 钉选回退（v1 钉选语义回归钉）。
        val executor = ChatRunExecutorFactory.buildGuardedChain(
            null, null, null,
            snapshot(defaultPrivateId = "goodshare"),
            sessionBound = null,
        )
        val r = executor.execute(AssembledToolCall("c1", "goodshare__toolB", "{}"))
        assertFalse(r.isError)
        assertEquals("OK-B", r.content)
    }

    @Test
    fun `plugin annotations drive L2 gate`() {
        // readOnlyHint=false → L2：null delegate（headless）= 拒绝（fail-closed 红线；
        // §12 语义 = user_rejected 结果回填，isError=false 拒绝非系统错误）。
        val headless = ChatRunExecutorFactory.buildGuardedChain(null, null, null, snapshot(defaultPrivateId = "goodshare"))
        val denied = headless.execute(AssembledToolCall("c1", "goodshare__toolA", "{}"))
        assertTrue(denied.content.contains("user_rejected"))
        assertTrue(denied.content.contains("L2"))
        // 有确认卡委托且批准 → 放行直达 face。
        val approving = ChatRunExecutorFactory.buildGuardedChain(
            GateDelegate { GateDecision(approved = true) },
            null,
            null,
            snapshot(defaultPrivateId = "goodshare"),
        )
        val r = approving.execute(AssembledToolCall("c1", "goodshare__toolA", "{}"))
        assertFalse(r.isError)
        assertEquals("OK-B", r.content)
    }

    @Test
    fun `discovery lists mounted plugin summary`() {
        val executor = ChatRunExecutorFactory.buildGuardedChain(null, null, null, snapshot())
        val r = executor.execute(AssembledToolCall("c1", "get_connected_apps", "{}"))
        assertFalse(r.isError)
        assertTrue(r.content.contains("goodshare"))
        assertTrue(r.content.contains("GoodShare (本地) Tier 2"))
        assertTrue(r.content.contains("use_server"))
    }

    @Test
    fun `engine schema projection prefixes and parses input schema`() {
        val schemas = ChatRunExecutorFactory.snapshotToolSchemas(snapshot())
        assertEquals(
            listOf("goodshare__toolA", "goodshare__toolB"),
            schemas.map { it.name },
        )
        val params = schemas[0].parametersSchema
        assertTrue(params is Map<*, *>)
        assertEquals("object", params?.get("type"))
        assertTrue(schemas[1].parametersSchema.isEmpty())
    }

    @Test
    fun `gateway projection only exposes shared tools`() {
        val projected = ChatRunExecutorFactory.gatewayToolSchemas(snapshot())
        assertEquals(listOf("goodshare__toolB"), projected.map { it.name })
        // private 工具不出网关（海关 F1.9：PC 投影只回 shared）
        assertTrue(projected.none { it.name == "goodshare__toolA" })
    }

    @Test
    fun `null snapshot keeps empty honest fallback`() {
        val executor = ChatRunExecutorFactory.buildGuardedChain(null, null, null, null)
        val r = executor.execute(AssembledToolCall("c1", "goodshare__toolB", "{}"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("未挂载"))
        assertTrue(ChatRunExecutorFactory.snapshotToolSchemas(null).isEmpty())
        assertTrue(ChatRunExecutorFactory.gatewayToolSchemas(null).isEmpty())
    }
}
