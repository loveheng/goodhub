package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonParser
import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpNetworkException
import goodhub.core.mcp.ServerEndpoint
import goodhub.core.mcp.ServerPrivacyTier
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 远程端点运行时挂载枢纽向量（接线③ R2；同构 LocalPluginRuntime 形态）：
 * enabled 闸门差分 / tier 私有分层 / 钉选校验在池 / 保留字拒装 / F3 宁缺勿炸 /
 * merge 合并。撤接线规则即红。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class RemoteServerRuntimeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 脚本化传输（initialize + tools/list 罐头；close 观测位）。 */
    private class ScriptedTransport(
        private val responder: (method: String) -> String,
    ) : TransportMirror {
        var closed = java.util.concurrent.atomic.AtomicBoolean(false)
            private set

        override fun send(body: String): SyncTransportResponse {
            val method = runCatching {
                JsonParser.parseString(body).asJsonObject.get("method")?.takeIf {
                    it.isJsonPrimitive && it.asJsonPrimitive.isString
                }?.asString ?: ""
            }.getOrDefault("")
            return SyncTransportResponse(200, "application/json", responder(method))
        }

        override fun sendStream(body: String): goodhub.core.mcp.StreamTransportResponse =
            goodhub.core.mcp.StreamTransportResponse(200, "text/event-stream", listOf("data: " + responder(""), ""))

        override fun close() {
            closed.set(true)
        }
    }

    private fun envelope(payload: String) = """{"jsonrpc":"2.0","id":0,"result":$payload}"""

    private class MemPrefs : SharedPreferencesMirror {
        val store = mutableMapOf<String, String>()
        override fun getString(key: String): String? = store[key]
        override fun putString(key: String, value: String) {
            store[key] = value
        }
        override fun remove(key: String) {
            store.remove(key)
        }
    }

    private class MemSecure : SecureKeyValue {
        val store = mutableMapOf<String, String>()
        override fun read(key: String): String? = store[key]
        override fun write(key: String, value: String) {
            store[key] = value
        }
        override fun delete(key: String) {
            store.remove(key)
        }
    }

    /** 目录驱动（真文件 store）：端点列表重写 → 差分刷新消费。 */
    private class Dir {
        val file: File = java.nio.file.Files.createTempDirectory("rsr").toFile().resolve("mcp_servers.json")
        val secure = MemSecure()
        val store = ServerEndpointStoreBridge(file, secure)

        fun set(endpoints: List<ServerEndpoint>) = store.save(endpoints)
    }

    private fun harness(
        endpoints: List<ServerEndpoint>,
        brokenIds: Set<String> = emptySet(),
        defaultId: String? = null,
    ): Harness {
        val notes = mutableListOf<String>()
        val transports = mutableListOf<ScriptedTransport>()
        val dir = Dir()
        dir.set(endpoints)
        val runtime = RemoteServerRuntime(
            store = dir.store,
            // 端点 → id 由 URL 约定解析（ep() 构造 endpoint 含 id），目录重写不失效。
            clientFactory = { endpoint, _ ->
                val id = endpoint.trimEnd('/').split("/").let { it[it.size - 2] }
                val t = ScriptedTransport { method ->
                    when {
                        id in brokenIds && method == "initialize" -> throw McpNetworkException("refused")
                        method == "initialize" ->
                            envelope(
                                """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"FakeSrv","version":"1.0"}}""",
                            )
                        method == "tools/list" ->
                            envelope("""{"tools":[{"name":"toolA","description":"A","_meta":{"goodhub":{"visibility":"shared"}}}]}""")
                        else -> envelope("""{"content":[{"type":"text","text":"ok"}],"isError":false}""")
                    }
                }
                transports.add(t)
                McpClientCore(t)
            },
            defaultPrivateIdProvider = { defaultId },
            notifier = { msg, danger ->
                notes += (if (danger) "⚠" else "✓") + msg
            },
        )
        return Harness(runtime, dir, notes, transports)
    }

    private class Harness(
        val runtime: RemoteServerRuntime,
        val dir: Dir,
        val notes: MutableList<String>,
        val transports: MutableList<ScriptedTransport>,
    )

    private fun simpleFactory() = { _: String, _: String? ->
        McpClientCore(
            ScriptedTransport { m ->
                envelope(
                    if (m == "tools/list") """{"tools":[]}"""
                    else """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"F","version":"1"}}""",
                )
            },
        )
    }

    private fun ep(
        id: String = "srv_a",
        name: String = "服务A",
        tier: ServerPrivacyTier = ServerPrivacyTier.PRIVATE,
        enabled: Boolean = true,
    ) = ServerEndpoint(id = id, name = name, endpoint = "http://x/$id/mcp", tier = tier, enabled = enabled)

    @Test
    fun `快照形状含私有分层与标题投影`() {
        val h = harness(
            listOf(ep(tier = ServerPrivacyTier.PRIVATE), ep(id = "srv_pub", tier = ServerPrivacyTier.PUBLIC)),
        )
        h.runtime.refresh()
        val snap = h.runtime.snapshot()
        assertEquals(setOf("srv_a", "srv_pub"), snap.faces.keys)
        assertEquals("tier=PRIVATE 进单槽门控集", setOf("srv_a"), snap.privateServerIds)
        assertEquals("服务A", snap.titles["srv_a"])
        assertNull("未钉选 → defaultId null", snap.defaultPrivateId)
    }

    @Test
    fun `钉选校验在池`() {
        val h = harness(listOf(ep()), defaultId = "srv_a")
        h.runtime.refresh()
        assertEquals("srv_a", h.runtime.snapshot().defaultPrivateId)
        // 未在池的钉选 id = null（快照校验，诚实回退）。
        val h2 = harness(listOf(ep()), defaultId = "other")
        h2.runtime.refresh()
        assertNull(h2.runtime.snapshot().defaultPrivateId)
    }

    @Test
    fun `禁用端点不挂载且恢复重挂`() {
        val h = harness(listOf(ep(enabled = false)))
        h.runtime.refresh()
        assertTrue("卸载态不进池（配置保留）", h.runtime.snapshot().faces.isEmpty())
        // 开关恢复 → 差分重挂（重开即恢复）。
        h.dir.set(listOf(ep(enabled = true)))
        h.runtime.refresh()
        assertEquals(setOf("srv_a"), h.runtime.snapshot().faces.keys)
    }

    @Test
    fun `差分刷新摘除与保留连接`() {
        val h = harness(listOf(ep(id = "srv_a"), ep(id = "srv_b")))
        h.runtime.refresh()
        val faceBefore = h.runtime.snapshot().faces["srv_a"]
        // 目录不变：refresh 保持在池连接（face 同引用，不重连抖动）。
        h.runtime.refresh()
        assertSame(faceBefore, h.runtime.snapshot().faces["srv_a"])
        // srv_a 消失 + srv_c 新增：差分摘除与挂载。
        h.dir.set(listOf(ep(id = "srv_b"), ep(id = "srv_c")))
        h.runtime.refresh()
        assertEquals(setOf("srv_b", "srv_c"), h.runtime.snapshot().faces.keys)
        assertTrue("摘除即断连", h.transports[0].closed.get())
    }

    @Test
    fun `保留字拒装与 F3 失败即关继续`() {
        // host 保留字：拒装 + 通告，不炸整轮。
        val h1 = harness(listOf(ep(id = "host"), ep(id = "srv_ok")))
        h1.runtime.refresh()
        assertEquals(setOf("srv_ok"), h1.runtime.snapshot().faces.keys)
        assertTrue(h1.notes.any { it.contains("保留字拒装") })
        // 协商失败：close + 通告 + 继续挂其余（F3）。
        val h2 = harness(listOf(ep(id = "bad"), ep(id = "good")), brokenIds = setOf("bad"))
        h2.runtime.refresh()
        assertEquals(setOf("good"), h2.runtime.snapshot().faces.keys)
        assertTrue("失败路径 client.close 已内聚", h2.transports[0].closed.get())
        assertTrue(h2.notes.any { it.contains("挂载失败") })
    }

    @Test
    fun `merge 合并双快照与钉选本地缺省远端兜底`() {
        val local = LocalPluginRuntime.Snapshot(
            faces = mapOf("goodshare" to object : goodhub.core.tool.McpToolFaceMirror {
                override val cachedSchemas = emptyList<goodhub.core.tool.ToolSchemaMirror>()
                override fun execute(call: goodhub.core.tool.AssembledToolCall) =
                    goodhub.core.tool.ToolExecutionResult("L", isError = false)
            }),
            connections = emptyMap(),
            summaries = mapOf("goodshare" to "GoodShare (本地)"),
            titles = mapOf("goodshare" to "GoodShare"),
            privateServerIds = setOf("goodshare"),
            defaultPrivateId = null,
        )
        val remote = RemoteServerRuntime.Snapshot(
            faces = mapOf("srv_a" to object : goodhub.core.tool.McpToolFaceMirror {
                override val cachedSchemas = emptyList<goodhub.core.tool.ToolSchemaMirror>()
                override fun execute(call: goodhub.core.tool.AssembledToolCall) =
                    goodhub.core.tool.ToolExecutionResult("R", isError = false)
            }),
            connections = emptyMap(),
            summaries = mapOf("srv_a" to "服务A"),
            titles = mapOf("srv_a" to "服务A"),
            privateServerIds = setOf("srv_a"),
            defaultPrivateId = "srv_a",
        )
        val merged = RemoteServerRuntime.merge(local, remote)
        assertEquals(setOf("goodshare", "srv_a"), merged.faces.keys)
        assertEquals(setOf("goodshare", "srv_a"), merged.privateServerIds)
        assertEquals("钉选合并：本地缺省 → 远端兜底", "srv_a", merged.defaultPrivateId)
        // 全 null 合并 = 诚实空快照。
        val none = RemoteServerRuntime.merge(null, null)
        assertTrue(none.faces.isEmpty())
        assertNull(none.defaultPrivateId)
    }
}
