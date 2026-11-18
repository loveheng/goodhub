package goodhub.core.mcp

import java.time.Duration
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 指数退避算法（语义源 lib/core/network/backoff.dart，连接韧性 F1.12 底座，
 * 纯计算零 IO，契约逐位镜像）。
 *
 * 抖动（jitter）是必需的：多连接同时重连会在同一时刻撞在一起（惊群），
 * 抖动把重试时刻打散。测试可注入 [random] 保证确定性。
 */
class ExponentialBackoff(
    /** 首次重试等待（attempt=0 时返回）。 */
    val initial: Duration = Duration.ofSeconds(1),
    /** 增长倍数（指数底）。 */
    val multiplier: Double = 2.0,
    /** 等待上限（防无限增长）。 */
    val max: Duration = Duration.ofSeconds(30),
    /** 最大重试次数；null = 无限重试（常驻连接场景）。 */
    val maxAttempts: Int? = 5,
    /** 抖动比例（0~1）：实际等待 = base × (1 ± jitter)。0 = 关闭抖动（测试）。 */
    val jitter: Double = 0.2,
    private val random: (() -> Double)? = null,
) {
    /** 第 [attempt] 次重试的等待时长（attempt 从 0 开始；纯函数，jitter=0 时可单测钉死）。 */
    fun delayFor(attempt: Int): Duration {
        val n = if (attempt < 0) 0 else attempt
        val maxMs = max.toMillis().toDouble()
        val baseMs = initial.toMillis() * Math.pow(multiplier, n.toDouble())
        val capped = if (baseMs > maxMs) maxMs else baseMs
        if (jitter <= 0) return Duration.ofMillis(capped.roundToLong())
        val r = random ?: { Math.random() }
        val factor = 1 - jitter + r() * jitter * 2
        val jittered = (capped * factor).roundToLong()
        return Duration.ofMillis(if (jittered < 0) 0 else jittered)
    }

    /** 第 [attempt] 次重试是否还在额度内（maxAttempts=null 恒 true）。 */
    fun shouldRetry(attempt: Int): Boolean = maxAttempts == null || attempt < maxAttempts

    /** 累计等待上限（观测用：全部重试耗完的最坏等待）。 */
    val totalWorstCase: Duration
        get() {
            val n = maxAttempts ?: 8
            var sum = 0L
            for (i in 0 until n) sum += delayFor(i).toMillis()
            return Duration.ofMillis(sum)
        }
}
