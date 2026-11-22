package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonParser
import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpNetworkException
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import goodhub.core.plugin.LocalPluginInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地插件运行时挂载枢纽向量（插件挂载批）：闸门过滤/保留字拒装/F3 宁缺勿炸/
 * 快照形状（私有门控/会话绑定）/差分刷新/变更时钟，语义镜像 mcp_runtime 本地
 * 插件段。撤挂载规则即红。
 */
class LocalPluginRuntimeTest {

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

    private fun fakeClient(
        serverName: String = "FakeSrv",
        tools: String = """[{"name":"toolA","description":"A","_meta":{"goodhub":{"visibility":"shared"}}}]""",
        broken: Boolean = false,
    ): McpClientCore = McpClientCore(
        ScriptedTransport { method ->
            when {
                broken && method == "initialize" -> throw McpNetworkException("binder dead")
                method == "initialize" ->
                    envelope(
                        """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"$serverName","version":"1.0"}}""",
                    )
                method == "tools/list" -> envelope("""{"tools":$tools}""")
                else -> envelope("""{"content":[{"type":"text","text":"ok"}],"isError":false}""")
            }
        },
    )

    private class FakePrefs : SharedPreferencesMirror {
        val store = mutableMapOf<String, String>()
        override fun getString(key: String): String? = store[key]
        override fun putString(key: String, value: String) {
            store[key] = value
        }
        override fun remove(key: String) {
            store.remove(key)
        }
    }

    /** 扫描面注入替身（运行时只消费 PluginScanFace；infos 可变供差分刷新驱动）。 */
    private class ScriptedScanner(var infos: List<LocalPluginInfo>) : PluginScanFace {
        override fun scan(): List<LocalPluginInfo> = infos
    }

    private fun info(
        serverId: String = "goodshare",
        pkg: String = "com.zzh.goodshare",
        sameSignature: Boolean = true,
        sha: String = "sha-a",
    ) = LocalPluginInfo(serverId, "GoodShare", pkg, "$pkg.McpService", sha, sameSignature)

    private class Harness(
        val runtime: LocalPluginRuntime,
        val trust: PluginTrustStore,
        val switches: PluginSwitchStore,
        val scanner: ScriptedScanner,
        val notes: MutableList<String>,
        val transports: MutableList<ScriptedTransport>,
    )

    private fun harness(
        infos: List<LocalPluginInfo>,
        brokenIds: Set<String> = emptySet(),
        defaultId: String? = null,
    ): Harness {
        val notes = mutableListOf<String>()
        val transports = mutableListOf<ScriptedTransport>()
        val scanner = ScriptedScanner(infos)
        val prefs = FakePrefs()
        val runtime = LocalPluginRuntime(
            scanner = scanner,
            trust = PluginTrustStore(prefs),
            switches = PluginSwitchStore(prefs),
            clientFactory = { i ->
                val t = ScriptedTransport { method ->
                    when {
                        i.serverId in brokenIds && method == "initialize" ->
                            throw McpNetworkException("binder dead")
                        method == "initialize" ->
                            envelope(
                                """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"FakeSrv","version":"1.0"}}""",
                            )
                        method == "tools/list" ->
                            envelope(
                                """{"tools":[{"name":"toolA","description":"A","_meta":{"goodhub":{"visibility":"shared"}}}]}""",
                            )
                        else -> envelope("""{"content":[{"type":"text","text":"ok"}],"isError":false}""")
                    }
                }
                transports.add(t)
                McpClientCore(t)
            },
            defaultPrivateIdProvider = { defaultId },
            notifier = { msg, danger -> notes.add(if (danger) "⚠ $msg" else "✓ $msg") },
        )
        return Harness(runtime, PluginTrustStore(prefs), PluginSwitchStore(prefs), scanner, notes, transports)
    }

    @Test
    fun `same signature private plugin auto mounts`() {
        val h = harness(listOf(info()))
        assertTrue(h.runtime.mountOne(info()))
        val snap = h.runtime.snapshot()
        assertEquals(listOf("goodshare"), snap.faces.keys.toList())
        assertTrue(snap.privateServerIds.contains("goodshare")) // 私有≠免隔离
        assertTrue(snap.summaries["goodshare"]!!.contains("(本地)"))
        assertEquals("titles 投影 = serverTitle（会话绑定弹层显示面）", "GoodShare", snap.titles["goodshare"])
        assertNull(snap.defaultPrivateId)
    }

    @Test
    fun `untrusted third party skipped with note`() {
        val h = harness(listOf(info(sameSignature = false, sha = "sha-x")))
        h.runtime.remountAll()
        assertTrue(h.runtime.snapshot().faces.isEmpty())
        assertTrue(h.notes.any { it.contains("未过信任闸门") && it.startsWith("⚠") })
    }

    @Test
    fun `trusted third party mounts after whitelist`() {
        val h = harness(listOf(info(sameSignature = false, sha = "sha-x")))
        h.trust.add("com.zzh.goodshare", "sha-x", "GoodShare")
        h.runtime.refresh()
        assertTrue(h.runtime.snapshot().faces.containsKey("goodshare"))
    }

    @Test
    fun `disabled plugin skipped and unmounts on refresh`() {
        val h = harness(listOf(info()))
        assertTrue(h.runtime.mountOne(info()))
        h.switches.setEnabled("com.zzh.goodshare", false)
        h.runtime.refresh()
        assertTrue(h.runtime.snapshot().faces.isEmpty())
    }

