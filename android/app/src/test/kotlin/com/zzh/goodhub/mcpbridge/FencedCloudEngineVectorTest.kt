package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudFinishReason
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudThinkingDelta
import goodhub.core.cloud.CloudToolCallDelta
import goodhub.core.cloud.UserMessage
import goodhub.core.tool.AssembledToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2 云引擎围栏装饰器向量候选（源 = fenced_cloud_engine.dart 实测行为锚定；待人工过目固化）。 */
class FencedCloudEngineVectorTest {

    private class FakeEngine(var events: List<CloudStreamEvent>, var captured: CloudChatRequest? = null) :
        CloudLlmEngineFace {
        override val name = "fake"
        override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?): Sequence<CloudStreamEvent> {
            captured = request
            return events.asSequence()
        }
    }

    private fun request(content: String, toolArgs: String? = null) = CloudChatRequest(
        messages = buildList {
            add(UserMessage(content))
            if (toolArgs != null) {
                add(AssistantMessage(content = null, toolCalls = listOf(AssembledToolCall("c1", "tool", toolArgs))))
            }
        },
    )

    @Test
    fun masksOutboundAndRestoresInboundStream() {
        val fake = FakeEngine(
            listOf(
                CloudTextDelta("结果 [手机"),
                CloudTextDelta("号1] 后续"),
                CloudDone(CloudFinishReason.stop),
            ),
        )
        val fenced = FencedCloudEngine(fake) // 真遮蔽路径：Session 建立映射后流还原才可达成
        val out = fenced.send(request("手机 13800138000")).toList()
        // 出站已遮蔽为占位符
        assertTrue((fake.captured!!.messages[0] as UserMessage).content.contains("[手机号1]"))
        // 入站流式撕裂占位符整体还原（D5①）
        val text = out.filterIsInstance<CloudTextDelta>().joinToString("") { it.text }
        assertEquals("结果 13800138000 后续", text)
    }

    @Test
    fun thinkingStreamRestoredIndependently() {
        val fake = FakeEngine(
            listOf(
                CloudThinkingDelta("[手机号1] 复述"),
                CloudDone(CloudFinishReason.stop),
            ),
        )
        val fenced = FencedCloudEngine(fake)
        val out = fenced.send(request("手机 13800138000")).toList()
        val thinking = out.filterIsInstance<CloudThinkingDelta>().joinToString("") { it.text }
        assertEquals("13800138000 复述", thinking) // 思考流独立缓冲还原
    }

    @Test
    fun toolCallArgsRestoredByIndex() {
        val fake = FakeEngine(
            listOf(
                CloudToolCallDelta(index = 0, id = "c1", name = "tool", argumentsDelta = """{"v":"[手机号"""),
                CloudToolCallDelta(index = 0, argumentsDelta = """1]"}"""),
                CloudDone(CloudFinishReason.toolCalls),
            ),
        )
        val fenced = FencedCloudEngine(fake)
        val out = fenced.send(request("手机 13800138000")).toList()
        val args = out.filterIsInstance<CloudToolCallDelta>().joinToString("") { it.argumentsDelta }
        assertEquals("""{"v":"13800138000"}""", args) // 按 index 各持缓冲还原
    }

    @Test
    fun maskFailureFailClosedWhenUnattended() {
        val fake = FakeEngine(emptyList())
        val fenced = FencedCloudEngine(fake, maskOverride = { throw PiiFence.PiiMaskException("遮蔽失败") })
        try {
            fenced.send(request("手机 13800138000")).firstOrNull()
            assertTrue(false)
        } catch (expected: FencedCloudEngine.PiiSendBlockedException) {
            assertTrue(expected.message!!.contains("fail-closed")) // D4 无人值守 fail-closed
        }
    }

    @Test
    fun approvedPlaintextSentOnce() {
        val fake = FakeEngine(listOf(CloudDone(CloudFinishReason.stop)))
        var asked = false
        val fenced = FencedCloudEngine(
            fake,
            maskOverride = { t -> throw PiiFence.PiiMaskException("遮蔽失败") },
            delegate = object : PiiFenceDelegate {
                override fun onMaskBlocked(engineName: String, failureMessage: String, cause: Throwable): Boolean {
                    asked = true
                    return true // 用户批准明文一次
                }
            },
        )
        fenced.send(request("手机 13800138000")).toList()
        assertTrue(asked)
        assertEquals("手机 13800138000", (fake.captured!!.messages[0] as UserMessage).content) // 明文放行
    }
}
