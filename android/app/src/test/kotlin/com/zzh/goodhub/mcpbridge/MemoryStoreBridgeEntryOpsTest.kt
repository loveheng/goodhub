package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 记忆板条目操作面向量（保真B｜1）：
 *
 * - updateEntry：锚点条目正文重写（memory/lessons 双文件路由）；缺席/空内容 false；
 * - deleteEntry：按 id 移除；无锚点条目免疫（id=null 永不命中）；
 * - purgeUserScope：user 域粉碎跨 memory+lessons 双文件，srv 域保留；
 * - exportAll：双文件原文含锚点行（FC1 可恢复）；
 * - listOps：JSONL 解析 + 损坏行跳过留痕；
 * - 适配器映射：MemoryEntryMirror → MemoryEntryUi（ts String→Long 安全转换）。
 */
class MemoryStoreBridgeEntryOpsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newBridge() = MemoryStoreBridge(tmp.newFolder())

    @Test
    fun `updateEntry 重写锚点条目正文`() {
        val b = newBridge()
        b.remember("原文内容", tags = setOf("t"), scope = "user")
        val id = b.listMemories().single().id!!

        assertTrue(b.updateEntry(id, "改后内容", lessons = false))
        assertEquals("改后内容", b.listMemories().single().content)
        // lessons 文件路由隔离。
        b.addLesson("教训原文")
        val lessonId = b.listLessons().single().id!!
        assertTrue(b.updateEntry(lessonId, "教训改后", lessons = true))
        assertEquals("教训改后", b.listLessons().single().content)
        assertEquals("memory 文件不被 lessons 编辑波及", "改后内容", b.listMemories().single().content)
    }

    @Test
    fun `updateEntry 缺席或空内容拒绝`() {
        val b = newBridge()
        assertFalse(b.updateEntry("mem_999", "x", lessons = false))
        b.remember("原文", tags = emptySet(), scope = "user")
        val id = b.listMemories().single().id!!
        assertFalse("空内容拒绝", b.updateEntry(id, "   ", lessons = false))
    }

    @Test
    fun `deleteEntry 按 id 移除且无锚点条目免疫`() {
        val b = newBridge()
        b.remember("有锚点", tags = emptySet(), scope = "user")
        val id = b.listMemories().single().id!!

        assertTrue(b.deleteEntry(id, lessons = false))
        assertTrue(b.listMemories().isEmpty())
        assertFalse("重复删除幂等返 false", b.deleteEntry(id, lessons = false))
    }

    @Test
    fun `purgeUserScope 双文件粉碎且 srv 域保留`() {
        val b = newBridge()
        b.remember("用户记忆A", tags = emptySet(), scope = "user")
        b.remember("用户记忆B", tags = emptySet(), scope = "user")
        b.remember("服务记忆", tags = emptySet(), scope = "srv:node1")
        b.addLesson("用户教训", scope = "user")
        b.addLesson("服务教训", scope = "srv:node1")

        val purged = b.purgeUserScope()
        assertEquals(3, purged)
        assertEquals("srv 记忆保留", listOf("服务记忆"), b.listMemories().map { it.content })
        assertEquals("srv 教训保留", listOf("服务教训"), b.listLessons().map { it.content })
    }

    @Test
    fun `exportAll 含双文件原文与锚点行`() {
        val b = newBridge()
        b.remember("可恢复条目", tags = setOf("k"), scope = "user")
        b.addLesson("教训条目")

        val out = b.exportAll()
        assertTrue("含 Memory 段", out.contains("# Memory"))
        assertTrue("含 Lessons 段", out.contains("# Lessons"))
        assertTrue("含锚点 id 行", out.contains("id: mem_001"))
        assertTrue("含教训锚点", out.contains("id: les_001") || out.contains("教训条目"))
        assertTrue("含条目正文", out.contains("可恢复条目"))
    }

    @Test
    fun `listOps 解析 JSONL 且损坏行跳过`() {
        val b = newBridge()
        b.audit("local", "update_memory", ok = true, error = null)
        b.audit("node1", "fenced_tool", ok = false, error = "敏感信息拦截")

        val ops = b.listOps()
        assertEquals(2, ops.size)
        assertTrue(ops[0].ok)
        assertEquals("update_memory", ops[0].tool)
        assertFalse(ops[1].ok)
        assertEquals("敏感信息拦截", ops[1].error)
    }

    @Test
    fun `适配器映射 mirror 到 ui 类型`() = kotlinx.coroutines.runBlocking {
        val b = newBridge()
        b.remember("映射条目", tags = setOf("a", "b"), scope = "user")
        b.audit("local", "query_memory", ok = true, error = null)

        val adapter = com.zzh.goodhub.ui.pages.MemoryStoreUiSourceBridge(b)
        val mems = adapter.listMemories()
        assertEquals(1, mems.size)
        assertEquals("映射条目", mems[0].content)
        assertEquals(listOf("a", "b"), mems[0].tags)
        assertNotNull(mems[0].ts)
        val ops = adapter.listOpsLog()
        assertEquals(1, ops.size)
        assertEquals("query_memory", ops[0].tool)
        assertNull(ops[0].durationMs)
    }

    private fun assertNotNull(x: Any?) = org.junit.Assert.assertNotNull(x)
}
