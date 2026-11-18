package com.zzh.goodhub.ui.primitives

import android.os.Handler
import android.os.Looper

/**
 * 流式文本节拍缓冲（对位 lib/ui/components/stream_text_buffer.dart，stream-perf §3）。
 *
 * delta 入池按节拍（默认 40ms）批量刷出，运行中只保留一个定时器（后续 delta
 * 搭本次节拍车）。
 *
 * 铁律（stream-perf §3）：流结束 / Abort / 异常路径必须 [flush] 强制清空——
 * 会话快照与终态渲染都以缓冲内容为准，缓冲期内到达的尾帧不得丢失。
 */
class StreamTextBuffer(
    /** 刷盘节拍毫秒。 */
    private val intervalMs: Long = 40,
    /** 刷盘回调（装配期一次性设置）：参数 = 本次批量取走的文本（可能跨多个 delta 拼接）。 */
    var onFlush: ((String) -> Unit)? = null,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val pending = StringBuilder()
    private var timerScheduled = false
    private var disposed = false

    /** 待刷文本是否非空。 */
    val hasPending: Boolean get() = pending.isNotEmpty()

    /** delta 入池；运行中只保留一个节拍定时器（后续 delta 搭本次节拍车）。
     *  dispose 后为终态：静默丢弃（防 widget 销毁后再入池）。 */
    fun add(delta: String) {
        if (disposed || delta.isEmpty()) return
        pending.append(delta)
        if (!timerScheduled) {
            timerScheduled = true
            handler.postDelayed(::onTick, intervalMs)
        }
    }

    /** 取走并清空缓冲；无待刷返回 null。 */
    fun drain(): String? {
        if (pending.isEmpty()) return null
        val text = pending.toString()
        pending.clear()
        return text
    }

    /** 强制清空（流结束/中止/异常路径）：取消节拍定时器，残余文本立即刷出。
     *  幂等——无残余 / 已 dispose 时静默返回。 */
    fun flush() {
        if (disposed) return
        handler.removeCallbacks(::onTick)
        timerScheduled = false
        emit(drain())
    }

    /** 取消定时器并丢弃残余（widget 销毁用）：此后 add/flush 均为静默 no-op
     *  （终态语义，防 Run 的 finally 迟到的 flush 触发已销毁页面的重组）。 */
    fun dispose() {
        disposed = true
        handler.removeCallbacks(::onTick)
        timerScheduled = false
        pending.clear()
    }

    private fun onTick() {
        timerScheduled = false
        emit(drain())
    }

    private fun emit(text: String?) {
        if (text.isNullOrEmpty()) return
        onFlush?.invoke(text)
    }
}
