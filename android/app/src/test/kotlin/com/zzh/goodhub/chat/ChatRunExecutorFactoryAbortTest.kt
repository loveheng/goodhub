package com.zzh.goodhub.chat

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * abort → cancelActive 链向量（余项接线批）：中止联动钩子触发 + 无钩子安全。
 */
class ChatRunExecutorFactoryAbortTest {

    private class StubFace : ChatRunEngineAdapter.EngineFace {
        override fun send(request: CloudChatRequest): List<CloudStreamEvent> = emptyList()
    }

    @Test
    fun `abort 联动 onAbort 钩子`() {
        var calls = 0
        val executor = ChatRunExecutorFactory.cloudDirect(StubFace(), onAbort = { calls++ })
        executor.abort()
        assertEquals(1, calls)
        // 幂等：重复中止照常联动（ChatRunBridge.abort 幂等契约对齐）。
        executor.abort()
        assertEquals(2, calls)
    }

    @Test
    fun `abort 无钩子安全`() {
        val executor = ChatRunExecutorFactory.cloudDirect(StubFace())
        executor.abort() // loopRef 空 + onAbort null → 零异常零副作用
    }
}
