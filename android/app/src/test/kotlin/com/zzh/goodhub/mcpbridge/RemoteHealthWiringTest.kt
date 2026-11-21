package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.StreamTransportResponse
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 远程端点健康调度接线向量（健康调度批）：心跳探活 → ConnectionHealthState
 * （连续失败判 offline）→ McpConnectionCore 重连编排（D18 断连回告 + D17 差分
 * 清洗 + T4-4 积压回告）→ notifier 通告。tick 显式直驱（零真实定时器）。
 */
class RemoteHealthWiringTest {

    private class ScriptedHttpTransport : TransportMirror {
        var serverDown = false
        var toolNames = listOf("toolA", "toolGone")

        override fun send(body: String): SyncTransportResponse {
            val method = Regex("\"method\":\"([^\"]+)\"").find(body)?.groupValues?.get(1) ?: ""
            if (serverDown && method != "initialize") {
                throw goodhub.core.mcp.McpNetworkException("connection refused")
            }
            val result = when (method) {
                "initialize" ->
                    """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"FakeSrv","version":"1.0"}}"""
                "tools/list" -> {
                    val tools = toolNames.joinToString(",") { n ->
                        """{"name":"$n","description":"d","_meta":{"goodhub":{"visibility":"shared"}}}"""
                    }
                    """{"tools":[$tools]}"""
                }
                "resources/list" -> """{"resources":[]}"""
                else -> """{"content":[{"type":"text","text":"ok"}],"isError":false}"""
            }
            return SyncTransportResponse(
                statusCode = 200,
                contentType = "application/json",
                body = rpcEnvelope(result),
            )
        }

        override fun sendStream(body: String): StreamTransportResponse =
            throw AssertionError("sendStream 不在健康调度向量路径")

        override fun close() {}
    }

    private class MemSecure : SecureKeyValue {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String) {}
        override fun delete(key: String) {}
    }

    /** harness 返回句柄 + notifier 通告收集（回告断言面）+ 可控传输。 */
    private class Harness(
        val handle: RemoteServerRuntime.HealthHandle,
        val notes: MutableList<String>,
        val transport: ScriptedHttpTransport,
    )

    private fun harness(tempDir: File): Harness {
        val notes = mutableListOf<String>()
        val transport = ScriptedHttpTransport()
        val client = McpClientCore(transport)
        val face = LocalPluginFace(serverId = "srv_1", client = client)
        face.listTools()
        val runtime = RemoteServerRuntime(
            store = ServerEndpointStoreBridge(File(tempDir, "mcp_servers.json"), MemSecure()),
            clientFactory = { _, _ -> client },
            notifier = { msg, _ -> notes += msg },
        )
        val handle = runtime.buildHealthHandle("srv_1", "测试服务", client, face)
        handle.core.markActivated(setOf("toolA", "toolGone"))
        return Harness(handle, notes, transport)
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = createTempDir()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createTempDir(): File {
        val d = java.nio.file.Files.createTempDirectory("hw").toFile()
        return d
    }

    @Test
    fun `心跳连续失败判 offline`() {
        withTempDir { dir ->
            val h = harness(dir)
            h.handle.scheduler.tick() // 首探成功：unknown→online
            assertFalse(h.handle.core.isOffline)
            h.transport.serverDown = true // server 下线
            h.handle.scheduler.tick() // 失败 1（degraded）
            assertFalse(h.handle.core.isOffline)
            h.handle.scheduler.tick() // 失败 2 → offline 判定
            assertTrue(h.handle.core.isOffline)
        }
    }

    @Test
    fun `恢复 online 触发重连与激活集差分清洗`() {
        withTempDir { dir ->
            val h = harness(dir)
            h.handle.scheduler.tick() // 首探成功
            h.transport.serverDown = true
            h.handle.scheduler.tick(); h.handle.scheduler.tick() // 两次失败 → offline
            h.handle.core.noteBacklogDropped(2) // 离线窗口积压
            // server 恢复且清单差分：toolGone 下线。
            h.transport.serverDown = false
            h.transport.toolNames = listOf("toolA")
            h.handle.scheduler.tick()
            assertFalse(h.handle.core.isOffline)
            assertEquals(setOf("toolA"), h.handle.core.activatedToolNamesSnapshot)
            assertEquals(0, h.handle.core.droppedBacklogCount) // 恢复回告后清零
        }
    }

    @Test
    fun `断连与重连差分经 notifier 通告`() {
        withTempDir { dir ->
            val h = harness(dir)
            h.handle.scheduler.tick() // 首探成功
            h.transport.serverDown = true
            h.handle.scheduler.tick(); h.handle.scheduler.tick() // offline
            h.handle.core.noteBacklogDropped(1)
            h.transport.serverDown = false
            h.transport.toolNames = listOf("toolA")
            h.handle.scheduler.tick() // 恢复 → 重连 → 差分
            assertTrue(h.notes.any { it.contains("断连") && it.contains("不重放") })
            assertTrue(h.notes.any { it.contains("重连完成") && it.contains("toolGone") })
            assertEquals(0, h.handle.core.droppedBacklogCount)
        }
    }
}

private fun rpcEnvelope(json: String) =
    """{"jsonrpc":"2.0","id":1,"result":$json}"""
