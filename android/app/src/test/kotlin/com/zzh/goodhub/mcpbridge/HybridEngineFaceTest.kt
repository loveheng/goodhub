package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudFinishReason
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudToolSchema
import goodhub.core.cloud.UserMessage
import goodhub.core.runtime.DegradationController
import goodhub.core.tool.MemoryToolExecutor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 混合引擎编排面向量（引擎客户端接线批）：
 *
 * - 工具面白名单（宿主本地元工具放行 / MCP 服务端工具走云端）；
 * - preferOnDevice / 断网 / 云端冷却 → 端腿；声明落空 + 无云端 → 显式失败；
 * - 云腿失败 → 端腿兜底（CloudLeg 恢复沿）；端腿不可用 → 云腿兜底（DeviceLeg 沿）。
 */
class HybridEngineFaceTest {

    private val cloudSchema = CloudToolSchema(
        name = "mcp_server__tool", description = "", parametersSchema = emptyMap(),
    )

    private val memorySchema = CloudToolSchema(
        name = MemoryToolExecutor.QUERY_TOOL_NAME, description = "", parametersSchema = emptyMap(),
    )

    private class FakeCloud : CloudLlmEngineFace {
        val calls = mutableListOf<CloudChatRequest>()
        var failWith: Exception? = null
        var events: List<CloudStreamEvent> =
            listOf(CloudTextDelta("cloud"), CloudDone(CloudFinishReason.stop))
        override val name = "fake-cloud"
        override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?): Sequence<CloudStreamEvent> {
            calls.add(request)
            failWith?.let { throw it }
            return events.asSequence()
        }
    }

    private class FakeDevice : DeviceLeg.DeviceEngineFace {
        val calls = mutableListOf<String>()
        var deltas: List<String> = listOf("device")
        var unavailable: String? = null
        override val engineName = "fake-device"
        override fun generateStream(promptJson: String, maxTokens: Int): List<String> {
            calls.add(promptJson)
            // 不可用态 = 空产出（真实 EngineDeviceFace 同语义）→ DeviceLeg 空产出
            // 归因沿（unavailableReason 在场 → EngineDied 切云）。
            return if (unavailable != null) emptyList() else deltas
        }
        override fun unavailableReason(): String? = unavailable
        override fun lastFailureReason(): String? = null
        override fun cancelActive() {}
    }

    private class FakeLoad : DeviceLoadCoordinator.EnableCapable {
        override var loadState = DeviceLoadCoordinator.LoadState.ready
        val enableCalls = mutableListOf<Boolean>()
        override fun enable() { enableCalls.add(true) }
    }

    private val model = RouteProbes.ModelOption("model-a", 4096)

    private fun request(tools: List<CloudToolSchema> = emptyList()) =
        CloudChatRequest(messages = listOf(UserMessage("hi")), tools = tools, maxTokens = 512)

    private fun newFace(
        cloud: FakeCloud? = FakeCloud(),
        device: FakeDevice? = FakeDevice(),
        load: DeviceLoadCoordinator.EnableCapable? = if (device != null) FakeLoad() else null,
        preferOnDevice: Boolean = false,
        shouldUseCloud: Boolean = true,
        offline: Boolean = false,
        profileExcluded: Boolean = false,
    ): HybridEngineFace {
        val ctrl = DegradationController()
        if (!shouldUseCloud) ctrl.reportTransportTimeout() // 单次即降级 → 冷却期
        return HybridEngineFace(
        controller = ctrl,
        cloud = cloud,
        deviceFace = device,
        deviceLoad = load,
        preferOnDevice = { preferOnDevice },
        readSelectedModel = { model },
        isOffline = { offline },
        isForeground = { true },
        profileExcludedProbe = { profileExcluded },
        )
    }

    // —— 工具面白名单 ——

    @Test
    fun `宿主本地元工具白名单放行`() {
        assertTrue(HybridEngineFace.deviceToolFaceAllow(listOf(memorySchema)))
        val update = CloudToolSchema(
            name = MemoryToolExecutor.UPDATE_TOOL_NAME, description = "", parametersSchema = emptyMap(),
        )
        assertTrue(HybridEngineFace.deviceToolFaceAllow(listOf(update)))
        assertEquals(false, HybridEngineFace.deviceToolFaceAllow(listOf(cloudSchema)))
    }

    // —— 准入画像查表（余项接线批）——

    @Test
    fun `画像双坏查表切云不触端腿`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val f = newFace(cloud, device, profileExcluded = true)
        val out = f.send(request())
        // admissionProfile 段拦截 → 云路完成本轮；端侧零调用（不让 :engine 死一次确认坏后端）。
        assertEquals(listOf("cloud"), out.filterIsInstance<CloudTextDelta>().map { it.text })
        assertTrue(device.calls.isEmpty())
        assertTrue(cloud.calls.isNotEmpty())
    }

    @Test
    fun `画像双坏禁端腿兜底`() {
        val cloud = FakeCloud()
        cloud.failWith = RuntimeException("boom")
        val device = FakeDevice()
        val f = newFace(cloud, device, profileExcluded = true)
        // 云腿失败且 allowDeviceFallback=false（canDevice && !profileExcluded）→ 上抛不切端。
        assertThrows(CloudNetworkException::class.java) { f.send(request()) }
        assertTrue(device.calls.isEmpty())
    }

    // —— 路由分派 ——

    @Test
    fun `preferOnDevice 命中端腿`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val load = FakeLoad()
        val f = newFace(cloud, device, load, preferOnDevice = true)
        val out = f.send(request())
        assertEquals(listOf("device"), out.filterIsInstance<CloudTextDelta>().map { it.text })
        assertEquals(1, device.calls.size)
        assertTrue(cloud.calls.isEmpty())
    }

    @Test
    fun `断网走端腿`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val f = newFace(cloud, device, offline = true)
        f.send(request())
        assertEquals(1, device.calls.size)
        assertTrue(cloud.calls.isEmpty())
    }

    @Test
    fun `云端冷却走端腿`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val f = newFace(cloud, device, shouldUseCloud = false)
        f.send(request())
        assertEquals(1, device.calls.size)
        assertTrue(cloud.calls.isEmpty())
    }

    @Test
    fun `MCP 服务端工具走云端`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val f = newFace(cloud, device)
        val out = f.send(request(tools = listOf(cloudSchema)))
        assertEquals(1, cloud.calls.size)
        assertTrue(device.calls.isEmpty())
        assertTrue(out.filterIsInstance<CloudTextDelta>().map { it.text }.contains("cloud"))
    }

    @Test
    fun `端侧未挂载走云端`() {
        val cloud = FakeCloud()
        val f = newFace(cloud, device = null)
        val out = f.send(request())
        assertEquals(1, cloud.calls.size)
        assertTrue(out.filterIsInstance<CloudTextDelta>().map { it.text }.contains("cloud"))
    }

    @Test
    fun `云端默认优先`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val f = newFace(cloud, device)
        f.send(request())
        assertEquals(1, cloud.calls.size)
        assertTrue(device.calls.isEmpty())
    }

    // —— 双腿互兜底 ——

    @Test
    fun `云腿失败切端腿兜底`() {
        val cloud = FakeCloud().apply { failWith = CloudNetworkException("连接失败") }
        val device = FakeDevice()
        val f = newFace(cloud, device)
        val out = f.send(request())
        assertEquals(listOf("device"), out.filterIsInstance<CloudTextDelta>().map { it.text })
        assertEquals(1, cloud.calls.size)
        assertEquals(1, device.calls.size)
    }

    @Test
    fun `端腿不可用切云腿兜底`() {
        val cloud = FakeCloud()
        val device = FakeDevice().apply { unavailable = "引擎会话未就绪" }
        val load = FakeLoad()
        val f = newFace(cloud, device, load, preferOnDevice = true)
        val out = f.send(request())
        assertEquals(listOf("cloud"), out.filterIsInstance<CloudTextDelta>().map { it.text })
        assertEquals(1, device.calls.size) // 端腿先试（空产出归因 → EngineDied 切云）
        assertEquals(1, cloud.calls.size)
    }

    // —— 无云端显式失败 ——

    @Test
    fun `云端缺席且端侧声明落空显式失败`() {
        val f = newFace(cloud = null, device = FakeDevice())
        val e = assertThrows(InferenceException::class.java) {
            f.send(request(tools = listOf(cloudSchema))) // 声明段落空（needsTools）
        }
        assertTrue(e.message!!.isNotEmpty())
    }

    // —— 冷装载协调 ——

    @Test
    fun `冷态装载暂存显式收口不切云`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val load = FakeLoad().apply { loadState = DeviceLoadCoordinator.LoadState.idle }
        var marked = false
        val f = HybridEngineFace(
            controller = DegradationController(),
            cloud = cloud,
            deviceFace = device,
            deviceLoad = load,
            preferOnDevice = { true },
            readSelectedModel = { model },
            isForeground = { false }, // 场景 B：后台触发 → 暂存
            pendingLoadMarker = object : DeviceLoadCoordinator.PendingLoadMarker {
                override fun mark() { marked = true }
            },
        )
        val e = assertThrows(InferenceException::class.java) { f.send(request()) }
        assertTrue(e.message!!.contains("前台"))
        assertTrue(marked)
        assertTrue(cloud.calls.isEmpty())
        assertEquals(0, device.calls.size)
    }

    @Test
    fun `可自愈装载失败自动模式降级云端完成本轮`() {
        val cloud = FakeCloud()
        val device = FakeDevice()
        val load = object : DeviceLoadCoordinator.EnableCapable {
            override var loadState = DeviceLoadCoordinator.LoadState.idle
            override fun enable() {
                throw DeviceLoadCoordinator.OnDeviceLoadException(
                    "engine died during load", degraded = true, retryable = true,
                )
            }
        }
        val f = newFace(cloud, device, load, preferOnDevice = false)
        val out = f.send(request())
        assertEquals(listOf("cloud"), out.filterIsInstance<CloudTextDelta>().map { it.text })
        assertEquals(1, cloud.calls.size)
        assertTrue(device.calls.isEmpty())
    }

    @Test
    fun `优先端侧装载失败不静默切云显式报错`() {
        // 2026-12-18 用户拍板：显式「优先端侧」下装载失败不静默切云——模型切换
        // 必须主动提醒（自动模式仍产出优先切云，见上一条）。
        val cloud = FakeCloud()
        val device = FakeDevice()
        val load = object : DeviceLoadCoordinator.EnableCapable {
            override var loadState = DeviceLoadCoordinator.LoadState.idle
            override fun enable() {
                throw DeviceLoadCoordinator.OnDeviceLoadException(
                    "engine died during load", degraded = true, retryable = true,
                )
            }
        }
        val f = newFace(cloud, device, load, preferOnDevice = true)
        val e = assertThrows(InferenceException::class.java) { f.send(request()) }
        assertTrue(e.message!!.contains("优先端侧"))
        assertTrue(cloud.calls.isEmpty())
        assertTrue(device.calls.isEmpty())
    }
}