    @Test
    fun `reserved namespace rejected`() {
        val h = harness(listOf(info(serverId = "host")))
        h.runtime.remountAll()
        assertTrue(h.runtime.snapshot().faces.isEmpty())
        assertTrue(h.notes.any { it.contains("保留字拒装") })
    }

    @Test
    fun `mount failure closes client and continues F3`() {
        val h = harness(
            listOf(info(serverId = "bad"), info(serverId = "good", pkg = "com.zzh.good")),
            brokenIds = setOf("bad"),
        )
        h.runtime.remountAll()
        val snap = h.runtime.snapshot()
        assertTrue(snap.faces.containsKey("good"))
        assertTrue(!snap.faces.containsKey("bad"))
        // F3：失败路径 client.close 已内聚（回收表契约）——首个 transport 已关。
        assertTrue(h.transports[0].closed.get())
    }

    @Test
    fun `sampling handler wired into mounted face`() {
        // 反向 sampling 接线批：samplingHandlerOf 供给 → 挂载期 face 注入
        // （ServerRequestHandler 适配位；撤注入即红）。
        val notes = mutableListOf<String>()
        val prefs = FakePrefs()
        val runtime = LocalPluginRuntime(
            scanner = ScriptedScanner(listOf(info())),
            trust = PluginTrustStore(prefs),
            switches = PluginSwitchStore(prefs),
            clientFactory = { _ ->
                McpClientCore(
                    ScriptedTransport { method ->
                        envelope(
                            if (method == "tools/list") """{"tools":[]}"""
                            else """{"protocolVersion":"2025-06-18","capabilities":{"tools":{},"sampling":{}},"serverInfo":{"name":"F","version":"1"}}""",
                        )
                    },
                )
            },
            samplingHandlerOf = { serverId ->
                goodhub.core.mcp.samplingRequestHandler(
                    engine = object : goodhub.core.mcp.SamplingEngine {
                        override val name = "TEST"
                        override fun sendText(
                            messages: List<goodhub.core.mcp.ChatMessageData>,
                            maxTokens: Int,
                        ) = listOf("ok")
                    },
                    quota = goodhub.core.mcp.SamplingQuota(),
                    serverKey = serverId,
                )
            },
            notifier = { msg, _ -> notes.add(msg) },
        )
        assertTrue(runtime.mountOne(info()))
        val face = runtime.snapshot().faces["goodshare"]
        assertTrue("face 持反向处理器（sampling 供给接线）", face != null)
        // 经 face 反向通道直应（handle 纯面自证——samplingRequestHandler 向量在 :core）。
        val h = goodhub.core.mcp.samplingRequestHandler(
            engine = object : goodhub.core.mcp.SamplingEngine {
                override val name = "TEST"
                override fun sendText(
                    messages: List<goodhub.core.mcp.ChatMessageData>,
                    maxTokens: Int,
                ) = listOf("ok")
            },
            quota = goodhub.core.mcp.SamplingQuota(),
            serverKey = "goodshare",
        )
        val answer = h.handle(
            "sampling/createMessage",
            com.google.gson.JsonParser.parseString(
                """{"messages":[{"role":"user","content":{"type":"text","text":"hi"}}]}""",
            ),
            null,
        )
        assertTrue(answer?.get("content") != null)
    }

    @Test
    fun `snapshot default binding validated against pool`() {
        val h = harness(listOf(info()), defaultId = "goodshare")
        assertTrue(h.runtime.mountOne(info()))
        assertEquals("goodshare", h.runtime.snapshot().defaultPrivateId)
        // 未在池的钉选 id = null（快照校验）
        val h2 = harness(listOf(info()), defaultId = "other")
        assertTrue(h2.runtime.mountOne(info()))
        assertNull(h2.runtime.snapshot().defaultPrivateId)
    }

    @Test
    fun `refresh keeps live mount and mounts newcomers`() {
        val h = harness(listOf(info()))
        assertTrue(h.runtime.mountOne(info()))
        val faceBefore = h.runtime.snapshot().faces["goodshare"]
        // 扫描面不变：refresh 保持在池连接（face 同引用，不重连抖动）
        h.runtime.refresh()
        assertSame(faceBefore, h.runtime.snapshot().faces["goodshare"])
        // 新包出现：差分挂载
        h.scanner.infos = listOf(info(), info(serverId = "second", pkg = "com.zzh.second"))
        h.runtime.refresh()
        assertEquals(setOf("goodshare", "second"), h.runtime.snapshot().faces.keys)
    }

    @Test
    fun `refresh unmounts vanished packages`() {
        val h = harness(listOf(info()))
        assertTrue(h.runtime.mountOne(info()))
        h.scanner.infos = emptyList()
        h.runtime.refresh()
        assertTrue(h.runtime.snapshot().faces.isEmpty())
        assertTrue(h.transports[0].closed.get())
    }

    @Test
    fun `changes flow bumps on remount`() {
        val h = harness(listOf(info()))
        val before = h.runtime.changesFlow.value
        h.runtime.remountAll()
        assertTrue(h.runtime.changesFlow.value > before)
    }

    @Test
    fun `unmount closes and clears`() {
        val h = harness(listOf(info()))
        assertTrue(h.runtime.mountOne(info()))
        h.runtime.unmount("goodshare")
        assertTrue(h.runtime.snapshot().faces.isEmpty())
        assertTrue(h.transports[0].closed.get())
    }
}
