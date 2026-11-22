package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.chat.ChatRunExecutorFactory
import goodhub.core.ai.SupplyTaskPool
import goodhub.core.ref.RefStoreCore
import goodhub.core.ref.SpillStorage
import goodhub.core.tool.GateDecision
import goodhub.core.tool.GateDelegate
import goodhub.core.tool.ToolPendingConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 跨源注水 delegate 生产面向量（批八：L2 确认卡对接——展示注水后摘要禁盲
 * 签）。语义钉死：
 * - 跨源句柄 + gateDelegate 拒绝 → isError 回填（fail-closed 不执行）；
 * - 跨源句柄 + gateDelegate 放行 → 注水后转发 inner（router 兜底）；
 * - 无人值守（delegate null）→ fail-closed 拒绝（D4 同构口径）。
 */
class CrossSourceHydrationGateTest {

    private fun spillDir(): File = java.nio.file.Files.createTempDirectory("spill").toFile()

    private fun refStore() = RefStoreCore(
        storage = object : SpillStorage {
            override fun atomicWrite(path: String, bytes: ByteArray) {
                File(spillDir(), path).writeBytes(bytes)
            }

            override fun readText(path: String): String = ""

            override fun exists(path: String): Boolean = false

            override fun delete(path: String) {}
        },
        cacheDir = spillDir().absolutePath,
    )

    /** 空 pluginSnapshot（无 faces——跨源拒绝后 router 兜底形状可区分）。 */
    private fun emptySnapshot() = com.zzh.goodhub.mcpbridge.LocalPluginRuntime.Snapshot(
        faces = emptyMap(),
        connections = emptyMap(),
        summaries = emptyMap(),
        titles = emptyMap(),
        privateServerIds = emptySet(),
        defaultPrivateId = null,
    )

    private fun buildChain(
        gateDelegate: GateDelegate?,
        refStore: RefStoreCore,
    ): goodhub.core.tool.ToolExecutor = ChatRunExecutorFactory.buildGuardedChain(
        gateDelegate = gateDelegate,
        memoryStore = null,
        onNotice = null,
        pluginSnapshot = emptySnapshot(),
        refStore = refStore,
    )

    /** 句柄来源 = "other"（≠ 缺省目标 goodshare）→ 跨源路径必触发。 */
    private fun putCrossSourceHandle(refStore: RefStoreCore): String =
        refStore.put("other", "跨源数据全文")

    private fun crossSourceCall(handle: String) = goodhub.core.tool.AssembledToolCall(
        id = "c1",
        name = "lanpriv__tool",
        argumentsJson = """{"payload":"$handle"}""",
    )

    @Test
    fun `跨源拒绝确认卡拒绝 isError 回填不执行`() {
        val refStore = refStore()
        val handle = putCrossSourceHandle(refStore)
        val confirms = mutableListOf<ToolPendingConfirmation>()
        val chain = buildChain(
            gateDelegate = { pending ->
                confirms += pending
                GateDecision(approved = false, reason = "不确认")
            },
            refStore = refStore,
        )
        val result = chain.execute(crossSourceCall(handle))
        println("DEBUG-REJECT isError=${result.isError} content=${result.content}")
        assertTrue(result.isError)
        assertTrue(result.content.contains("用户拒绝")) // delegate 拒绝回填文案
        assertEquals(1, confirms.size) // L2 确认卡被调（含注水后摘要）
        assertTrue(confirms.first().argumentsJson.contains("跨源数据全文"))
        assertTrue(confirms.first().toolName.contains("other"))
    }

    @Test
    fun `跨源放行注水后转发 inner`() {
        val refStore = refStore()
        val handle = putCrossSourceHandle(refStore)
        val confirms = mutableListOf<ToolPendingConfirmation>()
        val chain = buildChain(
            gateDelegate = { pending ->
                confirms += pending
                GateDecision(approved = true)
            },
            refStore = refStore,
        )
        val result = chain.execute(crossSourceCall(handle))
        // 放行后注水转发 inner（router 兜底）——无 delegate 拒绝回填文案即区分点。
        assertFalse(result.content.contains("用户拒绝")) // 注水拒绝文案不出现
        assertEquals(1, confirms.size)
    }

    @Test
    fun `无人值守无 delegate fail-closed`() {
        val refStore = refStore()
        val handle = putCrossSourceHandle(refStore)
        val chain = buildChain(gateDelegate = null, refStore = refStore)
        val result = chain.execute(crossSourceCall(handle))
        assertTrue(result.isError)
        assertTrue(result.content.contains("需要用户确认"))
    }
}
