package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.pages.ResourceStoreUiSourceBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 资源中心真数据链向量（保真B｜1b）：
 *
 * - import/rename/delete/load 全链真桥（清单 + 实体文件落盘）；
 * - prepareExternalOpen：exports 副本落盘 + 命名契约 `resource-export-<id>-<name>`；
 * - reconcileOrphans：id 不在册的副本按孤儿清除，在册保留；
 * - 适配器映射：ResourceEntryMirror → ResourceEntryUi。
 */
class ResourceStoreUiSourceBridgeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newAdapter(): ResourceStoreUiSourceBridge =
        ResourceStoreUiSourceBridge(
            ResourceStoreBridge(tmp.newFolder()),
            cacheDir = tmp.newFolder(),
        )

    @Test
    fun `import 内容入库并投影 entries`() = runBlocking {
        val a = newAdapter()
        val source = tmp.newFile("note.txt").apply { writeText("资源内容ABC") }
        val (entry, reused) = a.import(source.absolutePath)
        assertFalse(reused)
        assertEquals("note.txt", entry.name)
        assertEquals(1, a.entries.size)
        assertEquals(entry.id, a.entries.single().id)
        assertTrue(entry.headPreview.isNotEmpty())
    }

    @Test
    fun `rename_delete 走真桥清单`() = runBlocking {
        val a = newAdapter()
        val source = tmp.newFile("old.txt").apply { writeText("数据") }
        val (entry, _) = a.import(source.absolutePath)

        a.rename(entry.id, "new.txt")
        assertEquals("new.txt", a.entries.single().name)
        a.delete(entry.id)
        assertTrue(a.entries.isEmpty())
    }

    @Test
    fun `prepareExternalOpen 落 exports 副本且内容一致`() = runBlocking {
        val a = newAdapter()
        val source = tmp.newFile("doc.txt").apply { writeText("导出内容XYZ") }
        val (entry, _) = a.import(source.absolutePath)

        val path = a.prepareExternalOpen(entry.id, "")
        val f = File(path)
        assertTrue("副本在 exports 目录", f.absolutePath.contains("exports"))
        assertTrue("命名契约前缀", f.name.startsWith(ResourceStoreUiSourceBridge.EXPORT_PREFIX))
        assertEquals("导出副本内容与实体一致", "导出内容XYZ", f.readText())
    }

    @Test
    fun `reconcileOrphans 清不在册副本留在册副本`() = runBlocking {
        val a = newAdapter()
        val source = tmp.newFile("keep.txt").apply { writeText("在册内容") }
        val (entry, _) = a.import(source.absolutePath)
        val keepPath = a.prepareExternalOpen(entry.id, "")

        // 手造孤儿副本（id 不在册）。
        val orphan = File(File(a.cacheDir, "exports"), "${ResourceStoreUiSourceBridge.EXPORT_PREFIX}mem_999-孤儿.txt")
            .apply { writeText("孤儿") }

        assertEquals(1, a.reconcileOrphans(""))
        assertFalse(orphan.exists())
        assertTrue("在册副本保留", File(keepPath).exists())
    }

    @Test
    fun `同内容重复导入命中复用`() = runBlocking {
        val a = newAdapter()
        val source = tmp.newFile("same.txt").apply { writeText("重复内容") }
        val first = a.import(source.absolutePath)
        val second = a.import(source.absolutePath)
        assertTrue(second.second)
        assertEquals(first.first.id, second.first.id)
        assertEquals(1, a.entries.size)
    }

    private fun assertNotNull(x: Any?) = org.junit.Assert.assertNotNull(x)
}
