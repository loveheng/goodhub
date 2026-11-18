package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/** P3｜2 记忆沙盒宿主服务向量候选（源 = memory_store.dart 实测行为锚定；待人工过目固化）。 */
class MemoryStoreBridgeVectorTest {

    private fun newDir() = File(System.getProperty("java.io.tmpdir"), "mem-${System.nanoTime()}").apply { mkdirs() }

    private fun throwsIAE(block: () -> Unit): IllegalArgumentException {
        val e = runCatching(block).exceptionOrNull()
            ?: throw AssertionError("expected IllegalArgumentException, no throw")
        return e as? IllegalArgumentException
            ?: throw AssertionError("expected IllegalArgumentException but was $e")
    }

    @Test
    fun rememberRoundtripWithAnchor() {
        val dir = newDir()
        val s = MemoryStoreBridge(dir = dir)
        val e = s.remember("用户偏好深色", tags = setOf("pref"), scope = "user")
        assertEquals("mem_001", e.id) // id 单调分配三位零填充
        // FC1 锚点行落盘：<!-- id: mem_001, scope: user, tags: [pref], ts: ... -->
        val raw = File(dir, "memory.md").readText()
        assertTrue(raw.contains("<!-- id: mem_001, scope: user, tags: [pref], ts: ")
            && raw.contains("用户偏好深色"))
        assertEquals(1, s.listMemories().size)
    }

    @Test
    fun rememberRejectsEmptyAndBadScope() {
        val s = MemoryStoreBridge(dir = newDir())
        assertTrue(throwsIAE { s.remember("   ", tags = emptySet(), scope = "user") }.message!!.contains("内容不能为空"))
        assertTrue(throwsIAE { s.remember("c", tags = emptySet(), scope = "bad") }.message!!.contains("scope 必须为"))
    }

    @Test
    fun userHandwrittenEntriesTolerated() {
        val dir = newDir()
        File(dir, "memory.md").writeText(
            "手写内容无锚点\n\n<!-- id: mem_001, scope: user, tags: [], ts: 100 -->\n锚点条目\n"
        )
        val entries = MemoryStoreBridge.readEntries(File(dir, "memory.md"))
        assertEquals(2, entries.size)
        assertNull(entries[0].id) // 无锚点前置内容归 id=null（用户手写容错）
        assertEquals("user", entries[0].scope) // 无 scope 段旧锚点缺省 user
        assertEquals("锚点条目", entries[1].content)
    }

    @Test
    fun nextIdMonotonicAcrossFiles() {
        val dir = newDir()
        File(dir, "memory.md").writeText("<!-- id: mem_005, scope: user, tags: [], ts: 1 -->\n旧条目\n")
        val entries = MemoryStoreBridge.readEntries(File(dir, "memory.md"))
        assertEquals("mem_006", MemoryStoreBridge.nextId(entries))
    }

    @Test
    fun purgeServerScopeKeepsUserEntries() {
        val dir = newDir()
        val s = MemoryStoreBridge(dir = dir)
        s.remember("用户级", tags = emptySet(), scope = "user")
        s.addLesson("服务教训", tags = emptySet(), scope = "srv:goodshare")
        val purged = s.purgeServerScope("goodshare")
        assertEquals(1, purged)
        assertEquals(1, s.listMemories().size)
        assertEquals("user", s.listMemories()[0].scope) // user 级不误清
        assertEquals(0, s.listLessons().size)
    }

    @Test
    fun auditWritesJsonl() {
        val dir = newDir()
        val s = MemoryStoreBridge(dir = dir)
        s.audit("local", "update_memory", ok = true, error = null)
        s.audit("local", "query_memory", ok = false, error = "boom")
        val lines = File(dir, "ops.log").readLines().filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("\"tool\":\"update_memory\""))
        assertTrue(lines[1].contains("\"ok\":false"))
        assertTrue(lines[1].contains("\"error\":\"boom\""))
    }
}
