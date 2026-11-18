package goodhub.core.mcp

/**
 * MCP 周期心跳状态机（语义源 lib/mcp/connection_health.dart，T4-2，纯语义面；
 * 定时器调度与传输探活执行面留平台侧 :app 桥——测试以显式 tick 驱动）。
 *
 * 状态机（单调、非任务态，纯连接质量信号）：
 * unknown → 首次探活成功 online；单次失败 degraded；连续 [maxConsecutiveFailures]
 * 次失败 offline；恢复成功即回 online（失败计数清零）。UI 据此点灯，不阻塞业务。
 */
enum class ConnectionState { UNKNOWN, ONLINE, DEGRADED, OFFLINE }

class ConnectionHealthState(
    /** 连续失败达到该值即判 offline（D16：2 次 ≈ 30s）。 */
    val maxConsecutiveFailures: Int = 2,
    /**
     * 忙时免判探针（心跳修复 A）：返回 true = 连接上有近期进度推进的在途流式
     * 请求（server 忙而非死）——探活超时不计入 offline 判据。null = 未接线
     * （维持旧行为）。
     */
    val isAlive: (() -> Boolean)? = null,
) {
    var state: ConnectionState = ConnectionState.UNKNOWN
        private set

    private var failures = 0
    private val listeners = mutableListOf<(ConnectionState) -> Unit>()

    /** 状态变更回调（UI 节点灯订阅对位）。同状态不重发。 */
    fun on(listener: (ConnectionState) -> Unit) {
        listeners.add(listener)
    }

    private fun emit(next: ConnectionState) {
        if (next == state) return
        state = next
        listeners.forEach { it(next) }
    }

    /** 探活成功：失败计数清零，回 online。 */
    fun tickSuccess() {
        failures = 0
        emit(ConnectionState.ONLINE)
    }

    /** 探活失败分级（修复 A+B）：连接级错误恒计数；超时仅在「无近期进度推进的
     * 在途请求」时计数——忙 = server 活着，跳过本次不判离线；空闲超时仍计数
     * （真不可达，保留 offline 判定能力）。 */
    fun tickSuccessTimedOut(busyExempt: Boolean) {
        if (busyExempt && (isAlive?.invoke() ?: false)) return
        failures++
        emit(if (failures >= maxConsecutiveFailures) ConnectionState.OFFLINE else ConnectionState.DEGRADED)
    }

    /** 停止心跳：失败计数清零（状态保留到下次成功/失败）。 */
    fun reset() {
        failures = 0
    }
}
