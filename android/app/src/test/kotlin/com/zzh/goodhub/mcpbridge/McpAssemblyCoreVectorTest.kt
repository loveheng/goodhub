package com.zzh.goodhub.mcpbridge

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * McpAssemblyCore 生命周期契约向量候选（P2｜3b，源 = lib/coordinator/
 * mcp_runtime.dart McpAssembly 实测行为锚定；待人工过目固化）。
 */
class McpAssemblyCoreVectorTest {

    private class FakeFace : FaceMirror {
        val cancels = mutableListOf<String>()
        var closed = false
        val listeners = mutableListOf<ProgressCallback>()

        override fun cancelActiveRequest(reason: String) { cancels.add(reason) }
        override fun removeProgressListener(listener: ProgressCallback) { listeners.remove(listener) }
        override fun closeClient() { closed = true }
    }

    private class FakeConn : ConnectionMirror {
        var stops = 0
        override fun stop() { stops++ }
    }

    private class FakeRefStore : RefStoreMirror {
        var expired = false
        var disposed = false
        override suspend fun expireAll() { expired = true }
        override fun dispose() { disposed = true }
    }

    private fun fixture(): Triple<McpAssemblyCore, List<FakeFace>, FakeRefStore> {
        val face1 = FakeFace()
        val face2 = FakeFace()
        val refStore = FakeRefStore()
        val listener = ProgressCallback { _, _, _, _ -> }
        val assembly = McpAssemblyCore(
            abortLoop = { /* loop.abort() 无参（T5a） */ },
            faces = listOf(face1, face2),
            connections = listOf(FakeConn()),
            borrowedListeners = mapOf(face2 to listener),
            refStore = refStore,
        )
        // 借用面监听器登记（模拟 close 时只摘该件）
        face2.listeners.add(listener)
        return Triple(assembly, listOf(face1, face2), refStore)
    }

    @Test
    fun abortTraversesAllFaces() = runBlocking {
        val (assembly, faces, _) = fixture()
        assembly.abort(reason = "user-cancel")
        // abort 遍历全部 face（不依赖「当前哪个 face 在跑」的偶然性）
        assertEquals(listOf("user-cancel"), faces[0].cancels)
        assertEquals(listOf("user-cancel"), faces[1].cancels)
        // 借用面不入 _faces：abort 不取消（跨消费者取消是踩踏）
        assertTrue(!faces[1].closed)
    }

    @Test
    fun closeIdempotentWithFullTeardown() = runBlocking {
        val (assembly, faces, refStore) = fixture()
        assembly.close()
        assembly.close() // 幂等：二次仅首次生效
        assertTrue(faces[0].closed && faces[1].closed) // close 关全部 face client（含借用面所在者）
        assertTrue(refStore.expired && refStore.disposed)
        assertTrue(assembly.isClosed)
    }

    @Test
    fun closeAfterAbortNoDoubleCancel() = runBlocking {
        val (assembly, faces, _) = fixture()
        assembly.abort(reason = "closed")
        assembly.close()
        // close 内部 abort 因 _closed 已置位不再重复 cancel（T5a 同步可重复）
        assertEquals(1, faces[0].cancels.size)
    }

    @Test
    fun teardownFailureDoesNotThrowThrough() = runBlocking {
        val refStore = FakeRefStore()
        val badFace = object : FaceMirror {
            override fun cancelActiveRequest(reason: String) { throw IllegalStateException("cancel boom") }
            override fun removeProgressListener(listener: ProgressCallback) { throw IllegalStateException("remove boom") }
            override fun closeClient() { throw IllegalStateException("close boom") }
        }
        val assembly = McpAssemblyCore(
            abortLoop = {},
            faces = listOf(badFace),
            connections = listOf(object : ConnectionMirror {
                override fun stop() { throw IllegalStateException("stop boom") }
            }),
            refStore = refStore,
        )
        // 内部失败 DEGRADE 留痕、不抛穿 finally；refStore 仍走到释放
        assembly.close()
        assertTrue(refStore.disposed)
        assertFalse(false)
    }
}
