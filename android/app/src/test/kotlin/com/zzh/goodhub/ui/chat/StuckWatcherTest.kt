package com.zzh.goodhub.ui.chat

import android.os.Looper
import org.robolectric.RobolectricTestRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

/**
 * D4 双档卡死判定单测（Robolectric 主线程时钟驱动）：
 * - 无 progress 通道：30s stall tick 不判（交给 totalCap 兜底），120s 兜底触发
 * - 有 progress 通道：最近帧 30s 无更新即判
 * - sampling 反向在途：双档均顺延一个窗口，end 后恢复判定
 * - 判定每工具至多一次；stop 全停复位幂等
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StuckWatcherTest {

    private fun idleFor(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun 无通道工具_30s不判_120s总时长兜底触发() {
        var fired = 0
        val w = StuckWatcher(onStuck = { fired++ })
        w.start()
        idleFor(30_000)
        assertEquals(0, fired) // 无通道：stall tick 不判
        assertFalse(w.isStuck)
        idleFor(90_000) // 累计 120s
        assertEquals(1, fired)
        assertTrue(w.isStuck)
    }

    @Test
    fun 有通道_最近progress帧30s无更新即判() {
        var fired = 0
        val w = StuckWatcher(onStuck = { fired++ })
        w.start()
        w.onProgressFrame() // 切「有通道」口径
        idleFor(30_000)
        assertEquals(1, fired)
        assertTrue(w.isStuck)
    }

    @Test
    fun progress每帧重置30s等待_未超窗不判() {
        var fired = 0
        val w = StuckWatcher(onStuck = { fired++ })
        w.start()
        repeat(3) {
            w.onProgressFrame()
            idleFor(29_000)
        }
        assertEquals(0, fired) // 每帧重置等待，从未满 30s
        idleFor(2_000)
        assertEquals(1, fired) // 距末帧 30s → 判
    }

    @Test
    fun sampling在途双档顺延_end后恢复判定() {
        var fired = 0
        val w = StuckWatcher(onStuck = { fired++ })
        w.start()
        w.onProgressFrame()
        w.samplingBegin()
        idleFor(30_000)
        assertEquals(0, fired) // 在途顺延
        w.samplingEnd()
        idleFor(30_000)
        assertEquals(1, fired) // 顺延窗口到点恢复判定
    }

    @Test
    fun 判定每工具至多一次_stop全停复位幂等() {
        var fired = 0
        val w = StuckWatcher(onStuck = { fired++ })
        w.start()
        w.onProgressFrame()
        idleFor(30_000)
        assertEquals(1, fired)
        idleFor(120_000)
        assertEquals(1, fired) // stuck 后不重判（totalCap 亦不再触发）
        w.stop()
        assertFalse(w.isStuck)
        w.stop() // 幂等
        idleFor(120_000)
        assertEquals(1, fired) // 全停后不再触发
    }

    @Test
    fun start自带stop_换工具重计时() {
        var fired = 0
        val w = StuckWatcher(onStuck = { fired++ })
        w.start()
        w.onProgressFrame()
        idleFor(20_000)
        w.start() // 新工具：全停重计（hasProgressFrame 一并复位）
        w.onProgressFrame()
        idleFor(20_000)
        assertEquals(0, fired) // 重计后未满 30s
        idleFor(10_000)
        assertEquals(1, fired)
    }
}
