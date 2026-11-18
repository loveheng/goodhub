package com.zzh.goodhub.mcpbridge

/**
 * 端侧历史策略族（HistoryPolicy，策略模式）Kotlin 对位（语义源
 * lib/llm/on_device_history_policy.dart，契约逐位镜像；native-migration P3
 * 剩余面之「HistoryPolicySelection 裁剪链随端侧 prompt builder 接线」增量件）。
 *
 * **两侧通用、每侧默认不同**：云端/混合装配默认 ① 滑窗（行为零变化）；端侧
 * 经异步入口可切任意策略，端侧默认 ⓪ 真裸（用户拍板 2026-11-03）。
 *
 * 契约（Dart 同源）：
 * - 输入 turns 为时序轮次（不含 system，system 合并与清洗归构造器）；
 * - 返回值为输入的子序列（保序、不改写内容——③ 的摘要轮除外）；
 * - 末轮（当前提问）不可丢，除非它单独就超预算（此时与 ① 对齐）；
 * - 实现无副作用（③ 的摘要推理除外，其结果只进本轮 prompt）。
 */

/** 历史轮次中立元组（role ∈ user|assistant；system 由构造器单独承载）。 */
data class HistoryTurn(val role: String, val content: String)

/** 摘要器注入面（③ 实验位专用）：输入被驱逐轮次，输出摘要文本。 */
typealias HistorySummarizer = (List<HistoryTurn>) -> String

/** 端侧历史策略接口：在字符预算内挑选保留的历史轮次。 */
interface OnDeviceHistoryPolicy {
    /** true = 本策略要求连 system 指令一起丢（真裸 prompt）。 */
    val dropsSystem: Boolean get() = false

    fun select(turns: List<HistoryTurn>, budget: Int): List<HistoryTurn>
}

/** ① 算法单源：滑窗丢最老的纯函数（同步入口与策略共用，禁双源漂移）。 */
fun dropOldestWithinBudget(turns: List<HistoryTurn>, budget: Int): List<HistoryTurn> {
    var start = 0
    var total = turns.fold(0) { sum, t -> sum + t.content.length }
    while (start < turns.size - 1 && total > budget) {
        total -= turns[start].content.length
        start++
    }
    return turns.subList(start, turns.size).toList()
}

/** ① 滑窗丢最老（存量默认策略）＝原内联裁剪逻辑的原样封装。 */
class DropOldestHistoryPolicy : OnDeviceHistoryPolicy {
    override fun select(turns: List<HistoryTurn>, budget: Int): List<HistoryTurn> =
        dropOldestWithinBudget(turns, budget)
}

/** ⓪ 裸 prompt（对照实验策略）：历史全丢、system 也丢，只保留末轮。 */
class BarePromptHistoryPolicy : OnDeviceHistoryPolicy {
    override val dropsSystem: Boolean get() = true

    override fun select(turns: List<HistoryTurn>, budget: Int): List<HistoryTurn> =
        if (turns.isEmpty()) emptyList() else listOf(turns.last())
}

/** ② 锚点+近窗：永久保留首轮（任务锚点）+ 从最新往前的近窗，共享预算。 */
class AnchorAndRecentHistoryPolicy : OnDeviceHistoryPolicy {
    /** 锚点预算配额占比（默认 0.3）。 */
    companion object {
        const val ANCHOR_SHARE_RATIO = 0.3
    }

    override fun select(turns: List<HistoryTurn>, budget: Int): List<HistoryTurn> {
        if (turns.size <= 1) return turns
        val anchor = turns.first()
        if (anchor.role != "user") return dropOldestWithinBudget(turns, budget)
        val anchorBudget = (budget * ANCHOR_SHARE_RATIO).toInt()
        if (anchor.content.length > anchorBudget) {
            return dropOldestWithinBudget(turns, budget)
        }
        var remaining = budget - anchor.content.length
        val recent = mutableListOf<HistoryTurn>()
        for (t in turns.asReversed()) {
            if (t === anchor) break
            if (t.content.length > remaining) break
            recent.add(0, t)
            remaining -= t.content.length
        }
        if (recent.isEmpty() || recent.last() !== turns.last()) {
            // 末轮收不进近窗 → 近窗为空/残缺，回退 ①（至少保末轮的存量语义）。
            return dropOldestWithinBudget(turns, budget)
        }
        return listOf(anchor) + recent
    }
}

/** ③ 滚动摘要（实验位，默认关）：被驱逐轮次压成一条摘要轮回注。 */
class RollingSummaryHistoryPolicy(
    /** 摘要器（消费方注入端侧能力原语）。 */
    private val summarize: HistorySummarizer,
    /** 降级策略（默认 ① 滑窗）。 */
    private val fallback: OnDeviceHistoryPolicy = DropOldestHistoryPolicy(),
) : OnDeviceHistoryPolicy {

    companion object {
        /** 近窗预算占比（默认 0.6：摘要轮 ≤ 0.25 + 交替余量）。 */
        const val RECENT_SHARE_RATIO = 0.6

        /** 摘要文本配额占比（超长截断）。 */
        const val SUMMARY_SHARE_RATIO = 0.25
    }

    override fun select(turns: List<HistoryTurn>, budget: Int): List<HistoryTurn> {
        val total = turns.fold(0) { sum, t -> sum + t.content.length }
        if (total <= budget) return turns
        // 近窗：从最新往前收至 RECENT_SHARE_RATIO × 预算（必含末轮，收不进 → 回退）。
        val recentBudget = (budget * RECENT_SHARE_RATIO).toInt()
        var remaining = recentBudget
        val recent = mutableListOf<HistoryTurn>()
        var evictedEnd = turns.size
        for (i in turns.indices.reversed()) {
            val t = turns[i]
            if (t.content.length > remaining) break
            recent.add(0, t)
            remaining -= t.content.length
            evictedEnd = i
        }
        if (recent.isEmpty() || recent.last() !== turns.last()) {
            return fallback.select(turns, budget)
        }
        val evicted = turns.subList(0, evictedEnd).toList()
        if (evicted.isEmpty()) return turns
        // 摘要（失败 → 回退 ①；[DEGRADE] 语义归调用方日志，策略本体保持纯逻辑）。
        val summary = try {
            summarize(evicted).trim()
        } catch (e: Exception) {
            return fallback.select(turns, budget)
        }
        if (summary.isEmpty()) return fallback.select(turns, budget)
        val summaryCap = (budget * SUMMARY_SHARE_RATIO).toInt()
        val capped = if (summary.length > summaryCap) {
            summary.substring(0, summaryCap) + '…'
        } else {
            summary
        }
        // 交替性：摘要(user) 之后须 assistant 开头——丢近窗引导 user 轮（末轮不丢）。
        while (recent.size > 1 && recent.first().role != "assistant") {
            recent.removeAt(0)
        }
        if (recent.first().role != "assistant") {
            return fallback.select(turns, budget)
        }
        return listOf(HistoryTurn("user", "$K_HISTORY_SUMMARY_TAG$capped")) + recent
    }
}

/** 摘要轮标记前缀（模型可见的段界提示；非 ChatML 控制 token，不触发清洗）。 */
const val K_HISTORY_SUMMARY_TAG = "【历史摘要】"
