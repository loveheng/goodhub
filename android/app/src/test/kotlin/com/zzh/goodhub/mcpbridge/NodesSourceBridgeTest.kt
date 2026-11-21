package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonParser
import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpClientFactory
import goodhub.core.mcp.McpClientFace
import goodhub.core.mcp.ServerEndpoint
import goodhub.core.mcp.ServerPrivacyTier
import goodhub.core.mcp.ServerProber
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 节点段真数据源桥向量（接线③ R4）：投影映射（tier/hasKey 实时真值）/ save
 * hasKey 现值锚 + 目录写联动差分刷新 / 令牌写联动 / 探活映射（online/authDenied）。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class NodesSourceBridgeTest {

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

    private fun runtime(store: ServerEndpointStoreBridge): RemoteServerRuntime = RemoteServerRuntime(
        store = store,
        clientFactory = { _, _ ->
            McpClientCore(object : TransportMirror {
                override fun send(body: String): SyncTransportResponse {
                    val m = runCatching {
                        JsonParser.parseString(body).asJsonObject.get("method")?.asString ?: ""
                    }.getOrDefault("")
                    val payload = if (m == "tools/list") {
                        """{"tools":[{"name":"t","description":"d"}]}"""
                    } else {
                        """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"F","version":"1"}}"""
                    }
                    return SyncTransportResponse(200, "application/json", """{"jsonrpc":"2.0","id":0,"result":$payload}""")
                }

                override fun sendStream(body: String): goodhub.core.mcp.StreamTransportResponse =
                    goodhub.core.mcp.StreamTransportResponse(200, "text/event-stream", emptyList())

                override fun close() {}
            })
        },
    )

    private fun fakeProber(online: Boolean, authDenied: Boolean = false): ServerProber =
        ServerProber(McpClientFactory { _, _ ->
            object : McpClientFace {
                override fun negotiate(): com.google.gson.JsonElement? =
                    if (online) JsonParser.parseString("{}")
                    else throw goodhub.core.mcp.McpNetworkException("refused", statusCode = if (authDenied) 401 else null)

                override fun call(
                    method: String,
                    params: com.google.gson.JsonObject?,
                ): com.google.gson.JsonElement? = JsonParser.parseString("""{"tools":[{},{},{}]}""")

                override fun close() {}
            }
        })

    private fun ep(id: String, tier: ServerPrivacyTier = ServerPrivacyTier.PRIVATE) =
        ServerEndpoint(id = id, name = "服务$id", endpoint = "http://x/$id/mcp", tier = tier)

    @Test
    fun `投影映射含分层与hasKey实时真值`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("nsb").toFile()
        val store = ServerEndpointStoreBridge(File(dir, "mcp_servers.json"), MemSecure())
        store.save(listOf(ep("a"), ep("b", tier = ServerPrivacyTier.PUBLIC)))
        store.setApiKey("a", "sk-1")
        val bridge = NodesSourceBridge(store, runtime(store), fakeProber(true))
        val list = bridge.load()
        assertEquals(2, list.size)
        assertTrue("tier=PRIVATE → 私有", list[0].tierPrivate)
        assertFalse("tier=PUBLIC → 公共", list[1].tierPrivate)
        assertTrue("hasKey 实时读安全存储", list[0].hasKey)
        assertFalse(list[1].hasKey)
    }

    @Test
    fun `save保留hasKey现值锚并联动差分刷新`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("nsb2").toFile()
        val store = ServerEndpointStoreBridge(File(dir, "mcp_servers.json"), MemSecure())
        store.save(listOf(ep("a")))
        store.setApiKey("a", "sk-keep")
        val rt = runtime(store)
        val bridge = NodesSourceBridge(store, rt, fakeProber(true))
        val before = rt.changesFlow.value
        // UI 投影 hasKey=false（展示位缺省）回写——不得抹掉已存密钥。
        bridge.save(
            listOf(
                com.zzh.goodhub.ui.sections.ServerEndpointUi(
                    id = "a", name = "服务a", endpoint = "http://x/a/mcp",
                    enabled = true, hasKey = false, tierPrivate = true,
                ),
            ),
        )
        assertEquals("hasKey 现值锚（UI 展示值不回写存档）", "sk-keep", store.apiKey("a"))
        assertTrue("目录写联动差分刷新（变更时钟递增）", rt.changesFlow.value > before)
    }

    @Test
    fun `令牌写联动刷新`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("nsb3").toFile()
        val store = ServerEndpointStoreBridge(File(dir, "mcp_servers.json"), MemSecure())
        store.save(listOf(ep("a")))
        val rt = runtime(store)
        val bridge = NodesSourceBridge(store, rt, fakeProber(true))
        val before = rt.changesFlow.value
        bridge.setApiKey("a", "sk-new")
        assertEquals("sk-new", store.apiKey("a"))
        assertTrue(rt.changesFlow.value > before)
    }

    @Test
    fun `探活映射在线与待授权分灰阶`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("nsb4").toFile()
        val store = ServerEndpointStoreBridge(File(dir, "mcp_servers.json"), MemSecure())
        val online = NodesSourceBridge(store, runtime(store), fakeProber(online = true))
        val r = online.probe("http://x/mcp", null)
        assertTrue(r.online)
        assertEquals(3, r.toolCount)
        assertFalse(r.authDenied)
        // 401 → 待授权（Rose，禁与离线混灰阶）。
        val denied = NodesSourceBridge(store, runtime(store), fakeProber(online = false, authDenied = true))
        val d = denied.probe("http://x/mcp", null)
        assertFalse(d.online)
        assertTrue(d.authDenied)
    }
}
