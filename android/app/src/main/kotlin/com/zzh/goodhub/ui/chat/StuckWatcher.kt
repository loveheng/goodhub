package com.zzh.goodhub.ui.chat

import android.os.Handler
import android.os.Looper

/**
 * D4 卡死判定（对位 lib/ui/components/stuck_watcher.dart，M3-T2，取值拍板
 * 2026-10-11）：双档——有 progress 通道按「最近 progress 帧」30s 计时；无通道
 * 工具按总时长 120s 兜底。疑似卡死只提示不自动中止（写操作半程悬挂，
 * architecture §10）；心跳帧（SSE comment）不作推进证据（D2 正交语义）。
 *
 * sampling 反向请求在途（宿主处理服务端请求中）顺延判定——工具等的是宿主
 * 自己的 LLM，宿主可知状态，30s 口径会误报（T1 评审问答结论，宿主侧感知
 * 即可无需协议变更）。
 */
class StuckWatcher(
    /** progress 通道无更新判卡死的等待窗口（D4：30s）。 */
    private val progressStallMs: Long = 30_000,
    /** 无通道工具的总时长兜底（D4：120s）。 */
    private val totalCapMs: Long = 120_000,
    /** 判定触发（每工具至多一次）。 */
    private val onStuck: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var stallRunnable: Runnable? = null
    private var totalRunnable: Runnable? = null
    private var hasProgressFrame = false
    private var stuck = false
    private var samplingInFlight = 0

    val isStuck: Boolean get() = stuck

    /** 工具 Started：双计时启动（progress 等待 30s + 总时长 120s）。 */
    fun start() {
        stop()
        stallRunnable = Runnable { onStallTick() }.also { handler.postDelayed(it, progressStallMs) }
        totalRunnable = Runnable { fireStuck() }.also { handler.postDelayed(it, totalCapMs) }
    }

    /** progress 帧到达：切「有通道」口径——每帧重置 30s 等待（总时长兜底不变）。 */
    fun onProgressFrame() {
        hasProgressFrame = true
        if (stuck) return
        stallRunnable?.let { handler.removeCallbacks(it) }
        stallRunnable = Runnable { onStallTick() }.also { handler.postDelayed(it, progressStallMs) }
    }

    private fun onStallTick() {
        if (stuck) return
        if (samplingInFlight > 0) {
            // sampling 在途：顺延一个窗口再判（宿主推理期间无 progress 属预期）
            stallRunnable?.let { handler.removeCallbacks(it) }
            stallRunnable = Runnable { onStallTick() }.also { handler.postDelayed(it, progressStallMs) }
            return
        }
        if (!hasProgressFrame) return // 无通道：交给 totalCap 兜底（D4 双档）
        fireStuck()
    }

    private fun fireStuck() {
        if (stuck) return
        if (samplingInFlight > 0) {
            // 总时长兜底同样顺延（sampling 等待期不算「无更新」）
            totalRunnable?.let { handler.removeCallbacks(it) }
            totalRunnable = Runnable { fireStuck() }.also { handler.postDelayed(it, progressStallMs) }
            return
        }
        stuck = true
        onStuck()
    }

    /** sampling 反向请求开始（宿主处理服务端请求的可知窗口入口）。 */
    fun samplingBegin() {
        samplingInFlight++
    }

    /** sampling 反向请求结束。 */
    fun samplingEnd() {
        if (samplingInFlight > 0) samplingInFlight--
    }

    /** 工具 Finished / Abort / 会话收尾：全停并复位（幂等）。 */
    fun stop() {
        stallRunnable?.let { handler.removeCallbacks(it) }
        stallRunnable = null
        totalRunnable?.let { handler.removeCallbacks(it) }
        totalRunnable = null
        hasProgressFrame = false
        stuck = false
        samplingInFlight = 0
    }
}
