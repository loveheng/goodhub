package com.zzh.goodhub.mcpbridge

import goodhub.core.ai.AiCompleteConfig
import goodhub.core.ai.SupplyTaskPool

/**
 * Deferred 消费执行器（批四后续：SupplyTaskPool claim 后的实际执行/交付挂位）。
 *
 * Dart 语义源 supply_task_pool.dart「顺风车/黄金窗口消费」——**No Active
 * Polling**：本件零线程零定时器，[drain] 由调用方沿事件触发：
 * - 冷装载就绪后（端侧算力腾出 = 黄金窗口）；
 * - 新任务入池后（submit 侧）；
 * - 宿主生成收尾后（引擎空闲）。
 *
 * 排空循环：claimNext（认领最旧 queued）→ 端侧单发（临时会话语义）→
 * 产物落账交付；失败回池（requeue：retries≥3 转毒丸死信停止重排）。
 * 单 drain 内串行排空（单执行槽纪律——EngineDeviceFace 自带 synchronized）。
 */
class AiDeferredTaskExecutor(
    private val pool: SupplyTaskPool,
    private val deviceFace: EngineDeviceFace,
) {
    /** 排空中标记（防并发 drain 重入——单执行槽纪律的执行面镜像）。 */
    private val draining = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 排空回调（消费进度通告；null = 静默）。 */
    var onDrained: ((delivered: Int) -> Unit)? = null

    /**
     * 排空：循环认领→执行→交付，直至池空或端侧不可用。返回交付条数。
     * 端侧不可用（未装载/冷态）= 非黄金窗口，立即停止（不阻塞不轮询）。
     */
    fun drain(): Int {
        if (!draining.compareAndSet(false, true)) return 0
        var delivered = 0
        try {
            while (true) {
                val entry = pool.claimNext() ?: break
                if (deviceFace.unavailableReason() != null) {
                    // 端侧不可用：回池待下个黄金窗口（本 drain 终止）。
                    pool.requeue(entry.taskId, deviceFace.unavailableReason() ?: "端侧不可用")
                    break
                }
                val outcome = runCatching {
                    val promptJson = buildOnDeviceChatPromptJson(
                        listOf(
                            goodhub.core.cloud.SystemMessage(entry.instruction),
                            goodhub.core.cloud.UserMessage(entry.input),
                        ),
                        contextTokens = null,
                    )
                    deviceFace.generateStream(promptJson, DEFAULT_MAX_TOKENS).joinToString("")
                }
                outcome.fold(
                    onSuccess = { text ->
                        if (pool.markDelivered(entry.callerKey, entry.taskId, text)) {
                            delivered += 1
                        } else {
                            pool.requeue(entry.taskId, "交付失败（任务条目缺失或状态漂移）")
                        }
                    },
                    onFailure = { e ->
                        // 失败回池（retries≥3 转毒丸死信）；死信 = 停止重排该任务。
                        val requeued = pool.requeue(entry.taskId, e.message ?: "执行失败")
                        if (!requeued) break
                    },
                )
            }
        } finally {
            draining.set(false)
        }
        onDrained?.invoke(delivered)
        return delivered
    }

    companion object {
        /** 消费执行缺省 maxTokens（对位 AiCompleteConfig.effectiveMaxTokens 缺省）。 */
        const val DEFAULT_MAX_TOKENS = 512
    }
}
