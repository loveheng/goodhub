package com.zzh.goodhub.chat

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.GateDecision
import goodhub.core.tool.GateDelegate
import goodhub.core.tool.MemoryEntryMirror
import goodhub.core.tool.MemoryStoreMirror
import goodhub.core.tool.ToolPendingConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 架构债 #29 Guarded 层补线向量（收敛条件①：L2 裁决先于执行 + 确认卡触发链）：
 *
 * - 链序：Gateway 在 MemoryTool 外侧（裁决先于执行）——L2 拒绝时执行环零触达
 *   （观测面 = store.remember 落库记录）；
 * - 裁决源：update_memory=readOnlyHint:false → L2 确认卡 / query_memory=
 *   readOnlyHint:true → L1 静默（Dart memory_tool_executor 口径镜像）；
 * - argumentsJson 全量透传（禁再截断 "{}"——update_memory 无参即拒）；
 * - delegate 拒绝 → user_rejected 包装 isError=false（拒绝≠系统错误，不计熔断）；
 * - 会话豁免（C7）：rememberSession 后同名工具静默放行不再弹卡。
 */
class ChatGateChainVectorTest {

    /** 观测面 = 执行环末端（MemoryToolExecutor → store.remember）。 */
    private class FakeStore(val log: MutableList<String>) : MemoryStoreMirror {
        var lastContent: String? = null
        override fun remember(content: String, tags: Set<String>, scope: String): MemoryEntryMirror {
            log.add("execute:update_memory")
            lastContent = content
            return MemoryEntryMirror(id = "mem_001", scope = scope, tags = tags.toList(), content = content)
        }
        override fun listMemories(): List<MemoryEntryMirror> {
            log.add("execute:query_memory")
            return emptyList()
        }
        override fun audit(server: String, tool: String, ok: Boolean, error: String?) {}
    }

    /** 裁决记录委托：先登记「卡面触达」再回填裁决（与执行序对照）。 */
    private class RecordingDelegate(
        val log: MutableList<String>,
        private val decision: GateDecision,
    ) : GateDelegate {
        override fun confirm(pending: ToolPendingConfirmation): GateDecision {
            log.add("confirm:${pending.toolName}")
            return decision
        }
    }

    @Test
    fun l2裁决先于执行_拒绝时执行环零触达() {
        val log = mutableListOf<String>()
        val store = FakeStore(log)
        val delegate = RecordingDelegate(log, GateDecision(approved = false, reason = "用户拒绝"))
        val gw = ChatRunExecutorFactory.buildGuardedChain(delegate, store, null)
        val r = gw.execute(AssembledToolCall("c1", "update_memory", """{"content":"用户偏好深色主题"}"""))
        assertEquals(listOf("confirm:update_memory"), log)
        assertFalse(r.isError)
        assertTrue(r.content.contains("user_rejected"))
        assertTrue(r.content.contains("用户拒绝"))
    }

    @Test
    fun l2批准后执行环触达且argumentsJson全量透传() {
        val log = mutableListOf<String>()
        val store = FakeStore(log)
        val delegate = RecordingDelegate(log, GateDecision(approved = true, rememberSession = false))
        val gw = ChatRunExecutorFactory.buildGuardedChain(delegate, store, null)
        val r = gw.execute(AssembledToolCall("c2", "update_memory", """{"content":"用户偏好深色主题","scope":"user"}"""))
        assertEquals(listOf("confirm:update_memory", "execute:update_memory"), log)
        assertFalse(r.isError)
        assertEquals("用户偏好深色主题", store.lastContent)
    }

    @Test
    fun l1只读静默放行不弹卡() {
        val log = mutableListOf<String>()
        val store = FakeStore(log)
        val gw = ChatRunExecutorFactory.buildGuardedChain(null, store, null)
        val r = gw.execute(AssembledToolCall("c3", "query_memory", """{"q":"偏好"}"""))
        assertEquals(listOf("execute:query_memory"), log)
        assertFalse(r.isError)
    }

    @Test
    fun 会话豁免remember后同名l2静默放行() {
        val log = mutableListOf<String>()
        val store = FakeStore(log)
        val delegate = RecordingDelegate(log, GateDecision(approved = true, rememberSession = true))
        val gw = ChatRunExecutorFactory.buildGuardedChain(delegate, store, null)
        gw.execute(AssembledToolCall("c4", "update_memory", """{"content":"第一次"}"""))
        assertEquals(listOf("confirm:update_memory", "execute:update_memory"), log)
        val r2 = gw.execute(AssembledToolCall("c5", "update_memory", """{"content":"第二次"}"""))
        // 第二次调用不再弹卡（豁免生效），执行环照常触达。
        assertEquals(listOf("confirm:update_memory", "execute:update_memory", "execute:update_memory"), log)
        assertFalse(r2.isError)
        assertEquals("第二次", store.lastContent)
    }

    @Test
    fun headless无delegate恒拒绝failClosed() {
        val log = mutableListOf<String>()
        val store = FakeStore(log)
        val gw = ChatRunExecutorFactory.buildGuardedChain(null, store, null)
        val r = gw.execute(AssembledToolCall("c6", "update_memory", """{"content":"x"}"""))
        assertTrue(log.none { it.startsWith("execute") })
        assertFalse(r.isError)
        assertTrue(r.content.contains("user_rejected"))
    }

    @Test
    fun 未挂载服务的前缀工具经兜底显式拒绝() {
        val log = mutableListOf<String>()
        val store = FakeStore(log)
        val gw = ChatRunExecutorFactory.buildGuardedChain(null, store, null)
        val r = gw.execute(AssembledToolCall("c7", "srv1__write_item", "{}"))
        assertTrue(log.none { it.startsWith("execute") })
        assertTrue(r.isError) // 兜底拒绝 = 系统错误话术（可自纠），非 user_rejected
        assertTrue(r.content.contains("服务 srv1 未挂载"))
    }
}
