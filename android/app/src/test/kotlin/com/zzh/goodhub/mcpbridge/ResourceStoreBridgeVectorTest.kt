package com.zzh.goodhub.mcpbridge

import goodhub.core.ref.ResourceStoreException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** P3｜2 资源中心宿主服务向量候选（源 = resource_store.dart 实测行为锚定；待人工过目固化）。 */
class ResourceStoreBridgeVectorTest {

    private fun store(): ResourceStoreBridge {
        val dir = File(System.getProperty("java.io.tmpdir"), "res-${System.nanoTime()}").apply { mkdirs() }
        return ResourceStoreBridge(dir = dir)
    }

    private fun throwsResource(block: () -> Unit): ResourceStoreException {
        val r = runCatching(block)
        val e = r.exceptionOrNull() ?: throw AssertionError("expected ResourceStoreException, no throw")
        return e as? ResourceStoreException
            ?: throw AssertionError("expected ResourceStoreException but was $e")
    }

    @Test
    fun importContentCreatesDistinctEntries() {
        val s = store()
        val e1 = s.importContent("同内容", "a.md")
        val e2 = s.importContent("同内容", "b.md")
        // importContent 无判重（判重住 import(sourcePath) 路径——桩未移植该层）
        assertTrue(e2.id != e1.id)
        assertEquals(2, s.all.size)
    }

    @Test
    fun importNulProbeRejectsBinary() {
        val s = store()
        val e = throwsResource { s.importContent("binary\u0000content", "a.md") }
        assertEquals("not_text", e.code) // NUL 探测：伪 txt 拒收
    }

    @Test
    fun windowTruncationWithUtf8BoundaryFallback() {
        val s = store()
        // 3 字节汉字 ×3 = 18 字节，maxBytes=5 → 尾部撕裂 2 字节边界回退 → 1 个完整汉字
        val e = s.importContent("汉字汉字汉字", "a.md")
        val w = s.readContentWindow(e.id, maxBytes = 5)
        assertTrue(w.truncated)
        assertEquals("汉", w.text)
    }

    @Test
    fun readContentWindowFullWhenUnderLimit() {
        val s = store()
        val e = s.importContent("短内容", "a.md")
        val w = s.readContentWindow(e.id, maxBytes = 64 * 1024)
        assertEquals("短内容", w.text)
        assertFalse(w.truncated)
    }

    @Test
    fun renameRejectsEmptyAndMissing() {
        val s = store()
        s.importContent("内容", "a.md")
        assertTrue(throwsResource { s.rename("ghost", "x") }.message!!.contains("不存在"))
        val e = s.all[0]
        assertTrue(throwsResource { s.rename(e.id, "  ") }.code == "bad_name")
    }

    @Test
    fun deleteIsIdempotentAndRemovesEntity() {
        val s = store()
        val e = s.importContent("内容", "a.md")
        s.delete(e.id)
        s.delete(e.id) // 幂等
        assertEquals(0, s.all.size)
        assertTrue(throwsResource { s.readContentWindow(e.id, maxBytes = 4) }.code == "not_found")
    }

    @Test
    fun loadCorruptedManifestYieldsEmptyStore() {
        val dir = File(System.getProperty("java.io.tmpdir"), "res-${System.nanoTime()}").apply { mkdirs() }
        File(dir, "manifest.json").writeText("{corrupted")
        val s = ResourceStoreBridge(dir = dir)
        s.load()
        assertEquals(0, s.all.size) // 宁空勿炸，非阻断启动
    }
}
