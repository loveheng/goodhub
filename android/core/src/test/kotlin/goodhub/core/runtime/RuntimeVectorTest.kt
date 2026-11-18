package goodhub.core.runtime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 收尾批向量对拍（P1｜15，向量候选以 Dart 源实现行为为锚，待人工过目固化）：
 * RunProfile 能力集 / DegradationController 状态机 / 配额事务 / 保留命名空间门禁。
 */
class RuntimeVectorTest {
    // —— RunProfile：能力上限唯一映射 ——

    @Test
    fun run_profile_capability_ceiling() {
        assertTrue(capabilitiesFor(RunProfile.chat).elicitation) // 恒需有人值守 UI
        assertTrue(capabilitiesFor(RunProfile.chat) == RunCapabilities.CHAT)
        val gateway = capabilitiesFor(RunProfile.gateway)
        assertTrue(gateway.sampling && !gateway.elicitation && !gateway.cowSync && !gateway.planFence)
        val headless = capabilitiesFor(RunProfile.headless)
        assertTrue(!headless.sampling && !headless.elicitation) // 无人值守全关（宿主资源不外借）
    }

    // —— DegradationController：状态机全迁移 ——

    private fun controller(clockMs: LongArray) = DegradationController(now = { clockMs[0] })

    @Test
    fun degradation_two_consecutive_5xx_degrades_and_recovers() {
        val clock = longArrayOf(1_000L)
        val c = controller(clock)
        c.reportServerError(502) // 单次不计满
        assertEquals(1, c.currentConsecutiveServerErrors)
        assertTrue(c.shouldUseCloud)
        c.reportServerError(429) // 计满 → 降级
        assertEquals(CloudHealth.degraded, c.currentHealth)
        assertFalse(c.shouldUseCloud) // 冷却期内新请求走端侧
        assertEquals(0, c.currentConsecutiveServerErrors) // 降级即清计数
        clock[0] = 1_000L + 30_000L // 冷却期满
        assertTrue(c.shouldUseCloud)
    }

    @Test
    fun degradation_non_server_error_not_counted_and_success_resets() {
        val clock = longArrayOf(1_000L)
        val c = controller(clock)
        c.reportServerError(404) // 4xx（非 429）不计
        c.reportServerError(500)
        assertEquals(1, c.currentConsecutiveServerErrors)
        c.reportSuccess()
        assertEquals(0, c.currentConsecutiveServerErrors)
        assertEquals(CloudHealth.healthy, c.currentHealth)
    }

    @Test
    fun degradation_transport_timeout_single_strike() {
        val clock = longArrayOf(1_000L)
        val c = controller(clock)
        c.reportTransportTimeout() // 单次即降级（连接/首Token/流内间隙）
        assertEquals(CloudHealth.degraded, c.currentHealth)
        assertFalse(c.shouldUseCloud)
    }

    @Test
    fun degradation_cool_down_boundary_exactly_at_cooldown() {
        val clock = longArrayOf(1_000L)
        val c = controller(clock)
        c.reportTransportTimeout()
        clock[0] = 1_000L + 29_999L // 差 1ms 不满
        assertFalse(c.shouldUseCloud)
        clock[0] = 1_000L + 30_000L // 恰达冷却期 → 探活
        assertTrue(c.shouldUseCloud)
    }

    // —— SamplingQuota / SupplyQuota：事务语义 ——

    @Test
    fun quota_frequency_window_and_pool_whitelist() {
        val q = SamplingQuota(maxPerWindow = 2, windowMs = 60_000L, caps = mapOf("instant" to 3))
        assertNull(q.tryConsume("caller", 0))
        assertNull(q.tryConsume("caller", 1_000))
        val wait = q.tryConsume("caller", 2_000) // 默认池满（2）
        assertTrue(wait != null && wait > 0)
        // 分池白名单：cap=3 独立计数
        assertNull(q.tryConsume("caller", 2_000, pool = "instant"))
        // 未登记 pool 归默认池（白名单判定单点完成）——默认池已满 → 拒绝
        assertTrue(q.tryConsume("caller", 3_000, pool = "ghost") == 57_000L)
        // peek 只读不消耗：连查不改计数
        assertTrue(q.peek("caller", 3_500) != null)
        assertEquals(3, q.snapshotHits(3_500).values.sumOf { it.size })
    }

    @Test
    fun quota_window_expiry_frees_slot() {
        val q = SamplingQuota(maxPerWindow = 1, windowMs = 10_000L)
        assertNull(q.tryConsume("k", 0))
        assertTrue(q.tryConsume("k", 5_000) != null) // 窗口内满
        assertNull(q.tryConsume("k", 10_001)) // 超窗条目清出 → 放行
    }

    @Test
    fun supply_quota_concurrent_slot_release_always() {
        val q = SupplyQuota(maxConcurrent = 2)
        assertTrue(q.acquire())
        assertTrue(q.acquire())
        assertFalse(q.acquire()) // 满员拒绝
        q.release()
        assertTrue(q.acquire())
        q.release()
        q.release()
        q.release() // 下溢钳零
        assertEquals(0, q.currentConcurrent)
    }

    @Test
    fun supply_quota_count_output_only_on_output() {
        val q = SupplyQuota(maxConcurrent = 2)
        // 受理段不扣频次：checkFrequency 只读
        assertNull(q.checkFrequency(0))
        assertNull(q.checkFrequency(1))
        // 实际产出才计入（默认池 20 次）
        assertNull(q.countOutput(2))
        assertNull(q.checkFrequency(3))
        assertTrue(q.currentConcurrent == 0) // acquire 未调用
    }

    // —— 保留命名空间门禁 ——

    @Test
    fun reserved_namespace_host_guarded_others_pass() {
        val hostTransport = object : ReservedNamespaceTransport {}
        assertServerIdMountable("host", hostTransport) // 内置 HostTransport 放行
        assertServerIdMountable("misc", Any()) // 非 host 任意传输放行
        assertThrows(ReservedNamespaceException::class.java) {
            assertServerIdMountable("host", Any()) // 外部插件/手填端点占用 host → 拒装
        }
    }
}
