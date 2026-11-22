package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * SpillStorageBridge 向量（批七：$ref 注水面——RefStoreCore 落盘端口生产实现）：
 * 原子写（tmp+rename）/读回/exists/delete；句柄文件名即 id（无路径注入面）。
 */
class SpillStorageBridgeTest {

    @Test
    fun `原子写_读回_exists_delete 全链`() {
        val tempDir = java.nio.file.Files.createTempDirectory("spill").toFile()
        try {
            val bridge = SpillStorageBridge(tempDir)
            bridge.atomicWrite("id-1.bin", "载荷文本".toByteArray(Charsets.UTF_8))
            assertTrue(bridge.exists("id-1.bin"))
            assertEquals("载荷文本", bridge.readText("id-1.bin"))
            bridge.delete("id-1.bin")
            assertFalse(bridge.exists("id-1.bin"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `写入不留临时文件（rename 原子语义）`() {
        val tempDir = java.nio.file.Files.createTempDirectory("spill").toFile()
        try {
            val bridge = SpillStorageBridge(tempDir)
            bridge.atomicWrite("id-2.bin", byteArrayOf(1, 2, 3))
            assertEquals(null, tempDir.listFiles { _, name -> name.endsWith(".tmp") }?.takeIf { it.isNotEmpty() })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `目录懒创建（首次写入前目录可不存在）`() {
        val nested = File(tempRoot(), "nested/ref-spill")
        try {
            val bridge = SpillStorageBridge(nested)
            bridge.atomicWrite("x.bin", byteArrayOf(9))
            assertTrue(bridge.exists("x.bin"))
        } finally {
            nested.deleteRecursively()
        }
    }

    private fun tempRoot(): String = System.getProperty("java.io.tmpdir") ?: "."
}
