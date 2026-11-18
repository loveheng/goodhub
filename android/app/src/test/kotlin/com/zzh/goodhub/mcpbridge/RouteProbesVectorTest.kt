package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2b 路由探针采集向量候选（源 = hybrid_route_probes.dart 实测行为锚定；待人工过目固化）。 */
class RouteProbesVectorTest {

    @Test
    fun offlineProbeExceptionCountsAsOnline() {
        val p = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = true,
            preferOnDevice = false, onDeviceMounted = false, enableCapableState = null,
            isOffline = { throw IllegalStateException("probe broken") },
        )
        assertFalse(p.offline) // 探测异常视作在线（朝向更丰富路径，P2-1）
    }

    @Test
    fun deviceGateRetriesTwiceThenUnknown() {
        var attempts = 0
        val p = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = true,
            preferOnDevice = false, onDeviceMounted = false, enableCapableState = null,
            deviceTierGate = { attempts++; throw IllegalStateException("gate broken") },
        )
        assertEquals(2, attempts) // 重试 2 次仍失败
        assertFalse(p.gate.pass)
        assertTrue(p.gate.unknown) // 端侧状态未知如实留痕（2026-11-18 修实现对齐口径）
    }

    @Test
    fun foregroundProbeExceptionTreatedAsBackground() {
        val p = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = false,
            preferOnDevice = false, onDeviceMounted = true,
            enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            isForeground = { throw IllegalStateException("fg broken") },
        )
        assertEquals(CapabilityRouter.CallerSubject.hostBackground, p.subject) // 保守：宁暂存不误切云
    }

    @Test
    fun wantDeviceTrueWhenOfflineOrPreferOrCloudDegraded() {
        assertTrue(
            RouteProbes.collect(
                hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = true,
                preferOnDevice = true, onDeviceMounted = true, enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            ).wantDevice
        )
        assertTrue(
            RouteProbes.collect(
                hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = false,
                preferOnDevice = false, onDeviceMounted = true, enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            ).wantDevice
        )
    }

    @Test
    fun residentMatchedByDirNamePrefixWithDigest() {
        val p = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = false, // 云降级 → wantDevice=true
            preferOnDevice = false, onDeviceMounted = true,
            enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            modelResolver = { RouteProbes.ModelOption("qwen2b", 4096) },
            residentTicketModelId = { "qwen2b@abc123" }, // modelIdOf = dirName@digest
        )
        assertTrue(p.wantDevice)
        assertTrue(p.residentMatched == true) // dirName 前缀比对命中
    }

    @Test
    fun availMemProbeExceptionYieldsNullNotTension() {
        val p = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = true,
            preferOnDevice = false, onDeviceMounted = true,
            enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            availMemProbe = { throw IllegalStateException("mem broken") },
        )
        assertNull(p.availMemBytes) // 取证不可达不判，禁把探针故障读成内存紧张
    }

    @Test
    fun coldDeviceSkipsResidentTicket() {
        val p = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = true,
            preferOnDevice = false, onDeviceMounted = true,
            enableCapableState = DeviceLoadCoordinator.LoadState.idle, // 冷态
            modelResolver = { RouteProbes.ModelOption("qwen2b", 4096) },
            residentTicketModelId = { "qwen2b" },
        )
        assertTrue(p.deviceCold)
        assertNull(p.residentMatched) // 冷态下无驻留可言，换驻留禁令不适用
    }
}
