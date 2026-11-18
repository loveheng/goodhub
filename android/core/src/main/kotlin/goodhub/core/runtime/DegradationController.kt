package goodhub.core.runtime

/**
 * 云端健康降级控制器（Dart `degradation_controller.dart` 语义镜像，P1 收尾批
 * 抽纯；architecture §2 降级判据定值，M2-T7 实测调参）。
 *
 * 判据（纯状态机无 I/O）：
 * - 传输超时（连接 >connectTimeout / 首 Token >firstTokenTimeout / 流内间隙
 *   >interEventGapTimeout 自适应窗口）**单次即降级**；流内间隙由传输层字节
 *   活体（含 SSE 心跳）重置、随请求已耗时放宽、无上限——活体连接永不掐断，
 *   长思考不误杀，仅真死连接被兜底下限捕获；
 * - 连续 maxConsecutiveServerErrors 次 HTTP 5xx/429 降级（其余状态码不计）；
 * - 降级后 recoveryCooldown 冷却期内新请求直接走端侧；冷却期满新请求回归云端
 *   探活（抢占语义：不影响已开始的推理，仅新任务路由）。
 */
enum class CloudHealth { healthy, degraded }

/** 可注入时钟（单测控制冷却期推进；epoch 毫秒）。 */
fun interface Clock : java.util.function.LongSupplier {
    override fun getAsLong(): Long
}

class DegradationController(
    val maxConsecutiveServerErrors: Int = 2,
    /** 冷却期（毫秒）。 */
    val recoveryCooldownMs: Long = 30_000L,
    /** 连接超时判据（引擎构造时取用：硬传输超时，超即 CloudNetworkException）。 */
    val connectTimeoutMs: Long = 5_000L,
    /** 首 Token 超时判据：连接→首个可见事件的静默上限（2026-10-21 调参 8s→30s：思考期首字节前静默的推理型提供商误杀率高）。 */
    val firstTokenTimeoutMs: Long = 30_000L,
    /** 流内事件间隙判据**下限**：真死连接兜底（活体重置 + 自适应放宽 + 无上限，仅真死连接被捕获）。 */
    val interEventGapTimeoutMs: Long = 120_000L,
    private val now: Clock = Clock { System.currentTimeMillis() },
) {
    private var health = CloudHealth.healthy
    private var consecutiveServerErrors = 0
    private var degradedAt: Long? = null

    val currentHealth: CloudHealth get() = health

    /** 当前连续 5xx/429 计数（观测用）。 */
    val currentConsecutiveServerErrors: Int get() = consecutiveServerErrors

    /** 新请求是否应走云端（冷却期内 false；冷却期满 true = 允许探活）。 */
    val shouldUseCloud: Boolean
        get() {
            if (health == CloudHealth.healthy) return true
            val at = degradedAt ?: return true
            return now.getAsLong() - at >= recoveryCooldownMs
        }

    /** HTTP 服务端错误计数；仅 5xx/429 计入（判据口径），计满降级。 */
    fun reportServerError(statusCode: Int) {
        val serverSide = statusCode in 500..599 || statusCode == 429
        if (!serverSide) return
        consecutiveServerErrors++
        if (consecutiveServerErrors >= maxConsecutiveServerErrors) {
            enterDegraded()
        }
    }

    /** 传输超时/连接失败——单次即降级。 */
    fun reportTransportTimeout() = enterDegraded()

    /** 云端整流成功 → 复位计数与降级态（冷却期满探活成功即回归）。 */
    fun reportSuccess() {
        consecutiveServerErrors = 0
        health = CloudHealth.healthy
        degradedAt = null
    }

    private fun enterDegraded() {
        health = CloudHealth.degraded
        degradedAt = now.getAsLong()
        consecutiveServerErrors = 0
    }
}
