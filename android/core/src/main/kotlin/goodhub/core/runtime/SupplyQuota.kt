package goodhub.core.runtime

/**
 * 端侧算力调用方配额（Dart `supply_quota.dart` + `mcp/sampling.dart` 配额池
 * 语义镜像，P1 收尾批抽纯；task-capability W5）。
 *
 * **配额记账事务语义（K22）**：
 * - **并发**：进入执行槽占用（acquire），退出时**无论成败或切云一律释放**
 *   （release 恒达——try/finally 收口；幂等防御：下溢钳零）；
 * - **频次**：仅在实际占用算力并**开始产出**时计入（countOutput——受理段
 *   失败不计；宿主资源问题导致的被动切云不扣调用方配额）；
 * - **身份维度**：callerKey = 调用方身份键（缺省共享池 host-export）。
 */

/** 反向请求配额池（Dart `SamplingQuota` 镜像：默认池 20 次/60min + 分池档位白名单）。 */
class SamplingQuota(
    /** 默认池上限（未登记 pool / 无 pool 的请求共用）。 */
    val maxPerWindow: Int = 20,
    /** 窗口（毫秒）。 */
    val windowMs: Long = 60 * 60 * 1000L,
    /** 分池档位覆盖表：pool 名 → 窗口次数上限。仅表内档位参与分池（白名单）。 */
    val caps: Map<String, Int> = mapOf("instant" to 60),
) {
    private val hits = mutableMapOf<String, MutableList<Long>>()

    /**
     * 扣减一次配额：允许返回 null；拒绝返回建议重试等待时长（毫秒）。
     * [pool] = server 声明的档位；未登记/空 = 默认池。白名单判定单点完成。
     */
    fun tryConsume(serverKey: String, nowMs: Long, pool: String? = null): Long? {
        val pooled = !pool.isNullOrEmpty() && caps.containsKey(pool)
        val key = if (pooled) "$serverKey:$pool" else serverKey
        val cap = if (pooled) caps[pool]!! else maxPerWindow
        val list = hits.getOrPut(key) { mutableListOf() }
        list.removeAll { nowMs - it > windowMs }
        if (list.size >= cap) {
            val retry = windowMs - (nowMs - list.first())
            return if (retry < 0) 0L else retry
        }
        list.add(nowMs)
        return null
    }

    /**
     * 只读预检（W5 调用方配额）：同一窗口/容量判定，但**不消耗额度**——消耗归
     * tryConsume（预检+消耗分离，双消耗即重复扣）。
     */
    fun peek(serverKey: String, nowMs: Long, pool: String? = null): Long? {
        val pooled = !pool.isNullOrEmpty() && caps.containsKey(pool)
        val key = if (pooled) "$serverKey:$pool" else serverKey
        val cap = if (pooled) caps[pool]!! else maxPerWindow
        val list = hits[key] ?: return null
        val live = list.filter { nowMs - it <= windowMs }
        if (live.size >= cap) {
            val retry = windowMs - (nowMs - live.first())
            return if (retry < 0) 0L else retry
        }
        return null
    }

    /** 命中记录快照（epoch 毫秒；超窗条目就地清出，防快照无限增长）。 */
    fun snapshotHits(nowMs: Long): Map<String, List<Long>> =
        hits.mapValues { (_, v) ->
            v.filter { nowMs - it <= windowMs }.toList()
        }

    /** 恢复落盘的命中记录（进程重启语义；超窗条目由 tryConsume 惰性清除）。 */
    fun restoreHits(restored: Map<String, List<Long>>) {
        hits.clear()
        for ((k, v) in restored) hits[k] = v.toMutableList()
    }
}

/** 调用方配额（频次 + 并发，事务语义收口）。 */
class SupplyQuota(
    val frequency: SamplingQuota = SamplingQuota(),
    /** 并发上限（执行槽占用维度；导出面单执行槽语义下 2 = 主路径 + 1 导出）。 */
    val maxConcurrent: Int = 2,
    /** 调用方身份键（缺省共享池；gateway per-caller 精细化接线为跟进项）。 */
    val callerKey: String = "host-export",
) {
    private var concurrent = 0

    /** 当前并发占用数（观测面）。 */
    val currentConcurrent: Int get() = concurrent

    /** 并发占用：进入执行槽。满员返回 false（拒绝），否则占用 +1。调用方**必须**配对 release。 */
    fun acquire(): Boolean {
        if (concurrent >= maxConcurrent) return false
        concurrent++
        return true
    }

    /** 释放执行槽占用（幂等防御：下溢钳零）。 */
    fun release() {
        if (concurrent > 0) concurrent--
    }

    /**
     * 频次计入：**仅在实际占用算力并开始产出时**调用（受理段失败不计）。
     * 返回建议重试等待时长（null = 计入成功）。
     */
    fun countOutput(nowMs: Long): Long? = frequency.tryConsume(callerKey, nowMs)

    /** 频次超限预检（产出前判定：只读不消耗——消耗归 countOutput）。 */
    fun checkFrequency(nowMs: Long): Long? = frequency.peek(callerKey, nowMs)
}
