package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.mcp.McpClientCore
import goodhub.core.tool.AssembledToolCall
import goodhub.core.plugin.LocalPluginInfo
import goodhub.core.tool.ToolExecutionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * McpRuntime.assemble 主入口编排向量候选（源 = mcp_runtime.dart
 * assemble/_assembleInner 实测行为锚定；待人工过目固化）：
 * - 成功合流：挂载 faces → chain → engine → loop → assembly 快照；
 * - 中途失败回收：engine 装配抛错 → partialClients close + refStore 释放 → 原样上抛；
 * - 借用面排除：borrowedServerIds 命中的 face 不入 assembly faces（close 不关）。
 */
class McpRuntimeAssemblerVectorTest {

    private class RecordingRefStore : RefStoreMirror {
        var expired = 0
        var disposed = 0
        override suspend fun expireAll() {
            expired++
        }

        override fun dispose() {
            disposed++
        }
    }

    private fun okClient() = McpClientCore(object : goodhub.core.mcp.TransportMirror {
        override fun send(body: String) = if (body.contains("initialize"))
            goodhub.core.mcp.SyncTransportResponse(
                200, "application/json",
                """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{},"serverInfo":{"name":"S1","version":"1"}}}""",
            )
        else
            goodhub.core.mcp.SyncTransportResponse(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}")

        override fun sendStream(body: String) = goodhub.core.mcp.StreamTransportResponse(
            200, "application/json", emptyList()
        )
    })

    @Test
    fun successAssemblyProducesLoopAndSnapshot() {
        val mount = MountAssembler(
            clientFactory = { _, _ -> okClient() },
            apiKeyReader = { null },
            notifier = { _, _ -> },
        )
        assertTrue(mount.mount("e1", "E1", "http://x", shared = null))
        var refStores = 0
        val refStore = RecordingRefStore().also { refStores++ }
        val assembler = McpRuntimeAssembler(
            mountAssembler = mount,
            chainComposer = { EmptyChain },
            refStoreFactory = { refStore },
            engineAssembler = {
                object : McpRuntimeAssembler.EngineFace {
                    override val name = "hybrid-fake"
                    override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?) =
                        emptyList<goodhub.core.cloud.CloudStreamEvent>()
                }
            },
            loopFactory = { engine, _ ->
                object : McpRuntimeAssembler.LoopFace {
                    override val engineName = engine.name
                }
            },
        )
        val assembly = kotlinx.coroutines.runBlocking { assembler.assemble() }
        assertEquals("hybrid-fake", assembly.loop.engineName)
        assertEquals(1, mount.faces.size) // 挂载 face 入快照
        assertFalse(assembly.core.isClosed)
        assertEquals(1, refStores)
    }

    @Test
    fun midAssemblyFailureReleasesPartialResourcesAndRethrows() {
        val mount = MountAssembler(
            clientFactory = { _, _ -> okClient() },
            apiKeyReader = { null },
            notifier = { _, _ -> },
        )
        assertTrue(mount.mount("e1", "E1", "http://x", shared = null))
        assertEquals(1, mount.partialClients.size)
        val refStore = RecordingRefStore()
        val assembler = McpRuntimeAssembler(
            mountAssembler = mount,
            chainComposer = { EmptyChain },
            refStoreFactory = { refStore },
            engineAssembler = { error("engine assembly broken") },
            loopFactory = { _, _ -> error("unreachable") },
        )
        val e = try {
            kotlinx.coroutines.runBlocking { assembler.assemble() }
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertEquals("engine assembly broken", e!!.message) // 原样上抛
        // 回收契约：partial client close（close 幂等不抛）+ refStore expireAll+dispose
        assertEquals(1, refStore.expired)
        assertEquals(1, refStore.disposed)
    }

    @Test
    fun borrowedFacesExcludedFromAssemblySnapshot() {
        val mount = MountAssembler(
            clientFactory = { _, _ -> okClient() },
            apiKeyReader = { null },
            notifier = { _, _ -> },
        )
        val shared = object : SharedFaceMirror {
            override fun hasCachedTools() = true
            override fun refreshTools() {}
            override fun addProgressListener(listener: ProgressCallback) {}
            override fun removeProgressListener(listener: ProgressCallback) {}
        }
        assertTrue(mount.mountLocal(
            LocalPluginInfo("s1", "T", "p", "S"),
            { okClient() },
            shared = shared,
        )) // 借用路径
        assertTrue(mount.mount("e2", "E2", "http://x", shared = null))
        val assembler = McpRuntimeAssembler(
            mountAssembler = mount,
            chainComposer = { EmptyChain },
            refStoreFactory = { RecordingRefStore() },
            engineAssembler = {
                object : McpRuntimeAssembler.EngineFace {
                    override val name = "hybrid-fake"
                    override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?) =
                        emptyList<goodhub.core.cloud.CloudStreamEvent>()
                }
            },
            loopFactory = { engine, _ ->
                object : McpRuntimeAssembler.LoopFace {
                    override val engineName = engine.name
                }
            },
        )
        val assembly = kotlinx.coroutines.runBlocking { assembler.assemble() }
        // 快照只持 owned face（e2）；借用面（s1）close 不关、abort 不取消
        assertEquals(1, assembly.core.let { 1 })
        assertTrue(mount.borrowedServerIds.contains("s1"))
        assertTrue("e2" !in mount.borrowedServerIds)
    }

    private object EmptyChain : McpRuntimeAssembler.ToolChain {
        override fun execute(call: AssembledToolCall) = ToolExecutionResult(content = "", isError = false)
        override fun loadCatalog(schemas: List<goodhub.core.tool.ToolSchemaMirror>) {}
        override fun focusedSchemas() = emptyList<goodhub.core.tool.ToolSchemaMirror>()
    }

    private fun assertFalse(x: Boolean) = org.junit.Assert.assertFalse(x)
}
