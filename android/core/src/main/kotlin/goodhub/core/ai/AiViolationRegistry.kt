package goodhub.core.ai

/**
 * per-caller 违规计数冻结面（批四：AppCapabilityRegistry 全量档案的最小闭环切片）。
 *
 * 语义（AiCompleteCore UNAUTHORIZED 冻结文案「连续内容违规」反推的最小闭环，
 * Dart 归档无独立语义源文件——以受理链可实证的失败码为判据）：
 * - 连续违规计数：调用方触发 [AiWire.FAIL_BUDGET_EXCEEDED]（超预算线，调用方
 *   侧违规）计一次；成功调用重置（「连续」= 中间无成功）；
 * - 阈值冻结：连续 [threshold] 次即冻结（revoked），此后受理链 ⓪ gate 恒
 *   UNAUTHORIZED——解冻走宿主设置面（不在本件职责内）；
 * - 线程安全：ai/complete 双路（Binder/HTTP）并发受理。
 *
 * 冻结状态为进程内存态（与配额同口径——解冻/重启走宿主治理面）。
 */
class AiViolationRegistry(
    /** 连续违规冻结阈值（缺省 3 次）。 */
    private val threshold: Int = DEFAULT_THRESHOLD,
    /** 冻结集合变更挂位（批五：解冻面同源——装配面持久化到设置页共享键；null = 内存态）。 */
    private val onFrozenChanged: ((Set<String>) -> Unit)? = null,
    /** 启动恢复初始冻结集（持久化集合灌入——冻结重启不清，Dart 治理面语义）。 */
    initialFrozen: Set<String> = emptySet(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val counts = mutableMapOf<String, Int>()
    private val revoked = initialFrozen.toMutableSet()

    /** 记一次违规：连续计数 +1，达阈值即冻结。 */
    fun noteViolation(callerKey: String) {
        synchronized(this) {
            if (callerKey in revoked) return
            val n = (counts[callerKey] ?: 0) + 1
            counts[callerKey] = n
            if (n >= threshold) {
                revoked.add(callerKey)
                onFrozenChanged?.invoke(revoked.toSet())
            }
        }
    }

    /** 成功调用：连续违规计数清零（「连续」= 中间无成功）。 */
    fun reset(callerKey: String) {
        synchronized(this) { counts.remove(callerKey) }
    }

    /** 解冻（批五：唯一恢复出口=设置页治理面板）——清冻结 + 计数归零。 */
    fun unfreeze(callerKey: String) {
        synchronized(this) {
            revoked.remove(callerKey)
            counts.remove(callerKey)
            onFrozenChanged?.invoke(revoked.toSet())
        }
    }

    /** 冻结集合快照（设置页治理面板渲染面）。 */
    fun frozenCallers(): Set<String> = synchronized(this) { revoked.toSet() }

    /** 是否已冻结（冻结后受理链 ⓪ gate 恒 UNAUTHORIZED）。 */
    fun isRevoked(callerKey: String): Boolean = synchronized(this) { callerKey in revoked }

    /** 当前连续违规计数（观测面）。 */
    fun violationCount(callerKey: String): Int = synchronized(this) { counts[callerKey] ?: 0 }

    companion object {
        const val DEFAULT_THRESHOLD = 3
    }
}
