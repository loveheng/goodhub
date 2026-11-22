package goodhub.core.ai

import com.google.gson.JsonObject
import goodhub.core.mcp.McpRpcException
import goodhub.core.runtime.SupplyQuota
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * ai/complete 统一受理链向量（ai-capability-export 移植批；语义源
 * pre-p5-dart-archive test/coordinator/ai_complete_service_test.dart 契约镜像）：
 * 参数校验 / 预算线 / K22 配额事务 / D1 路由 / S17b 云腿拒服务 / cancel 幂等 /
 * QoS 抢占 / K17 死亡清理 / D2 sampling 适配壳单源。
 */
class AiCompleteCoreTest {

    private fun cloudEngine(text: String = "ok") = object : goodhub.core.mcp.SamplingEngine {
        override val name = "test-cloud"
        override fun sendText(messages: List<goodhub.core.mcp.ChatMessageData>, maxTokens: Int) = listOf(text)
    }

    private fun deviceLeg(text: String = "dev") = object : AiOnDeviceLeg {
        override val availability = AiAvailability.READY
        override fun complete(instruction: String, input: String, config: AiCompleteConfig) = text
    }

    private fun service(
        onDevice: AiOnDeviceLeg? = null,
        cloud: goodhub.core.mcp.SamplingEngine? = cloudEngine(),
        quota: SupplyQuota? = null,
        route: (() -> AiRouteLeg)? = null,
        probe: (() -> AiHardwareProbe?)? = null,
        profileOf: ((String) -> AiCallerProfile?)? = null,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ) = AiCompleteService(onDevice, cloud, quota, route, probe, profileOf, nowMs)

    private fun completeParams(instruction: String = "总结", input: String = "正文", config: String? = null): JsonObject =
        JsonObject().apply {
            addProperty("instruction", instruction)
            addProperty("input", input)
            config?.let { add("config", com.google.gson.JsonParser.parseString(it)) }
        }

    private fun status(e: Throwable): String =
        (e as McpRpcException).let { rpc -> (rpc.data as? JsonObject)?.get("status")?.asString ?: "" }

    // —— ① 参数校验 ——

    @Test
    fun `缺 instruction 一票拒绝`() {
        val e = runCatching { service().accept(AiWire.METHOD_COMPLETE, JsonObject().apply { addProperty("input", "x") }, "caller") }
            .exceptionOrNull()!!
        assertEquals(-32602, (e as McpRpcException).code)
    }

    @Test
    fun `缺 input 一票拒绝`() {
        val e = runCatching { service().accept(AiWire.METHOD_COMPLETE, JsonObject().apply { addProperty("instruction", "x") }, "caller") }
            .exceptionOrNull()!!
        assertEquals(-32602, (e as McpRpcException).code)
    }

    /** 非 AI method 返回 null——调用方回落既有反向钩子（sampling 等）。 */
    @Test
    fun `非 ai method 返回 null 不受理`() {
        assertNull(service().accept("sampling/createMessage", completeParams(), "caller"))
    }

    // —— ② 预算线（诚实降级，禁静默截断）——

    @Test
    fun `输入超 128KB 预算线 BUDGET_EXCEEDED`() {
        val big = "a".repeat(128 * 1024 + 1)
        val e = runCatching { service().accept(AiWire.METHOD_COMPLETE, completeParams(input = big), "caller") }
            .exceptionOrNull()!!
        assertEquals(AiWire.FAIL_BUDGET_EXCEEDED, status(e))
    }

    // —— 批四：违规计数冻结（连续 BUDGET_EXCEEDED 达阈值 → UNAUTHORIZED）——

