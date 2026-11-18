package goodhub.core.ref

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2｜3c 本地资源读取向量候选（源 = local_resource_tool_executor.dart 实测行为锚定；待人工过目固化）。 */
class LocalResourceToolExecutorVectorTest {

    private class FakeStore : ResourceStorePort {
        var truncated = false
        var lastMaxBytes = 0
        override fun readContentWindow(resourceId: String, maxBytes: Int): ResourceWindow {
            lastMaxBytes = maxBytes
            val text = "窗口内容"
            return ResourceWindow(text, truncated)
        }
    }

    private val inner = ToolExecutor { ToolExecutionResult(content = "inner", isError = false) }

    @Test
    fun nonToolNamePassesThrough() {
        val ex = LocalResourceToolExecutor(inner, FakeStore())
        assertEquals("inner", ex.execute(AssembledToolCall("id", "other", "{}")).content)
    }

    @Test
    fun missingResourceIdIsError() {
        val ex = LocalResourceToolExecutor(inner, FakeStore())
        val r = ex.execute(AssembledToolCall("id", "read_local_resource", "{}"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("缺少必填参数 resource_id"))
    }

    @Test
    fun malformedJsonIsError() {
        val ex = LocalResourceToolExecutor(inner, FakeStore())
        val r = ex.execute(AssembledToolCall("id", "read_local_resource", "{bad"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("bad_request"))
    }

    @Test
    fun truncatedGetsAntiLoopNote() {
        val store = FakeStore().apply { truncated = true }
        val ex = LocalResourceToolExecutor(inner, store)
        val r = ex.execute(AssembledToolCall("id", "read_local_resource", """{"resource_id":"r1"}"""))
        // 防死循环契约（RC4）：截断宿主注明示严禁重复调用
        assertTrue(r.content.contains("严禁对同一 resource_id 重复调用"))
        assertEquals(64 * 1024, store.lastMaxBytes) // 单次窗口 64KB
    }

    @Test
    fun storeExceptionBackfillsImmediately() {
        val store = object : ResourceStorePort {
            override fun readContentWindow(resourceId: String, maxBytes: Int): ResourceWindow =
                throw ResourceStoreException("not_found", "资源不存在", hint = "请重新附加")
        }
        val ex = LocalResourceToolExecutor(inner, store)
        val r = ex.execute(AssembledToolCall("id", "read_local_resource", """{"resource_id":"r1"}"""))
        assertTrue(r.isError) // C-2：立即 isError 回填，禁挂起等待
        assertTrue(r.content.contains("not_found") && r.content.contains("请重新附加"))
    }
}
