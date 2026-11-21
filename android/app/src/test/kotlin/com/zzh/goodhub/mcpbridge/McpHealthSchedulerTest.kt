package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.ConnectionHealthState
import goodhub.core.mcp.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

/**
 * 心跳调度器回归向量（健康调度批）：周期 tick 在触发器线程上 submit 自等曾
 * 死锁——单线程调度器被周期任务占住，探活任务永远排不上 → 恒超时判失败 →
 * 健康端点两次周期后误判 OFFLINE。触发器/探活池分离后周期心跳必须持续在线。
 */
class McpHealthSchedulerTest {

    @Test
    fun `周期心跳不被自等探活死锁拖垮`() {
        val state = ConnectionHealthState()
        var pings = 0
        val sched = McpHealthScheduler(
            ping = { pings++ },
            state = state,
            interval = Duration.ofMillis(20),
            probeTimeout = Duration.ofMillis(300),
        )
        sched.start()
        // 旧实现时间线：周期 tick 各阻塞 300ms 超时 → ~320ms DEGRADED、~640ms OFFLINE。
        Thread.sleep(1200)
        try {
            assertEquals(ConnectionState.ONLINE, state.state)
            assertTrue("周期探活应持续执行，实际 $pings 次", pings >= 3)
        } finally {
            sched.shutdown()
        }
    }
}