    @Test
    fun `连续超预算达阈值冻结为 UNAUTHORIZED`() {
        val svc = service()
        val big = "a".repeat(128 * 1024 + 1)
        repeat(3) {
            val e = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(input = big), "caller") }
                .exceptionOrNull()!!
            assertEquals(AiWire.FAIL_BUDGET_EXCEEDED, status(e))
        }
        // 第 4 次（含合规请求）：冻结 gate 先于预算判定 → UNAUTHORIZED。
        val e4 = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }
            .exceptionOrNull()!!
        assertEquals(AiWire.FAIL_UNAUTHORIZED, status(e4))
    }

    @Test
    fun `成功调用打断违规连续性`() {
        val svc = service()
        val big = "a".repeat(128 * 1024 + 1)
        repeat(2) {
            runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(input = big), "caller") }
        }
        // 中间成功产出（同 callerKey）→ 连续性打断。
        assertTrue(
            runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }.isSuccess,
        )
        // 再两次超预算未达阈值 3（连续计数已被重置）。
        repeat(2) {
            val e = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(input = big), "caller") }
                .exceptionOrNull()!!
            assertEquals(AiWire.FAIL_BUDGET_EXCEEDED, status(e))
        }
        // 合规请求仍正常受理（未冻结）。
        assertTrue(
            runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }.isSuccess,
        )
    }

    @Test
    fun `caller 间冻结隔离`() {
        val svc = service()
        val big = "a".repeat(128 * 1024 + 1)
        repeat(3) {
            runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(input = big), "caller-A") }
        }
        // caller-A 已冻结；caller-B 不受牵连。
        val eA = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller-A") }
            .exceptionOrNull()!!
        assertEquals(AiWire.FAIL_UNAUTHORIZED, status(eA))
        val okB = runCatching { svc.completeCore(instruction = "总结", input = "正文") }
        assertTrue(okB.isSuccess)
    }

    // —— 批四：多帧 _async 承载（emit 口）——

    @Test
    fun `端侧冷态 allowDeferred 入池回执`() {
        val pool = SupplyTaskPool(nowMs = { 1000L })
        val coldLeg = object : AiOnDeviceLeg {
            override val availability = AiAvailability.COLD
            override fun complete(instruction: String, input: String, config: AiCompleteConfig) = "不该被调用"
        }
        val svc = AiCompleteService(coldLeg, cloudEngine(), SupplyQuota(), null, null, null, { 1000L }, pool)
        val params = completeParams().apply { addProperty("allow_deferred", true) }
        val out = svc.accept(AiWire.METHOD_COMPLETE, params, "caller")
        // 同步单帧路径：顶层即载荷（result 包装由回程层承载）。
        assertEquals("goodhub-on-device", out!!.get("model").asString)
        val receipt = com.google.gson.JsonParser.parseString(out.get("text").asString).asJsonObject
        assertEquals("deferred", receipt.get("execution_mode").asString)
        assertEquals("queued", receipt.get("status").asString)
        assertNotNull(receipt.get("task_id"))
    }

    @Test
    fun `端侧冷态未 opt-in 保持 MODEL_COLD fast fail`() {
        val coldLeg = object : AiOnDeviceLeg {
            override val availability = AiAvailability.COLD
            override fun complete(instruction: String, input: String, config: AiCompleteConfig) = "不该被调用"
        }
        val svc = AiCompleteService(coldLeg, cloudEngine(), SupplyQuota(), null, null, null, { 1000L }, null)
        val e = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }
            .exceptionOrNull()!!
        assertEquals(AiWire.FAIL_MODEL_COLD, status(e))
    }

    /** deadline 轮询等待异步受理终帧（fake 端腿快速，上界 5s 防挂死）。 */
    private fun awaitTerminal(frames: List<JsonObject>, timeoutMs: Long = 5000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (frames.any { it.has("id") && !it.has("method") }) return
            Thread.sleep(20)
        }
        throw AssertionError("deadline 内未收到同 id 终帧")
    }

    @Test
    fun `多帧承载 ack 即返 phase 帧下发 同 id 终帧`() {
        val svc = service(onDevice = deviceLeg("dev"))
        val frames = mutableListOf<JsonObject>()
        val params = completeParams().apply {
            add("_meta", JsonObject().apply { addProperty("progressToken", "tok-1") })
        }
        val ack = svc.accept(AiWire.METHOD_COMPLETE, params, "caller") { frames.add(it) }
        // ack 即返：{"_async": true}
        assertTrue(ack!!.get("_async")?.asBoolean == true)
        awaitTerminal(frames)
        // phase 帧序列（notifications/progress + _meta.phase）：STARTING_HOST 起始
        val phases = frames.filter { it.has("method") }.map {
            it.getAsJsonObject("params").getAsJsonObject("_meta").get("phase").asString
        }
        assertEquals(AiWire.PHASE_STARTING_HOST, phases.first())
        assertTrue(AiWire.PHASE_GENERATING in phases)
        // 同 id 终帧：result.text = 端侧产出
        val terminal = frames.last { it.has("id") && !it.has("method") }
        assertEquals("tok-1", terminal.get("id").asString)
        assertEquals("dev", terminal.getAsJsonObject("result").get("text").asString)
    }

    @Test
    fun `非 asyncCapable 保持同步单帧`() {
        val svc = service(onDevice = deviceLeg("dev"))
        var emitted = false
        val out = svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") { emitted = true }
        assertFalse(emitted) // 无 progressToken：不走 emit 口
        assertEquals("dev", out!!.get("text").asString)
    }

    // —— ③ K22 配额事务 ——

    @Test
    fun `并发槽占满 RESOURCE_BUSY 且释放后可再受理`() {
        val quota = SupplyQuota(maxConcurrent = 1)
        quota.acquire() // 外部占用唯一执行槽
        val svc = service(quota = quota)
        val e = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }.exceptionOrNull()!!
        assertEquals(AiWire.FAIL_RESOURCE_BUSY, status(e))
        // finally release 不吞外部占用（下溢钳零），但释放自身槽后新请求可达云腿。
        quota.release()
        val out = svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")
        assertEquals("ok", out?.get("text")?.asString)
    }

    @Test
    fun `受理段失败不计频次_产出才计`() {
        var ms = 0L
        // 频次窗口 1 次：失败受理不消耗 → 首次成功可达；成功消耗 1 次 → 第二次 RATE_LIMIT。
        val quota = SupplyQuota(frequency = goodhub.core.runtime.SamplingQuota(maxPerWindow = 1), maxConcurrent = 8)
        val failing = service(onDevice = null, cloud = null, quota = quota, nowMs = { ms })
        val e = runCatching { failing.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }.exceptionOrNull()!!
        assertEquals(AiWire.FAIL_HOST_OFFLINE, status(e))
        val svc = service(onDevice = null, cloud = cloudEngine(), quota = quota, nowMs = { ms })
        val first = svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")
        assertEquals("ok", first?.get("text")?.asString)
        val second = runCatching { svc.accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }.exceptionOrNull()!!
        assertEquals(AiWire.FAIL_RATE_LIMIT, status(second))
    }

    // —— ④ D1 路由（设备主裁决）——

    @Test
    fun `双腿皆缺 HOST_OFFLINE`() {
        val e = runCatching { service(onDevice = null, cloud = null).accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }
            .exceptionOrNull()!!
        assertEquals(AiWire.FAIL_HOST_OFFLINE, status(e))
    }

    @Test
    fun `端腿就绪走端侧_缺省路由设备主`() {
        val out = service(onDevice = deviceLeg()).accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")!!
        assertEquals("dev", out.get("text")?.asString)
        assertEquals("goodhub-on-device", out.get("model")?.asString)
    }

    @Test
    fun `端侧冷态零等待通道 MODEL_COLD fast_fail`() {
        val cold = object : AiOnDeviceLeg {
            override val availability = AiAvailability.COLD
            override fun complete(instruction: String, input: String, config: AiCompleteConfig) = "不该被调用"
        }
        val e = runCatching { service(onDevice = cold).accept(AiWire.METHOD_COMPLETE, completeParams(), "caller") }
            .exceptionOrNull()!!
        assertEquals(AiWire.FAIL_MODEL_COLD, status(e))
    }

    @Test
    fun `路由裁决可注入`() {
        val out = service(
            onDevice = deviceLeg(),
            route = { AiRouteLeg.CLOUD },
        ).accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")!!
        assertEquals("goodhub-cloud", out.get("model")?.asString)
    }

    // —— ⑤ HardwareGuard（探针未知 = 放行）——

    @Test
    fun `温控 SEVERE 端侧腿 DEVICE_THROTTLED`() {
        val e = runCatching {
            service(
                onDevice = deviceLeg(),
                probe = { AiHardwareProbe(thermalStatus = 3, batteryPct = null, isCharging = null) },
            ).accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")
        }.exceptionOrNull()!!
        assertEquals(AiWire.FAIL_DEVICE_THROTTLED, status(e))
    }

    @Test
    fun `探针未知放行`() {
        val out = service(onDevice = deviceLeg(), probe = { null })
            .accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")
        assertEquals("dev", out?.get("text")?.asString)
    }

    // —— ⑥ S17b：云腿 responseFormat 显式拒服务 ——

    @Test
    fun `云腿 responseFormat 显式拒服务不降级`() {
        val e = runCatching {
            service().accept(AiWire.METHOD_COMPLETE, completeParams(config = """{"responseFormat":"json"}"""), "caller")
        }.exceptionOrNull()!!
        assertEquals(AiWire.FAIL_ENGINE_FAILED, status(e))
        assertTrue(e.message!!.contains("responseFormat"))
    }

    // —— ⑦ per-caller 档案（v1 revoked 轴）——

    @Test
    fun `档案冻结 UNAUTHORIZED`() {
        val e = runCatching {
            service(profileOf = { AiCallerProfile(revoked = true) })
                .accept(AiWire.METHOD_COMPLETE, completeParams(), "caller")
        }.exceptionOrNull()!!
        assertEquals(AiWire.FAIL_UNAUTHORIZED, status(e))
    }

    // —— ⑧ ai/cancel 幂等 + K17 死亡 + QoS 抢占 ——

    @Test
    fun `cancel 未命中静默确认幂等`() {
        val out = service().accept(
            AiWire.METHOD_CANCEL,
            JsonObject().apply { addProperty(AiWire.KEY_CANCEL_ID, "nope") },
            "caller",
        )
        assertTrue(out != null && out.entrySet().isEmpty()) // 空结果帧形状（静默确认）
        // 缺 cancel_id → -32602
        val e = runCatching { service().accept(AiWire.METHOD_CANCEL, JsonObject(), "caller") }.exceptionOrNull()!!
        assertEquals(-32602, (e as McpRpcException).code)
    }

    @Test
    fun `callerDied 作废该 caller 全部在途且取消钩子触发`() {
        val svc = service()
        val entry = svc.registerInFlight("plugin-A", "req_1")
        var cancelled = false
        entry.cancel = { cancelled = true }
        svc.callerDied("plugin-A")
        assertTrue(cancelled)
        assertEquals(0, svc.inflightCount)
        // 其他 caller 在途不受牵连。
        val other = svc.registerInFlight("plugin-B", "req_2")
        svc.callerDied("plugin-A")
        assertEquals(1, svc.inflightCount)
        svc.callerDied("plugin-B")
        assertEquals(0, svc.inflightCount)
    }

    @Test
    fun `QoS 抢占置位并触发取消钩子`() {
        val svc = service()
        val entry = svc.registerInFlight("plugin-A", "req_1")
        var cancelled = false
        entry.cancel = { cancelled = true }
        svc.preemptAllForHostUse()
        assertTrue(cancelled)
        assertEquals(0, svc.inflightCount)
    }

    // —— ⑨ D2 收敛：sampling 适配壳与 ai/complete 同链 ——

    @Test
    fun `completeCore 走同一受理链`() {
        val svc = service(onDevice = deviceLeg())
        val out = svc.completeCore(instruction = "总结", input = "正文")
        // 缺省路由设备主——端腿就绪即端侧（与 ai/complete 同一裁决单源）。
        assertEquals("goodhub-on-device", out.model)
        assertEquals("dev", out.text)
    }
}
