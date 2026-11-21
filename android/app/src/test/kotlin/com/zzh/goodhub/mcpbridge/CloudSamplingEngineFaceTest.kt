package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.mcp.AssistantChatMessage
import goodhub.core.mcp.SystemChatMessage
import goodhub.core.mcp.UserChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sampling 反向推理引擎生产适配向量（反向 sampling 接线批）：消息货币映射 /
 * TextDelta 聚合 / maxTokens 透传 / 引擎名透传。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class CloudSamplingEngineFaceTest {

    private class RecordingFace(
        val sent: MutableList<CloudChatRequest> = mutableListOf(),
        private val deltas: List<String> = listOf("你", "好", "！"),
    ) : CloudLlmEngineFace {
        override val name: String get() = "BYOK-Test"
        override fun send(
            request: CloudChatRequest,
            onActivity: (() -> Unit)?,
        ): Sequence<CloudStreamEvent> {
            sent.add(request)
            return deltas.map { CloudTextDelta(it) }.asSequence()
        }
    }

    @Test
    fun `消息货币映射与TextDelta聚合`() {
        val face = RecordingFace()
        val engine = CloudSamplingEngineFace(face)
        val out = engine.sendText(
            listOf(
                SystemChatMessage("压缩摘要"),
                UserChatMessage("第一轮"),
                AssistantChatMessage(content = "第一答"),
                UserChatMessage("第二轮"),
            ),
            maxTokens = 256,
        )
        // TextDelta 聚合为分片列表（拼回 = 全文）。
        assertEquals(listOf("你", "好", "！"), out)
        assertEquals("你好！", out.joinToString(""))
        // 消息货币映射（system/user/assistant 序保持）。
        val req = face.sent.single()
        assertEquals(4, req.messages.size)
        assertTrue(req.messages[0] is goodhub.core.cloud.SystemMessage)
        assertTrue(req.messages[1] is goodhub.core.cloud.UserMessage)
        assertTrue(req.messages[2] is goodhub.core.cloud.AssistantMessage)
        assertTrue(req.messages[3] is goodhub.core.cloud.UserMessage)
        // maxTokens 透传（D3 宿主 clamp 归 samplingRequestHandler，本层直传）。
        assertEquals(256, req.maxTokens)
    }

    @Test
    fun `引擎名透传`() {
        assertEquals("BYOK-Test", CloudSamplingEngineFace(RecordingFace()).name)
    }
}
