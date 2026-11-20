package com.zzh.goodhub.mcpbridge

/**
 * 混合引擎冷装载协调（语义源 lib/coordinator/hybrid_device_load.dart，
 * S3 拆分件，契约逐位镜像；native-migration P3｜2b 路由件族切片二）。
 *
 * 场景 A/B/C 切云语义拆分（2026-10-30 用户裁决）的装载状态机：
 * - A 已加载但运行期夭折 → EngineDiedException 静默无缝切云（DeviceLeg 承接）；
 * - B 未加载冷启动 + 后台触发 → 不切云不报错，打 PendingForegroundLoad 标记
 *   （TTL 30min）暂存退出，等下次前台；
 * - C 未加载冷启动 + 前台用户发起 → 加载态 + 超时保护 → 终态失败显式报错；
 *   可自愈类（进程被杀/热降级）按需降级云端。
 */
object DeviceLoadCoordinator {

    /** 端侧装载状态（Dart OnDeviceLoadState 镜像面）。 */
    enum class LoadState { ready, loading, idle }

    /** 显式装载能力（Dart OnDeviceEnableCapable 镜像面）。 */
    interface EnableCapable {
        val loadState: LoadState
        fun enable()
    }

    /** 装载失败分类（Dart OnDeviceLoadException：reason + degraded/retryable 位）。 */
    class OnDeviceLoadException(val reason: String, val degraded: Boolean, val retryable: Boolean) : Exception(reason)

    /** 装载暂存标记位（Dart OnDevicePendingLoad.mark 镜像；生产接落盘 TTL 30min）。 */
    interface PendingLoadMarker {
        fun mark()
    }

    /** 场景 B 暂存标记键（宿主 ondevice prefs 键域；值 = epoch 毫秒）。 */
    const val PENDING_LOAD_KEY = "ondevice.pendingLoad"

    /** 暂存标记 TTL（Dart OnDevicePendingLoad.ttl 同值 30min：过期即弃）。 */
    const val PENDING_LOAD_TTL_MS = 30L * 60L * 1000L

    /**
     * 暂存标记新鲜判据（Dart OnDevicePendingLoad.remaining 语义镜像）：
     * null/缺失 = 无待办；未过 TTL = 新鲜（含时钟轻微前跳的容差口径）。
     */
    fun isPendingLoadFresh(markerMs: Long?, nowMs: Long): Boolean =
        markerMs != null && nowMs - markerMs < PENDING_LOAD_TTL_MS

    /** 协调出口（send 编排按此分派：继续端侧 / 本轮显式收口 / 降级云端）。 */
    sealed class Result {
        /** 装载就绪（或本就 ready）→ 继续端侧发送。 */
        object Ready : Result()

        /** 本轮显式收口（场景 B 暂存通告 / q-1 终态装载失败——语义同形：不切云）。 */
        data class Deferred(val exception: String) : Result()

        /** 场景 C 可自愈类 → 本轮降级云端完成（产出优先 + §5.2 Thermal→Cloud）。 */
        object CloudFallback : Result()
    }

    /**
     * 协调冷装载（懒加载兜底：首次命中端侧路径才显式加载——bind→就绪→资产→
     * loadModel→数据面 worker，加载过程对用户可见 loadState=loading）。
     *
     * [cap] 为 null = 端侧引擎无显式装载能力 → 直接视为就绪（旧引擎形态兼容）。
     * 装载等待期取消 = 放弃本轮等待，绝不中止装载（D3 裁决：单进程单装载纪律
     * 下中止装载即进程自杀重启）。
     */
    fun coordinateDeviceLoad(
        cap: EnableCapable?,
        foreground: Boolean,
        cloudForbidden: Boolean,
        hasCloud: Boolean,
        pendingLoadMarker: PendingLoadMarker,
    ): Result {
        if (cap == null || cap.loadState == LoadState.ready) {
            return Result.Ready
        }
        // 场景 B：后台冷装载 → 不切云，打 PendingForegroundLoad 标记暂存等前台。
        if (!foreground) {
            pendingLoadMarker.mark()
            return Result.Deferred("端侧模型将在你回到前台时自动加载（后台加载已暂存）")
        }
        try {
            // D3 残余取消语义（S14b 钉死）：取消本轮 = 放弃本轮等待，绝不中止
            // 装载——禁中止装载优先于即时退出，装载完成后下一轮命中即秒级复用。
            cap.enable()
        } catch (e: OnDeviceLoadException) {
            // 终态失败（资产缺失/设备不支持/内存不足）→ q-1 显式报错不切云；
            // 可自愈类（retryable=进程/通道中断、degraded=热降级）→ 切云完成
            // 本轮（产出优先；真机实证：LMK 连杀时等自愈 = 干等 2 分钟以上）。
            val recoverable = e.degraded || e.retryable
            if (!recoverable) {
                return Result.Deferred("端侧加载失败：${e.reason}")
            }
            // 排除位守卫（S14e）：可自愈类原语义 = 切云；声明禁止云端 → 显式失败。
            if (cloudForbidden) {
                return Result.Deferred("端侧加载失败：${e.reason}（本步声明禁止云端，不切云）")
            }
            if (!hasCloud) {
                return Result.Deferred("端侧加载失败：${e.reason}（可稍后重试）")
            }
            return Result.CloudFallback
        }
        return Result.Ready
    }
}
