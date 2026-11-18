package goodhub.core.tool

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2｜3c 记忆读写工具向量候选（源 = memory_tool_executor.dart 实测行为锚定；待人工过目固化）。 */
class MemoryToolExecutorVectorTest {

    private class FakeStore : MemoryStoreMirror {
        val entries = mutableListOf<MemoryEntryMirror>()
        val audits = mutableListOf<String>()
        override fun remember(content: String, tags: Set<String>, scope: String): MemoryEntryMirror {
            if (scope != "user" && !scope.startsWith("srv:")) {
                throw IllegalArgumentException("scope 形态错误")
            }
            val e = MemoryEntryMirror(id = "m1", scope = scope, tags = tags.toList(), ts = "2026-11-18", content = content)
            entries.add(e)
            return e
        }
        override fun listMemories(): List<MemoryEntryMirror> = entries.toList()
        override fun audit(server: String, tool: String, ok: Boolean, error: String?) {
            audits.add("$server/$tool/$ok/$error")
        }
    }

    private val inner = ToolExecutor { ToolExecutionResult(content = "inner", isError = false) }

    private fun ex(store: FakeStore = FakeStore()) = MemoryToolExecutor(inner, store).also { }

    @Test
    fun updateReturnsLatestSnapshot() {
        val store = FakeStore()
        val r = ex(store).execute(AssembledToolCall("id", "update_memory", """{"content":"用户偏好深色","tags":["pref"],"scope":"user"}"""))
        assertTrue(!r.isError)
        // §7.3 写后必回最新快照：全字段 JSON（非成功文案）
        assertTrue(r.content.contains("""{"status":"ok","entry":{"""))
        assertTrue(r.content.contains("用户偏好深色"))
        assertEquals(1, store.entries.size)
    }

    @Test
    fun updateMissingContentIsError() {
        val r = ex(FakeStore()).execute(AssembledToolCall("id", "update_memory", """{"scope":"user"}"""))
        assertTrue(r.isError)
        assertTrue(r.content.contains("缺少非空 content"))
    }

    @Test
    fun updateBadScopeHintsModel() {
        val r = ex(FakeStore()).execute(AssembledToolCall("id", "update_memory", """{"content":"c","scope":"bad"}"""))
        assertTrue(r.isError)
        assertTrue(r.content.contains("scope 须为 user 或 srv:服务名")) // §7.4 hint 可自纠
    }

    @Test
    fun queryFiltersByKeywordAndScope() {
        val store = FakeStore()
        ex(store).execute(AssembledToolCall("id", "update_memory", """{"content":"用户偏好深色","scope":"user"}"""))
        ex(store).execute(AssembledToolCall("id", "update_memory", """{"content":"srv 教训","scope":"srv:goodshare"}"""))
        val r = ex(store).execute(AssembledToolCall("id", "query_memory", """{"q":"偏好"}"""))
        assertTrue(r.content.contains("用户偏好深色"))
        assertTrue(!r.content.contains("srv 教训"))
        // 空命中 → 结构化空集（不 isError，非错误）
        val empty = ex(store).execute(AssembledToolCall("id", "query_memory", """{"q":"不存在"}"""))
        assertTrue(empty.content.contains("无匹配记忆条目"))
        assertTrue(!empty.isError)
    }

    @Test
    fun auditsLocalCallsButNotPassthrough() {
        val store = FakeStore()
        val ex = MemoryToolExecutor(inner, store)
        ex.execute(AssembledToolCall("id", "update_memory", """{"content":"a"}"""))
        ex.execute(AssembledToolCall("id", "other", "{}")) // 透传不审计
        assertEquals(listOf("local/update_memory/true/null"), store.audits)
    }

    @Test
    fun entryJsonSnapshotShape() {
        val j = MemoryToolExecutor.entryJson(MemoryEntryMirror("m1", "user", listOf("pref"), "t", "c"))
        assertTrue(j.get("entry").asJsonObject.get("id").asString == "m1")
        assertEquals(listOf("pref"), j.get("entry").asJsonObject.get("tags").asJsonArray.map { it.asString })
        assertEquals(1, MemoryToolExecutor.entriesJson(listOf(MemoryEntryMirror(scope = "user", tags = emptyList(), content = "c"))).get("entries").asJsonArray.size())
    }
}
