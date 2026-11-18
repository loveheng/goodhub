package goodhub.core.ref

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2｜3c 注水拦截向量候选（源 = ref_hydrator.dart 实测行为锚定；待人工过目固化）。 */
class HydratingExecutorVectorTest {

    private class FakeStorage : SpillStorage {
        val files = mutableMapOf<String, ByteArray>()
        override fun atomicWrite(path: String, bytes: ByteArray) { files[path] = bytes }
        override fun readText(path: String): String =
            files[path]?.toString(Charsets.UTF_8) ?: throw IllegalStateException("missing: $path")
        override fun exists(path: String) = files.containsKey(path)
        override fun delete(path: String) { files.remove(path) }
    }

    private val store = RefStoreCore(FakeStorage(), cacheDir = "/tmp/ref", clock = { T0 })

    companion object {
        val T0: java.time.Instant = java.time.Instant.now()
        const val LAST = "inner-last"
    }

    private val lastCall = arrayOf<String?>(null)

    private val inner = ToolExecutor { call ->
        lastCall[0] = call.argumentsJson
        ToolExecutionResult(content = LAST, isError = false)
    }

    private fun exec(hydrator: HydratingExecutor, args: String): ToolExecutionResult =
        hydrator.execute(AssembledToolCall("id1", "t", args))

    @Test
    fun sameSourceSilentHydration() {
        val h1 = store.put("goodshare", "真实载荷A")
        val hyd = HydratingExecutor(inner, store)
        exec(hyd, """{"q":"$h1"}""")
        // 目标 Server 永只见真实数据，零句柄残留
        assertEquals("""{"q":"真实载荷A"}""", lastCall[0])
    }

    @Test
    fun missingHandleImmediateIsError() {
        val hyd = HydratingExecutor(inner, store)
        val missing = "\$ref:goodshare:deadbeef"
        val r = exec(hyd, """{"q":"$missing"}""")
        assertTrue(r.isError)
        assertTrue(r.content.contains("不存在或已过期")) // C-2：立即 isError 回填，不执行
        assertEquals(null, lastCall[0]) // inner 未被触达
    }

    @Test
    fun crossSourceFailClosedWithoutDelegate() {
        val h1 = store.put("srvA", "载荷A")
        val hyd = HydratingExecutor(inner, store, targetServerId = "srvB")
        val r = exec(hyd, """{"q":"$h1"}""")
        assertTrue(r.isError)
        assertTrue(r.content.contains("当前无授权面板")) // 无 delegate = fail-closed
        assertEquals(null, lastCall[0])
    }

    @Test
    fun crossSourceDelegateRejectedFailsClosed() {
        val h1 = store.put("srvA", "载荷A")
        val hyd = HydratingExecutor(inner, store, targetServerId = "srvB",
            crossSourceDelegate = CrossSourceDelegate { _, _, _, _ -> false })
        val r = exec(hyd, """{"q":"$h1"}""")
        assertTrue(r.isError)
        assertTrue(r.content.contains("用户拒绝"))
    }

    @Test
    fun crossSourceAllowedWithPreview() {
        val h1 = store.put("srvA", "载荷A")
        var seenPreview = ""
        val hyd = HydratingExecutor(inner, store, targetServerId = "srvB",
            crossSourceDelegate = CrossSourceDelegate { _, _, _, preview ->
                seenPreview = preview
                true
            })
        val r = exec(hyd, """{"q":"$h1"}""")
        assertEquals(LAST, r.content) // 放行 → 注水执行
        assertEquals("载荷A", seenPreview) // 禁盲签：delegate 见注水后摘要
        assertEquals("""{"q":"载荷A"}""", lastCall[0])
    }

    @Test
    fun embeddedSubstringNotHydrated() {
        val hyd = HydratingExecutor(inner, store)
        // 描述性文本内嵌 $ref 子串不触发（误注水防线）
        val embedded = "前缀 \$ref:goodshare:abc 后缀"
        exec(hyd, """{"q":"$embedded"}""")
        assertEquals("""{"q":"$embedded"}""", lastCall[0])
    }

    @Test
    fun malformedJsonGoesToInner() {
        val hyd = HydratingExecutor(inner, store)
        val r = exec(hyd, "{not-json")
        assertEquals(LAST, r.content) // JSON 损坏交 inner 既有轨
    }

    @Test
    fun nestedHandlesHydrated() {
        val h1 = store.put("goodshare", "载荷A")
        val hyd = HydratingExecutor(inner, store)
        exec(hyd, """{"outer":{"deep":"$h1"},"list":["$h1"]}""")
        assertEquals("""{"outer":{"deep":"载荷A"},"list":["载荷A"]}""", lastCall[0]) // 深度整值替换
    }
}
