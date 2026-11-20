package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.pages.CowOverridesUiSourceBridge
import com.zzh.goodhub.ui.pages.UserPromptsUiSourceBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 设置段存储向量（保真B｜1c 余项）：
 *
 * - UserPrompts：upsert 同名覆盖 / delete / 损坏隔离备份（corruptBackupPath 置位）；
 * - 适配器 save 边界清洗计数：剥围栏 + 去首尾空白（两动作=2）；
 * - CowOverrides：set/overrideOf/overriddenAt/reset + 损坏隔离备份；
 * - 适配器映射零漂移。
 */
class PromptCowStoresTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `userPrompts upsert 同名覆盖与删除`() {
        val store = UserPromptsStore(tmp.root.resolve("user-prompts.json"))
        store.save(UserPromptsStore.Prompt("p1", "描述", "内容V1", ""))
        store.save(UserPromptsStore.Prompt("p1", "描述", "内容V2", ""))

        val all = store.load()
        assertEquals(1, all.size)
        assertEquals("内容V2", all.single().content)
        assertNotNull(all.single().updatedAt)

        store.delete("p1")
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun `userPrompts 损坏隔离备份`() {
        val f = tmp.root.resolve("user-prompts.json")
        f.parentFile?.mkdirs()
        f.writeText("{not-json")
        val store = UserPromptsStore(f)

        assertTrue(store.load().isEmpty())
        assertNotNull(store.corruptBackupPath)
        assertFalse(f.exists()) // 原文件已改名隔离
    }

    @Test
    fun `适配器 save 边界清洗计数`() = runBlocking {
        val adapter = UserPromptsUiSourceBridge(UserPromptsStore(tmp.root.resolve("user-prompts.json")))
        // 剥围栏（首尾一次清洗动作）= 1；清洗后已首尾干净，trim 不再计数。
        val count = adapter.save("p1", "```\n正文内容\n```", "描述")
        assertEquals(1, count)
        assertEquals("正文内容", adapter.load().single().content)
        assertEquals("描述", adapter.load().single().description)

        // 无清洗 = 0。
        assertEquals(0, adapter.save("p2", "干净内容", null))
    }

    @Test
    fun `cowOverrides set 读改 reset 与损坏备份`() = runBlocking {
        val f = tmp.root.resolve("cow-overrides.json")
        val store = CowOverridesStore(f)
        store.setOverride("skillA", "覆写内容")

        val adapter = CowOverridesUiSourceBridge(store)
        assertEquals(listOf("skillA"), adapter.overrideNames())
        assertEquals("覆写内容", adapter.overrideOf("skillA"))
        assertNotNull(adapter.overriddenAt("skillA"))

        adapter.reset("skillA")
        assertTrue(adapter.overrideNames().isEmpty())

        // 损坏隔离备份。
        f.writeText("{broken")
        val broken = CowOverridesStore(f)
        assertTrue(broken.names().isEmpty())
        assertNotNull(broken.corruptBackupPath)
    }
}
