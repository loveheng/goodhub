package com.zzh.goodhub.ui.shell

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 壳导航总线状态机向量（debug-bridge 全端口适配批）：
 *
 * - push/pop/resetToHome 状态机：空栈 pop=false 不冒充成功、叠栈、清栈；
 * - onStackChange 回调：栈变更必触发且携带全量栈快照；空栈 resetToHome 不触发；
 * - 监听器异常隔离：回调抛错不炸导航操作（[DEGRADE] 隔离），后续仍可驱动；
 * - object 单例状态测试间清理（栈 + 回调双清）。
 */
class ShellNavBusTest {

    @Before
    fun resetBus() {
        ShellNavBus.resetToHome()
        ShellNavBus.onStackChange = null
    }

    @After
    fun tearDown() {
        resetBus()
    }

    // ---------- 状态机 ----------

    @Test
    fun 初始态_空栈主页() {
        assertTrue(ShellNavBus.stack.value.isEmpty())
        assertNull(ShellNavBus.top)
    }

    @Test
    fun push_单页入栈_top指向新页() {
        ShellNavBus.push(ShellPage.SETTINGS)
        assertEquals(listOf(ShellPage.SETTINGS), ShellNavBus.stack.value)
        assertEquals(ShellPage.SETTINGS, ShellNavBus.top)
    }

    @Test
    fun push_连续叠栈_后进为顶() {
        ShellNavBus.push(ShellPage.SETTINGS)
        ShellNavBus.push(ShellPage.RESOURCE_CENTER)
        assertEquals(listOf(ShellPage.SETTINGS, ShellPage.RESOURCE_CENTER), ShellNavBus.stack.value)
        assertEquals(ShellPage.RESOURCE_CENTER, ShellNavBus.top)
    }

    @Test
    fun pop_空栈回false_不冒充成功() {
        assertFalse(ShellNavBus.pop())
        assertTrue(ShellNavBus.stack.value.isEmpty())
    }

    @Test
    fun pop_有栈弹出true_top回退() {
        ShellNavBus.push(ShellPage.SETTINGS)
        ShellNavBus.push(ShellPage.MEMORY_BOARD)
        assertTrue(ShellNavBus.pop())
        assertEquals(listOf(ShellPage.SETTINGS), ShellNavBus.stack.value)
        assertEquals(ShellPage.SETTINGS, ShellNavBus.top)
        assertTrue(ShellNavBus.pop())
        assertTrue(ShellNavBus.stack.value.isEmpty())
        assertNull(ShellNavBus.top)
    }

    @Test
    fun resetToHome_多页一次清空() {
        ShellNavBus.push(ShellPage.SETTINGS)
        ShellNavBus.push(ShellPage.UPDATE)
        ShellNavBus.resetToHome()
        assertTrue(ShellNavBus.stack.value.isEmpty())
        assertNull(ShellNavBus.top)
    }

    // ---------- onStackChange 回调 ----------

    @Test
    fun push与pop必触发回调_携带全量栈快照() {
        val snapshots = mutableListOf<List<ShellPage>>()
        ShellNavBus.onStackChange = { snapshots.add(it.toList()) }
        ShellNavBus.push(ShellPage.SETTINGS)
        ShellNavBus.push(ShellPage.TASK_LEDGER)
        ShellNavBus.pop()
        assertEquals(
            listOf(
                listOf(ShellPage.SETTINGS),
                listOf(ShellPage.SETTINGS, ShellPage.TASK_LEDGER),
                listOf(ShellPage.SETTINGS),
            ),
            snapshots,
        )
    }

    @Test
    fun 空栈resetToHome不触发回调_栈变才通知() {
        var calls = 0
        ShellNavBus.onStackChange = { calls++ }
        ShellNavBus.resetToHome()
        assertEquals(0, calls)
    }

    @Test
    fun 回调抛异常_导航操作不炸且后续仍可驱动() {
        ShellNavBus.onStackChange = { error("listener boom") }
        ShellNavBus.push(ShellPage.SETTINGS)
        assertEquals(listOf(ShellPage.SETTINGS), ShellNavBus.stack.value)
        ShellNavBus.pop()
        assertTrue(ShellNavBus.stack.value.isEmpty())
    }
}
