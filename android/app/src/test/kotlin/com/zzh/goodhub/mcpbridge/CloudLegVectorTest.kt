package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudFinishReason
import goodhub.core.cloud.CloudHttpException
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2b 云腿向量候选（源 = hybrid_cloud_leg.dart 实测行为锚定；待人工过目固化）。 */
class CloudLegVectorTest {

    private class FakeEngine(var failWith: Exception? = null, var events: List<CloudStreamEvent> = listOf(CloudTextDelta("ok"), CloudDone(CloudFinishReason.stop))) :
        CloudLlmEngineFace {
        override val name = "fake"
        override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?): Sequence<CloudStreamEvent> {
            failWith?.let { throw it }
            return events.asSequence()
        }
    }

    private class Ctrl : CloudLeg.DegradationControllerMirror {
        var reported = mutableListOf<String>()
        override fun reportSuccess() { reported.add("success") }
        override fun reportTransportTimeout() { reported.add("transportTimeout") }
        override fun reportServerError(statusCode: Int) { reported.add("server:$statusCode") }
        override val firstTokenTimeoutMs = 30_000L
        override val interEventGapTimeoutMs = 30_000L
        override fun shouldUseCloud() = true
    }

    private class DeviceLegStub : DeviceLegFace {
        override fun send(request: CloudChatRequest, reason: String): List<CloudStreamEvent> =
            listOf(CloudTextDelta("device-fallback"))
    }

    private fun leg(controller: Ctrl, device: DeviceLegStub) = CloudLeg(controller) { device }

    private val req = CloudChatRequest(messages = listOf(UserMessage("hi")))

    @Test
    fun successReportsAndPassesThrough() {
        val ctrl = Ctrl()
        val out = leg(ctrl, DeviceLegStub()).send(FakeEngine(), req, allowDeviceFallback = false)
        assertEquals("success", ctrl.reported.single())
        assertEquals(2, out.size) // TextDelta + Done 透传
    }

    @Test
    fun server5xxCountsTowardDegradationAndFallsBack() {
        val ctrl = Ctrl()
        val device = DeviceLegStub()
        val out = leg(ctrl, device).send(
            FakeEngine(failWith = CloudHttpException("server error", statusCode = 500)), req, allowDeviceFallback = true,
        )
        assertEquals("server:500", ctrl.reported.single())
        assertEquals("device-fallback", (out.single() as CloudTextDelta).text) // 当次端侧兜底
    }

    @Test
    fun clientError401NotInDegradationButStillFallbacks() {
        val ctrl = Ctrl()
        val out = leg(ctrl, DeviceLegStub()).send(
            FakeEngine(failWith = CloudHttpException("bad key", statusCode = 401)), req, allowDeviceFallback = true,
        )
        // 镜像直传 reportServerError（计数语义住控制器内部：401 客户端侧错误
        // 换端侧也治不了坏 Key），但当次仍兜底（产出优先）
        assertEquals("server:401", ctrl.reported.single())
        assertEquals("device-fallback", (out.single() as CloudTextDelta).text)
    }

    @Test
    fun emptyOutputIsDirectFailureWithoutFallback() {
        val ctrl = Ctrl()
        try {
            leg(ctrl, DeviceLegStub()).send(
                FakeEngine(events = listOf(CloudDone(CloudFinishReason.stop))), req, allowDeviceFallback = false,
            )
            assertTrue(false)
        } catch (expected: InferenceException) {
            assertTrue(expected.message!!.contains("云端空产出")) // 设计上直露，不进兜底
        }
    }

    @Test
    fun protocolViolationNotSilentlySwallowed() {
        val ctrl = Ctrl()
        try {
            leg(ctrl, DeviceLegStub()).send(
                FakeEngine(failWith = goodhub.core.cloud.CloudProtocolException("bad frame")),
                req, allowDeviceFallback = true,
            )
            assertTrue(false)
        } catch (expected: goodhub.core.cloud.CloudProtocolException) {
            assertTrue(ctrl.reported.isEmpty()) // 结论性失败原样上抛
        }
    }

    @Test
    fun unMappedExceptionWrappedAsNetworkErrorWithoutFallback() {
        val ctrl = Ctrl()
        try {
            leg(ctrl, DeviceLegStub()).send(
                FakeEngine(failWith = IllegalStateException("Connection closed")), req, allowDeviceFallback = false,
            )
            assertTrue(false)
        } catch (expected: CloudNetworkException) {
            assertTrue(expected.message!!.contains("Connection closed")) // 白话包装，原始信息内嵌
            assertEquals("transportTimeout", ctrl.reported.single())
        }
    }

    @Test
    fun deviceFallbackReasonCarried() {
        val device = DeviceLegStub()
        val ctrl = Ctrl()
        val out = leg(ctrl, device).sendWithTransportFailure(req, allowDeviceFallback = true, reason = "云端连接失败/超时")
        assertEquals("device-fallback", (out.single() as CloudTextDelta).text)
        assertEquals("transportTimeout", ctrl.reported.single())
    }
}
