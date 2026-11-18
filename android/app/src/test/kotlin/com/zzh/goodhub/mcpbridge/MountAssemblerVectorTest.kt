package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.MCP_PROTOCOL_VERSION
import goodhub.core.mcp.StreamTransportResponse
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.plugin.LocalPluginInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2｜3c 挂载循环契约向量候选（源 = mcp_runtime.dart _assembleInner 实测行为锚定；待人工过目固化）。 */
class MountAssemblerVectorTest {

    private fun okClient() = McpClientCore(object : goodhub.core.mcp.TransportMirror {
        override fun send(body: String) = if (body.contains("initialize"))
            SyncTransportResponse(200, "application/json", """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"$MCP_PROTOCOL_VERSION","capabilities":{"tools":{}},"serverInfo":{"name":"S1"}}}""")
        else
            SyncTransportResponse(200, "application/json", """{"jsonrpc":"2.0","id":1,"result":{}}""")
        override fun sendStream(body: String) = StreamTransportResponse(200, "application/json", emptyList())
    })

    private fun brokenClient() = McpClientCore(object : goodhub.core.mcp.TransportMirror {
        override fun send(body: String): SyncTransportResponse = throw goodhub.core.mcp.McpNetworkException("refused")
        override fun sendStream(body: String) = StreamTransportResponse(200, "application/json", emptyList())
    })

    private fun assembler(vararg clients: McpClientCore): MountAssembler {
        val queue = clients.toMutableList()
        return MountAssembler(
            clientFactory = { _, _ -> if (queue.isEmpty()) okClient() else queue.removeAt(0) },
            apiKeyReader = { null },
            notifier = { _, _ -> },
        )
    }

    @Test
    fun reservedNamespaceRejectedWithoutClientCreation() {
        var created = 0
        val a = MountAssembler(
            clientFactory = { _, _ -> created++; okClient() },
            apiKeyReader = { null },
            notifier = { _, _ -> },
        )
        assertFalse(a.mount("host", "宿主", "http://x", shared = null))
        assertEquals(0, created) // 拒装不建 client
        assertEquals(0, a.partialClients.size)
    }

    @Test
    fun f3CloseOnNegotiateFailure() {
        val a = assembler(brokenClient())
        assertFalse(a.mount("e1", "E1", "http://x", shared = null))
        assertEquals(1, a.partialClients.size) // 已入回收表
        // F3：失败即关——close 走 TransportMirror 层，此处以 mount 返回 false + 不入 faces 为证
        assertTrue("e1" !in a.faces)
    }

    @Test
    fun successMountProducesSummary() {
        val a = assembler(okClient())
        assertTrue(a.mount("e1", "My Server", "http://x", shared = null))
        assertEquals("S1 Tier 2", a.summaries["e1"]) // serverName 优先 + tier 注入
    }

    @Test
    fun sharedBorrowSkipsNegotiation() {
        val shared = object : SharedFaceMirror {
            var refreshed = 0
            override fun hasCachedTools() = false
            override fun refreshTools() { refreshed++ }
            override fun addProgressListener(listener: ProgressCallback) {}
            override fun removeProgressListener(listener: ProgressCallback) {}
        }
        var created = 0
        val a = MountAssembler(
            clientFactory = { _, _ -> created++; okClient() },
            apiKeyReader = { null },
            notifier = { _, _ -> },
        )
        assertTrue(a.mount("e1", "Shared", "http://x", shared = shared))
        assertEquals(0, created) // 借用：跳过新建/协商/连接
        assertEquals(1, shared.refreshed) // 空目录先刷新
        assertEquals("Shared (共享能力源)", a.summaries["e1"])
        assertEquals(1, a.borrowedListeners.size) // 借用面登记
    }

    @Test
    fun mountLocalSkipsDuplicateServerId() {
        val a = assembler(okClient(), okClient())
        val info = LocalPluginInfo("s1", "T", "p", "S")
        assertTrue(a.mountLocal(info, { okClient() }, shared = null))
        assertFalse(a.mountLocal(info, { okClient() }, shared = null)) // 同 id 去重
    }
}
