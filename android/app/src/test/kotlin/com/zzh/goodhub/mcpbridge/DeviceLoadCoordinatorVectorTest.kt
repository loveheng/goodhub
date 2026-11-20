package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2b 冷装载协调向量候选（源 = hybrid_device_load.dart 实测行为锚定；待人工过目固化）。 */
class DeviceLoadCoordinatorVectorTest {

    private class Cap(var state: DeviceLoadCoordinator.LoadState, val failWith: DeviceLoadCoordinator.OnDeviceLoadException? = null) :
        DeviceLoadCoordinator.EnableCapable {
        override val loadState: DeviceLoadCoordinator.LoadState get() = state
        override fun enable() {
            failWith?.let { throw it } ?: run { state = DeviceLoadCoordinator.LoadState.ready }
        }
    }

    private val marker = object : DeviceLoadCoordinator.PendingLoadMarker {
        var marked = false
        override fun mark() { marked = true }
    }

    @Test
    fun readyOrNoCapGoesReady() {
        assertEquals(
            DeviceLoadCoordinator.Result.Ready::class,
            DeviceLoadCoordinator.coordinateDeviceLoad(null, foreground = false, cloudForbidden = false, hasCloud = true, pendingLoadMarker = marker)::class,
        )
        assertEquals(
            DeviceLoadCoordinator.Result.Ready::class,
            DeviceLoadCoordinator.coordinateDeviceLoad(Cap(DeviceLoadCoordinator.LoadState.ready), foreground = false, cloudForbidden = false, hasCloud = true, pendingLoadMarker = marker)::class,
        )
    }

    @Test
    fun scenarioBBackgroundColdLoadDefersWithoutCloudFallback() {
        val cap = Cap(DeviceLoadCoordinator.LoadState.idle)
        val m = marker
        val r = DeviceLoadCoordinator.coordinateDeviceLoad(cap, foreground = false, cloudForbidden = false, hasCloud = true, pendingLoadMarker = m)
        assertTrue(r is DeviceLoadCoordinator.Result.Deferred)
        assertTrue((r as DeviceLoadCoordinator.Result.Deferred).exception.contains("暂存"))
        assertTrue(m.marked) // PendingForegroundLoad 标记（TTL 30min）
        assertEquals(DeviceLoadCoordinator.LoadState.idle, cap.loadState) // 不装载不切云
    }

    @Test
    fun scenarioCForegroundLoadSucceeds() {
        val cap = Cap(DeviceLoadCoordinator.LoadState.idle)
        val r = DeviceLoadCoordinator.coordinateDeviceLoad(cap, foreground = true, cloudForbidden = false, hasCloud = true, pendingLoadMarker = marker)
        assertEquals(DeviceLoadCoordinator.Result.Ready::class, r::class)
        assertEquals(DeviceLoadCoordinator.LoadState.ready, cap.loadState)
    }

    @Test
    fun terminalLoadFailureFailsFastWithoutCloud() {
        val cap = Cap(DeviceLoadCoordinator.LoadState.idle, failWith = DeviceLoadCoordinator.OnDeviceLoadException("资产缺失", degraded = false, retryable = false))
        val r = DeviceLoadCoordinator.coordinateDeviceLoad(cap, foreground = true, cloudForbidden = false, hasCloud = true, pendingLoadMarker = marker)
        assertTrue((r as DeviceLoadCoordinator.Result.Deferred).exception.contains("端侧加载失败"))
    }

    @Test
    fun recoverableFailureFallsBackToCloudUnlessForbidden() {
        val cap = Cap(DeviceLoadCoordinator.LoadState.idle, failWith = DeviceLoadCoordinator.OnDeviceLoadException("进程被杀", degraded = false, retryable = true))
        val r = DeviceLoadCoordinator.coordinateDeviceLoad(cap, foreground = true, cloudForbidden = false, hasCloud = true, pendingLoadMarker = marker)
        assertEquals(DeviceLoadCoordinator.Result.CloudFallback::class, r::class) // 可自愈类 → 切云保产出
        // 排除位守卫（S14e）：声明禁止云端 → 显式失败不切云
        val forbidden = DeviceLoadCoordinator.coordinateDeviceLoad(cap, foreground = true, cloudForbidden = true, hasCloud = true, pendingLoadMarker = marker)
        assertTrue((forbidden as DeviceLoadCoordinator.Result.Deferred).exception.contains("禁止云端"))
    }

    @Test
    fun recoverableFailureWithoutCloudDefersWithRetryHint() {
        val cap = Cap(DeviceLoadCoordinator.LoadState.idle, failWith = DeviceLoadCoordinator.OnDeviceLoadException("热降级", degraded = true, retryable = false))
        val r = DeviceLoadCoordinator.coordinateDeviceLoad(cap, foreground = true, cloudForbidden = false, hasCloud = false, pendingLoadMarker = marker)
        assertTrue((r as DeviceLoadCoordinator.Result.Deferred).exception.contains("可稍后重试"))
    }

    // —— pendingLoad 暂存标记新鲜判据（余项接线批，Dart OnDevicePendingLoad.remaining 镜像）——

    @Test
    fun pendingLoadFreshnessSemantics() {
        val now = 1_000_000_000L
        // 无标记 = 无待办。
        assertEquals(false, DeviceLoadCoordinator.isPendingLoadFresh(null, now))
        // 新鲜：刚打的标记。
        assertEquals(true, DeviceLoadCoordinator.isPendingLoadFresh(now - 1_000L, now))
        // TTL 边界：TTL-1ms 新鲜 / TTL 整点过期。
        assertEquals(true, DeviceLoadCoordinator.isPendingLoadFresh(now - DeviceLoadCoordinator.PENDING_LOAD_TTL_MS + 1, now))
        assertEquals(false, DeviceLoadCoordinator.isPendingLoadFresh(now - DeviceLoadCoordinator.PENDING_LOAD_TTL_MS, now))
        // 长期陈旧标记 = 过期丢弃。
        assertEquals(false, DeviceLoadCoordinator.isPendingLoadFresh(now - 3L * 24 * 60 * 60 * 1000, now))
    }
}
