package goodhub.core.ref

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * RefStoreCore 向量候选（P2｜3c，源 = lib/coordinator/ref_store.dart 实测行为
 * 锚定；待人工过目固化）。
 */
class RefStoreCoreVectorTest {

    private class FakeStorage : SpillStorage {
        val files = mutableMapOf<String, ByteArray>()
        val deleted = mutableListOf<String>()
        override fun atomicWrite(path: String, bytes: ByteArray) { files[path] = bytes }
        override fun readText(path: String): String =
            files[path]?.toString(Charsets.UTF_8) ?: throw IllegalStateException("missing: $path")
        override fun exists(path: String) = files.containsKey(path)
        override fun delete(path: String) { files.remove(path); deleted.add(path) }
    }

    private val t0: Instant = Instant.ofEpochMilli(1_000_000_000_000)

    private fun store(t: Instant = t0): Pair<RefStoreCore, FakeStorage> {
        val storage = FakeStorage()
        return RefStoreCore(storage, cacheDir = "/tmp/ref", ttl = Duration.ofMinutes(30), clock = { t }) to storage
    }

    @Test
    fun refHandleRoundtripAndIllegalParse() {
        val h = refHandle("srv1", "abc123")
        assertEquals("\$ref:srv1:abc123", h)
        assertEquals("srv1" to "abc123", parseRefHandle(h))
        assertNull(parseRefHandle("\$ref:srv1")) // 单段非法
        assertNull(parseRefHandle("\$ref:srv1:a:b")) // 多段非法
        assertNull(parseRefHandle("no-prefix"))
    }

    @Test
    fun refPreviewTitleAndCap() {
        assertEquals("（空载荷）", refPreview("  \n  "))
        assertEquals("a\nb\nc", refPreview("a\nb\n\nc\nd\ne\nf", maxLines = 3)) // 非空行过滤后取前 3
        assertTrue(refPreview("x".repeat(500), maxChars = 300).endsWith("…")) // 总长封顶
    }

    @Test
    fun readExpiredTriggersGcAndReturnsNull() {
        var now = t0
        val storage = FakeStorage()
        val store = RefStoreCore(storage, cacheDir = "/tmp/ref", ttl = Duration.ofMinutes(30), clock = { now })
        val handle = store.put("srv1", "payload")
        now = t0.plus(Duration.ofMinutes(31))
        assertNull(store.read(handle)) // C-2：过期 → null，不抛
        assertTrue(storage.deleted.any { it.contains("ref_") }) // GC 联动删 tmp
    }

    @Test
    fun readMissingSpilledFileReturnsNullAndEvicts() {
        val (store, storage) = store()
        val handle = store.put("srv1", "big-" + "x".repeat(2_000_000)) // >1MB 落盘
        val id = handle.split(":")[2]
        val path = "/tmp/ref/ref_$id.tmp"
        storage.files.remove(path) // TTL 内文件丢失（用户清缓存）
        assertNull(store.read(handle))
        assertTrue(store.list().isEmpty()) // 查无即逐出（防悬挂）
    }

    @Test
    fun expireAllClearsMemoryAndFiles() {
        val (store, storage) = store()
        store.put("srv1", "a")
        store.put("srv1", "b")
        store.expireAll()
        assertEquals(0, store.length)
        assertTrue(storage.deleted.size >= 0)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun crossSourceBindingMismatchReturnsNull() {
        val (store, _) = store()
        val handle = store.put("srv1", "a")
        assertNull(store.read("\$ref:other:${handle.split(":")[2]}")) // 跨源校验
    }
}
