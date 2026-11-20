package com.zzh.goodhub.chat

import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudFinishReason
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudToolCallDelta
import goodhub.core.loop.EngineEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 架构债 #29 补线向量：引擎适配层聚合结算 flush——
 * 分片 deltas 只聚合不发帧；round 收尾每调用恰一帧 + 全量 argumentsJson
 * （ToolCallFrame 是 Loop 执行触发器，逐 delta 发帧 = 重复执行）。
 */
class ChatRunEngineAdapterTest {

    private class FakeFace(var events: List<CloudStreamEvent>) : ChatRunEngineAdapter.EngineFace {
        val requests = mutableListOf<goodhub.core.cloud.CloudChatRequest>()
        override fun send(request: goodhub.core.cloud.CloudChatRequest): List<CloudStreamEvent> {
            requests.add(request)
            return events
        }
    }

    @Test
    fun 分片deltas聚合结算_每调用恰一帧且args全量() {
        val face = FakeFace(
            listOf(
                CloudTextDelta("你好"),
                CloudToolCallDelta(index = 0, id = "a", name = "update_memory", argumentsDelta = """{"cont"""),
                CloudToolCallDelta(index = 0, id = "a", argumentsDelta = """ent":"记住这条"}"""),
                CloudDone(CloudFinishReason.toolCalls),
            ),
        )
        val adapter = ChatRunEngineAdapter(face, systemPrompt = "sys", userPrompt = "hi")
        val events = adapter.round(0)
        val frames = events.filterIsInstance<EngineEvent.ToolCallFrame>()
        assertEquals(1, frames.size)
        assertEquals("a", frames[0].id)
        assertEquals("update_memory", frames[0].name)
        assertEquals("""{"content":"记住这条"}""", frames[0].argumentsJson)
        assertEquals("toolCalls", (events.last() as EngineEvent.Done).reason)
    }

    @Test
    fun 轮间transcript配对_Assistant含全量args加ToolResult() {
        val face = FakeFace(
            listOf(
                CloudToolCallDelta(index = 0, id = "a", name = "update_memory", argumentsDelta = """{"content":"x"}"""),
                CloudDone(CloudFinishReason.toolCalls),
            ),
        )
        val adapter = ChatRunEngineAdapter(face, systemPrompt = "sys", userPrompt = "hi")
        adapter.round(0)
        // 回填 tool 结果 → 第二轮请求应携带完整配对（Assistant(toolCalls, 全量 args) → ToolResult）。
        adapter.appendToolResult(goodhub.core.loop.ToolCall("a", "update_memory"), goodhub.core.loop.ToolResult("ok", false))
        face.events = listOf(CloudDone(CloudFinishReason.stop))
        adapter.round(1)
        val msgs = face.requests[1].messages
        assertTrue(msgs.any { it is goodhub.core.cloud.AssistantMessage && it.toolCalls?.any { c -> c.argumentsJson == """{"content":"x"}""" } == true })
        assertTrue(msgs.any { it is goodhub.core.cloud.ToolResultMessage && it.content == "ok" })
    }
}
