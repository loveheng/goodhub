package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.ConnectionHealthState
import goodhub.core.mcp.ExponentialBackoff
import goodhub.core.mcp.McpNetworkException
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 心跳/退避调度桥（:app 桥层，native-migration §4.2 桥面落位）。
 *
 * 语义源 = lib/mcp/connection_health.dart（周期心跳）+ connection_manager.dart
 * （重连退避调度）的执行面：:core 承载状态机（ConnectionHealthState）与退避
 * 计算（ExponentialBackoff 纯函数），本桥只把定时器与等待落到 java.util.concurrent
 * 调度器上——业务语义零内联。
 *
 * D16 作用域隔离：仅可轮询连接启动周期心跳；Binder 连接依赖 DeathRecipient
 * 事件感知，严禁轮询（调用方按 transport 能力自行判定后再 start）。
 */
class McpHealthScheduler(
    /** 心跳探活执行体（对位 McpClient.ping；抛异常 = 探活失败）。 */
    private val ping: () -> Unit,
    private val state: ConnectionHealthState,
    /** 心跳周期（D16：15s）。 */
    private val interval: Duration = Duration.ofSeconds(15),
    /** 单次探活超时（D16：5s）——超时计入失败，避免挂死判定。 */
    private val probeTimeout: Duration = Duration.ofSeconds(5),
    /** 重连退避（attempt 递增，避免惊群）。 */
    private val backoff: ExponentialBackoff = ExponentialBackoff(),
) {
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mcp-health-trigger").apply { isDaemon = true }
    }

    /** 探活执行池（与触发器分离——单线程调度器上 submit 自等会死锁：周期 tick
     *  占住唯一线程等一个排在自己后面的任务，恒超时判失败 → 健康端点 ~30s 必判
     *  OFFLINE 且永不恢复）。 */
    private val prober: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mcp-health-prober").apply { isDaemon = true }
    }

    private var periodicOn = false

    /** 启动周期心跳（幂等）：立即首探，不等首个周期。 */
    @Synchronized
    fun start() {
        if (periodicOn) return
        periodicOn = true
        tick()
        scheduler.scheduleWithFixedDelay({ tick() }, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** 停止心跳：状态机计数清零，调度任务保留（幂等 start 复用）。 */
    @Synchronized
    fun stop() {
        periodicOn = false
        state.reset()
    }

    /** 单次探活：成功 online；超时 busyExempt；连接级错误恒计数（修复 A+B 分级）。 */
    fun tick() {
        val task = prober.submit { ping() }
        try {
            task.get(probeTimeout.toMillis(), TimeUnit.MILLISECONDS)
            state.tickSuccess()
        } catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(true)
            state.tickSuccessTimedOut(busyExempt = true)
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is McpNetworkException) {
                // 传输层把自身超时包成 transport timeout 文案——与连接级失败分级（修复 B）。
                state.tickSuccessTimedOut(busyExempt = cause.message?.contains("timeout") ?: false)
            } else {
                state.tickSuccessTimedOut(busyExempt = false)
            }
        } catch (e: Exception) {
            state.tickSuccessTimedOut(busyExempt = false)
        }
    }

    /**
     * 退避等待执行（重连前调用，对位 Dart Future.delayed）：返回建议等待时长，
     * 阻塞 sleep 由调用方线程承担或经 [waitOut] 在调度器上等待。
     */
    fun backoffWaitFor(attempt: Int): Duration = backoff.delayFor(attempt)

    fun waitOut(d: Duration) {
        if (d > Duration.ZERO) {
            runCatching { Thread.sleep(d.toMillis()) }
        }
    }

    fun shutdown() {
        scheduler.shutdownNow()
        prober.shutdownNow()
    }
}
