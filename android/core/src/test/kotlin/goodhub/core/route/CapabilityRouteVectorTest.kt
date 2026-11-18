package goodhub.core.route

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 路由链向量对拍（P1｜24，向量候选以 Dart 源实现行为为锚，待人工过目固化）：
 * 六段判定链逐段 / 落空分类（治理违规 vs 排除位违规 vs 资源故障）/ 窗口预检。
 */
class CapabilityRouteVectorTest {
    private val plain = CapabilityRequirement(
        needsTools = false,
        needsStructuredOutput = false,
        localOnly = false,
        latencyClass = LatencyClass.interactive,
    )

    private fun localOnly(latency: LatencyClass = LatencyClass.background) =
        CapabilityRequirement(needsTools = false, localOnly = true, latencyClass = latency)

    // —— ① 声明段 ——

    @Test
    fun route_declaration_contradiction_and_tool_needs() {
        // 声明自相矛盾：禁云端 + 端侧承载缺位 → 显式失败（声明侧）
        val r = evaluateDeviceRoute(
            CapabilityRequirement(needsTools = true, localOnly = true),
            deviceMounted = true, deviceCold = false,
        )
        assertEquals(DeviceRouteStage.declaration, r.blockedAt)
        assertTrue(r.declarationSide && r.localOnlyViolation && !r.deviceAllowed)
        // needsTools（云端可服务）→ 分流云端（声明侧，非排除位）
        val r2 = evaluateDeviceRoute(
            CapabilityRequirement(needsTools = true), deviceMounted = true, deviceCold = false,
        )
        assertTrue(r2.declarationSide && !r2.localOnlyViolation)
        // 结构化产出（K15）→ 分流云端
        assertEquals(
            DeviceRouteStage.declaration,
            evaluateDeviceRoute(
                CapabilityRequirement(needsStructuredOutput = true), deviceMounted = true, deviceCold = false,
            ).blockedAt,
        )
    }

    // —— ② 窗口准入段 ——

    @Test
    fun route_window_admission_both_known_and_budget() {
        val r = evaluateDeviceRoute(
            plain, deviceMounted = true, deviceCold = false,
            windowTokens = 1000, inputEstimateTokens = 950, outputReserve = 512,
        )
        assertEquals(DeviceRouteStage.windowAdmission, r.blockedAt)
        assertTrue(r.declarationSide) // 超窗 = 声明可满足性侧（切云保产出）
        // 双未知不拦（窗口未知不误杀端侧）
        assertEquals(DeviceRouteVerdict.ALLOW, evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false))
        // 声明预算维度独立裁决（窗口未知时）
        val r2 = evaluateDeviceRoute(
            plain.copy(tokenBudget = 100), deviceMounted = true, deviceCold = false, inputEstimateTokens = 90,
        )
        assertEquals(DeviceRouteStage.windowAdmission, r2.blockedAt)
    }

    // —— ③ 时效段（离线冷态 vs 在线冷态，排除位例外口径） ——

    @Test
    fun route_latency_offline_cold_vs_online_cold() {
        val lo = localOnly(LatencyClass.interactive) // 交互级才进时效段判定
        // 离线冷态 → 装载等待：localOnly 不改判（云端不可达，分流必失败）
        val r1 = evaluateDeviceRoute(lo, deviceMounted = true, deviceCold = true, offline = true)
        assertEquals(DeviceRouteStage.latency, r1.blockedAt)
        assertFalse(r1.localOnlyViolation)
        // 在线冷态 → 分流云端；带 localOnly → 改判排除位违规快速失败
        val r2 = evaluateDeviceRoute(lo, deviceMounted = true, deviceCold = true, offline = false)
        assertEquals(DeviceRouteStage.latency, r2.blockedAt)
        assertTrue(r2.localOnlyViolation && !r2.governanceViolation)
    }

    // —— ④ 就绪段 + 驻留匹配（K19） ——

    @Test
    fun route_readiness_unmounted_and_residency_k19() {
        assertEquals(
            DeviceRouteStage.readiness,
            evaluateDeviceRoute(plain, deviceMounted = false, deviceCold = false).blockedAt,
        )
        // 后台任务驻留不匹配 → 分流云端（禁换驻留）
        val r = evaluateDeviceRoute(
            plain, deviceMounted = true, deviceCold = false,
            subject = CallerSubject.hostBackground, residentMatched = false,
        )
        assertEquals(DeviceRouteStage.readiness, r.blockedAt)
        assertTrue(r.reason.contains("宿主后台任务"))
        // 前台交互可换驻留 → 不拦
        assertEquals(
            DeviceRouteVerdict.ALLOW,
            evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, residentMatched = false),
        )
        // residentMatched = null（取证不可达）不拦
        assertEquals(
            DeviceRouteVerdict.ALLOW,
            evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, residentMatched = null),
        )
    }

    // —— ⑤ 准入画像 + ⑤' 内存地板 ——

    @Test
    fun route_profile_excluded_and_memory_floor() {
        assertEquals(
            DeviceRouteStage.admissionProfile,
            evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, profileExcluded = true).blockedAt,
        )
        val floor = K_AVAIL_MEM_ABSOLUTE_FLOOR_BYTES
        val r = evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, availMemBytes = floor)
        assertEquals(DeviceRouteStage.memoryFloor, r.blockedAt) // 恰达地板 → 落空（<=）
        // 地板之上不拦
        assertEquals(
            DeviceRouteVerdict.ALLOW,
            evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, availMemBytes = floor + 1),
        )
        // 探针不可达（null）不拦
        assertEquals(
            DeviceRouteVerdict.ALLOW,
            evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, availMemBytes = null),
        )
    }

    // —— ⑥ 配额段（治理违规，快速失败不切云） ——

    @Test
    fun route_quota_governance_violation() {
        val r = evaluateDeviceRoute(plain, deviceMounted = true, deviceCold = false, quotaExceeded = true)
        assertEquals(DeviceRouteStage.quota, r.blockedAt)
        assertTrue(r.governanceViolation && !r.declarationSide)
        // 带排除位 + 配额 → 治理违规优先（排除位不改判，配额段本就不切云）
        val r2 = evaluateDeviceRoute(localOnly(), deviceMounted = true, deviceCold = false, quotaExceeded = true)
        assertTrue(r2.governanceViolation && !r2.localOnlyViolation)
    }

    @Test
    fun route_on_device_input_overflows_formula() {
        // 内容 + 输出预留 + 64 脚手架 > 窗口
        assertFalse(onDeviceInputOverflows(100, 512, 700)) // 恰好 676 <= 700
        assertTrue(onDeviceInputOverflows(100, 512, 675))
    }

    @Test
    fun route_derive_chat_requirement_tool_face() {
        // 无工具 → toolFaceOk → needsTools=false
        assertFalse(deriveChatRequirement(toolsCount = 0).needsTools)
        // 带工具 + 策略放行 → needsTools=false
        assertFalse(deriveChatRequirement(toolsCount = 2, deviceToolPolicy = { true }).needsTools)
        // 带工具 + 策略拒绝 → needsTools=true
        assertTrue(deriveChatRequirement(toolsCount = 2, deviceToolPolicy = { false }).needsTools)
        // 带工具 + 无策略 → 保守 needsTools=true
        assertTrue(deriveChatRequirement(toolsCount = 2).needsTools)
    }
}
