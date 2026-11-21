package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.plugin.LocalPluginInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 本地插件卡工具区数据源桥向量（节点卡 tools 源注入批）：快照 faces 缓存 →
 * ServerToolsEntry 三态映射（显式 shared / 显式 private / 未声明兜底），
 * 语义钉 Dart McpCatalogTool.fromSchema；未知 svcId = 空集诚实降级。
 */
class PluginToolsUiSourceBridgeTest {

    private class ScriptedTransport(
        private val responder: (method: String) -> String,
    ) : goodhub.core.mcp.TransportMirror {
        override fun send(body: String): goodhub.core.mcp.SyncTransportResponse {
            val method = runCatching {
                com.google.gson.JsonParser.parseString(body).asJsonObject.get("method")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: ""
            }.getOrDefault("")
            return goodhub.core.mcp.SyncTransportResponse(200, "application/json", responder(method))
        }

        override fun sendStream(body: String): goodhub.core.mcp.StreamTransportResponse =
            throw AssertionError("sendStream 不在工具源桥向量路径")

        override fun close() {}
    }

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

    /** 三态 + 未知取值四种工具形状（显式 shared / 显式 private / 未声明 / 未知值）。 */
    private fun harness(): LocalPluginRuntime {
        val prefs = FakePrefs()
        return LocalPluginRuntime(
            scanner = object : PluginScanFace {
                override fun scan(): List<LocalPluginInfo> = listOf(
                    LocalPluginInfo("goodshare", "GoodShare", "com.zzh.goodshare", "com.zzh.goodshare.McpService", "sha-a", true),
                )
            },
            trust = PluginTrustStore(prefs),
            switches = PluginSwitchStore(prefs),
            clientFactory = { _ ->
                val t = ScriptedTransport { method ->
                    when (method) {
                        "initialize" ->
                            """{"jsonrpc":"2.0","id":0,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"FakeSrv","version":"1.0"}}}"""
                        "tools/list" ->
                            """{"jsonrpc":"2.0","id":0,"result":{"tools":""" +
                                """[{"name":"shA","description":"共享","_meta":{"goodhub":{"visibility":"shared"}}},""" +
                                """{"name":"pvB","description":"显式私有","_meta":{"goodhub":{"visibility":"private"}}},""" +
                                """{"name":"unC","description":"未声明"},""" +
                                """{"name":"wkD","description":"未知取值","_meta":{"goodhub":{"visibility":"bogus"}}}""" +
                                """]}}"""
                        else ->
                            """{"jsonrpc":"2.0","id":0,"result":{"content":[{"type":"text","text":"ok"}],"isError":false}}"""
                    }
                }
                McpClientCore(t)
            },
            notifier = { _, _ -> },
        )
    }

    @Test
    fun `快照 faces 投影三态与计数`() {
        val runtime = harness()
        runtime.mountOne(LocalPluginInfo("goodshare", "GoodShare", "com.zzh.goodshare", "com.zzh.goodshare.McpService", "sha-a", true))
        val bridge = PluginToolsUiSourceBridge(runtime)
        val tools = runBlocking { bridge.loadServerTools("goodshare") }
        assertEquals(4, tools.size)
        val by = tools.associateBy { it.name }
        // 显式 shared：declared=true, shared=true。
        assertEquals(true to true, by.getValue("shA").let { it.declared to it.shared })
        // 显式 private：declared=true, shared=false（「私有」pill，防当坏插件）。
        assertEquals(true to false, by.getValue("pvB").let { it.declared to it.shared })
        // 未声明兜底：declared=false（「未声明」pill，防把兜底当刻意私有）。
        assertEquals(false to false, by.getValue("unC").let { it.declared to it.shared })
        // 未知取值：declared=true（字符串即算），visibility 归 private。
        assertEquals(true to false, by.getValue("wkD").let { it.declared to it.shared })
        // 共享计数口径：declared && shared = 1。
        assertEquals(1, tools.count { it.declared && it.shared })
    }

    @Test
    fun `未知 svcId 空集降级`() {
        val runtime = harness()
        val bridge = PluginToolsUiSourceBridge(runtime)
        val tools = runBlocking { bridge.loadServerTools("absent") }
        assertEquals(emptyList<com.zzh.goodhub.ui.cards.ServerToolsEntry>(), tools)
    }
}
