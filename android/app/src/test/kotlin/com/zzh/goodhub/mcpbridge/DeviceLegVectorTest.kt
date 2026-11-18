package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2b 端腿向量候选（源 = hybrid_device_leg.dart 实测行为锚定；待人工过目固化）。 */
class DeviceLegVectorTest {

    private val req = CloudChatRequest(messages = listOf(UserMessage("hi")))

    @Test
    fun evictionLifecycleFilterCoversLifecycleAndExternalCodes() {
        // 生命周期/外部终止码禁入端侧性能画像（归因过滤单源）
        assertTrue(DeviceLeg.evictionLifecycleDied("SESSION_ABORTED_BY_EVICTION"))
        assertTrue(DeviceLeg.evictionLifecycleDied("data plane eof"))
        assertTrue(DeviceLeg.evictionLifecycleDied("preempted_by_host"))
        assertTrue(DeviceLeg.evictionLifecycleDied("caller_cancelled"))
        // 真进程死亡/看门狗/死锁类照记
        assertFalse(DeviceLeg.evictionLifecycleDied("watchdog timeout"))
        assertFalse(DeviceLeg.evictionLifecycleDied(""))
    }

    @Test
    fun interruptReasonWhitelisted() {
        assertEquals(
            "端侧算力正被占用，协作式打断未生效（算力尚未让出）",
            DeviceLeg.engineInterruptReason(DeviceLeg.EngineDiedException("interrupt_not_effective")),
        )
        assertEquals("引擎正忙（上一轮尚未让出算力）", DeviceLeg.engineInterruptReason(DeviceLeg.EngineDiedException("busy")))
        assertEquals("端侧会话未就绪", DeviceLeg.engineInterruptReason(DeviceLeg.EngineDiedException("session_loading")))
        assertEquals("引擎中断", DeviceLeg.engineInterruptReason(DeviceLeg.EngineDiedException("other")))
    }

    @Test
    fun zeroOutputWithReadyEngineThrowsAttributedError() {
        val cloudLeg = CloudLeg(FakeCtrl()) { fakeDeviceLeg() }
        val leg = DeviceLeg(
            cloudLeg = cloudLeg,
            cloud = object : CloudLlmEngineFace {
                override val name = "cloud"
                override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?) =
                    listOf(CloudTextDelta("cloud-out")).asSequence()
            },
            device = object : DeviceLeg.DeviceEngineFace {
                override val engineName = "device"
                override fun generateStream(promptJson: String, maxTokens: Int) = emptyList<String>()
                override fun unavailableReason(): String? = null // 引擎就绪
                override fun lastFailureReason(): String? = null
                override fun cancelActive() {}
            },
            readSelectedModel = { null },
        )
        // 零产出 + 引擎就绪（unavailableReason=null）→ 真因直露（禁静默吞；
        // 超窗预检拒绝沿随 prompt 构造面接线后单独取证）
        try {
            leg.send(req, reason = "物理断网")
            assertTrue(false)
        } catch (expected: InferenceException) {
            assertTrue(expected.message!!.contains("端侧生成失败"))
        }
    }

    @Test
    fun engineDiedSeamlesslyFallsBackToCloud() {
        val cloudLeg = CloudLeg(FakeCtrl()) { fakeDeviceLeg() }
        val leg = DeviceLeg(
            cloudLeg = cloudLeg,
            cloud = object : CloudLlmEngineFace {
                override val name = "cloud"
                override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?) =
                    listOf(CloudTextDelta("cloud-out")).asSequence()
            },
            device = object : DeviceLeg.DeviceEngineFace {
                override val engineName = "device"
                override fun generateStream(promptJson: String, maxTokens: Int) = emptyList<String>()
                override fun unavailableReason(): String? = "session_aborted_by_eviction"
                override fun lastFailureReason(): String? = null
                override fun cancelActive() {}
            },
            readSelectedModel = { null },
        )
        // 引擎非就绪 = 零产出不可信 → EngineDied → 无缝切云（I6 归因防护）
        val out = leg.send(req, reason = "云端降级冷却期")
        assertEquals("cloud-out", (out.single() as CloudTextDelta).text)
    }

    private fun fakeDeviceLeg() = object : DeviceLegFace {
        override fun send(request: CloudChatRequest, reason: String): List<CloudStreamEvent> =
            listOf(CloudTextDelta("device-fallback"))
    }

    private class FakeCtrl : CloudLeg.DegradationControllerMirror {
        override fun reportSuccess() {}
        override fun reportTransportTimeout() {}
        override fun reportServerError(statusCode: Int) {}
        override val firstTokenTimeoutMs = 30_000L
        override val interEventGapTimeoutMs = 30_000L
        override fun shouldUseCloud() = true
    }
}
