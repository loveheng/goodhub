package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2b 路由判定链向量候选（源 = capability_router.dart 实测行为锚定；待人工过目固化）。 */
class CapabilityRouterVectorTest {

    private val interactive = CapabilityRouter.Requirement(latencyClass = CapabilityRouter.LatencyClass.interactive)

    @Test
    fun stage1DeclarationNeedsToolsRoutesToCloud() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = CapabilityRouter.Requirement(needsTools = true),
            deviceMounted = true, deviceCold = false, profileExcluded = false, offline = false,
        )
        assertFalse(v.deviceAllowed)
        assertEquals(CapabilityRouter.Stage.declaration, v.blockedAt)
        assertTrue(v.declarationSide) // 声明自身可满足性侧（编排问题）
        assertFalse(v.localOnlyViolation) // 无排除位 → 分流云端
    }

    @Test
    fun stage1SelfContradictionFailsFast() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = CapabilityRouter.Requirement(needsTools = true, localOnly = true),
            deviceMounted = true, deviceCold = false, profileExcluded = false, offline = false,
        )
        assertTrue(v.localOnlyViolation) // 声明自相矛盾 = 快速失败不切云
        assertTrue(v.declarationSide)
    }

    @Test
    fun stage2WindowAdmissionAndDoubleUnknownPasses() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive,
            deviceMounted = true, deviceCold = false, profileExcluded = false, offline = false,
            windowTokens = 4096, inputEstimateTokens = 4096 - 512 - 64 + 1, // 恰超窗
        )
        assertEquals(CapabilityRouter.Stage.windowAdmission, v.blockedAt)
        assertTrue(v.declarationSide)
        // 双未知不拦（窗口或估算任一缺席即放行，S14c 前口径延续）
        val pass = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive,
            deviceMounted = true, deviceCold = false, profileExcluded = false, offline = false,
        )
        assertTrue(pass.deviceAllowed)
    }

    @Test
    fun stage3LatencyColdInteractive() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive, deviceMounted = true, deviceCold = true,
            profileExcluded = false, offline = false,
        )
        assertEquals(CapabilityRouter.Stage.latency, v.blockedAt)
        assertTrue(v.reason.contains("COLD_LOAD_BYPASSED_TO_CLOUD"))
        // 在线冷态分流云端可被排除位改判
        assertTrue(v.localOnlyViolation || !v.declarationSide)
    }

    @Test
    fun stage3OfflineColdExemptFromLocalOnlyReclass() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = CapabilityRouter.Requirement(localOnly = true, latencyClass = CapabilityRouter.LatencyClass.interactive),
            deviceMounted = true, deviceCold = true, profileExcluded = false, offline = true,
        )
        assertEquals(CapabilityRouter.Stage.latency, v.blockedAt)
        assertFalse(v.localOnlyViolation) // 离线冷态处置 = 装载等待（排除位不改变处置，例外①）
        assertTrue(v.reason.contains("OFFLINE_COLD_LOAD_WAIT"))
    }

    @Test
    fun stage4ReadinessAndResidentMismatch() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive, deviceMounted = false, deviceCold = false,
            profileExcluded = false, offline = false,
        )
        assertEquals(CapabilityRouter.Stage.readiness, v.blockedAt)
        // 驻留不匹配 + 后台主体 → 分流云端（K19 禁换驻留）
        val r = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive, deviceMounted = true, deviceCold = false,
            profileExcluded = false, offline = false,
            subject = CapabilityRouter.CallerSubject.hostBackground, residentMatched = false,
        )
        assertEquals(CapabilityRouter.Stage.readiness, r.blockedAt)
        assertTrue(r.reason.contains("宿主后台任务"))
    }

    @Test
    fun stage5MemoryFloorCloudFallback() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive, deviceMounted = true, deviceCold = false,
            profileExcluded = false, offline = false,
            availMemBytes = 512 * 1024 * 1024, // 跌破 1GB 地板
        )
        assertEquals(CapabilityRouter.Stage.memoryFloor, v.blockedAt)
        assertFalse(v.localOnlyViolation) // 资源故障类 → 分流云端保产出
    }

    @Test
    fun stage6QuotaGovernanceFastFail() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive, deviceMounted = true, deviceCold = false,
            profileExcluded = false, offline = false, quotaExceeded = true,
        )
        assertEquals(CapabilityRouter.Stage.quota, v.blockedAt)
        assertTrue(v.governanceViolation) // 治理违规类：快速失败不切云（K9）
        assertFalse(v.localOnlyViolation) // 治理违规另有承接（例外②）
    }

    @Test
    fun allowWhenAllStagesPass() {
        val v = CapabilityRouter.evaluateDeviceRoute(
            requirement = interactive, deviceMounted = true, deviceCold = false,
            profileExcluded = false, offline = false,
        )
        assertTrue(v.deviceAllowed)
        assertEquals(null, v.blockedAt)
    }

    @Test
    fun inputOverflowHelperAndChatDerivation() {
        assertTrue(CapabilityRouter.onDeviceInputOverflows(100, 512, 100 + 512 + 64 - 1)) // 恰超窗 1
        // 聊天推导：无工具 → 端侧可服务声明
        val r = CapabilityRouter.deriveChatRequirement(0)
        assertFalse(r.needsTools)
    }
}
