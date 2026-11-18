package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DeviceLeg prompt 接线向量候选（源 = hybrid_device_leg.dart 实测行为锚定）：
 * P1-5 超窗预检复用 preparedPrompt 单源（按裁剪后实际载荷，禁按原始消息全量估算）。
 */
class DevicePromptWiringVectorTest {

    private fun deviceReturning(vararg deltas: String) = object : DeviceLeg.DeviceEngineFace {
        override val engineName = "fake-device"
        override fun generateStream(promptJson: String, maxTokens: Int) = deltas.toList()
        override fun unavailableReason(): String? = null
        override fun lastFailureReason(): String? = null
        override fun cancelActive() {}
    }

    private fun cloudLeg() = CloudLeg(FakeCtrl()) { error("unreachable") }

    private class FakeCtrl : CloudLeg.DegradationControllerMirror {
        override val firstTokenTimeoutMs = 5000L
        override val interEventGapTimeoutMs = 5000L
        override fun reportSuccess() {}
        override fun reportTransportTimeout() {}
        override fun reportServerError(statusCode: Int) {}
        override fun shouldUseCloud() = false
    }

    @Test
    fun overflowPrecheckUsesPreparedPromptAndRejectsToCloud() {
        var devicePromptBuilt = 0
        val leg = DeviceLeg(
            cloudLeg = cloudLeg(),
            cloud = null, // 无云端兜底 → 拒绝路径显式白话报错
            device = deviceReturning(),
            readSelectedModel = { null },
            devicePromptOf = { _ ->
                devicePromptBuilt++
                RouteProbes.DevicePrompt(
                    promptJson = "[{\"role\":\"user\",\"content\":\"q\"}]",
                    contentChars = 5000, // 裁剪后实际载荷（预检判据 = 本值非原始消息）
                    selectedModel = RouteProbes.ModelOption("qwen2b", 4096),
                )
            },
        )
        val e = try {
            leg.send(CloudChatRequest(messages = listOf(UserMessage("q"))), "test")
            null
        } catch (e: InferenceException) {
            e
        }
        assertTrue(e!!.message!!.contains("上下文窗口"))
        assertEquals(1, devicePromptBuilt) // 单源一次构造
    }

    @Test
    fun noContextTokensSkipsPrecheck() {
        var built = 0
        val leg = DeviceLeg(
            cloudLeg = cloudLeg(),
            cloud = null,
            device = deviceReturning(), // 无产出 → 零产出归因路径（存量语义）
            readSelectedModel = { null },
            devicePromptOf = { _ ->
                built++
                RouteProbes.DevicePrompt("[]", 5000, selectedModel = null) // GenieX 系无标注
            },
        )
        val e = try {
            leg.send(CloudChatRequest(messages = listOf(UserMessage("q"))), "test")
            null
        } catch (e: Exception) {
            e
        }
        // 跳过预检 → 走零产出归因（引擎就绪 status=null）
        assertTrue(e!!.message!!.contains("端侧生成失败"))
        assertEquals(1, built)
    }
}
