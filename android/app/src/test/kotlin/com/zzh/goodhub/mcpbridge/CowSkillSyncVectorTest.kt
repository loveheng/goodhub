package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2｜3c CoW 同步编排向量候选（源 = cow_skill_sync.dart 实测行为锚定；待人工过目固化）。 */
class CowSkillSyncVectorTest {

    private class Client(override val capsHasPrompts: Boolean) : CowClientMirror {
        var throws = false
        val items = mutableListOf<CowSyncItem>()
        override fun sync(): List<CowSyncItem> {
            if (throws) throw goodhub.core.mcp.McpRpcException(-32000, "sync failed")
            return items
        }
    }

    private class Registry : SkillRegistryMirror {
        val registered = mutableListOf<String>()
        override fun register(skillName: String, content: String) {
            if (skillName in registered) throw IllegalArgumentException("重复注册: $skillName")
            registered.add(skillName)
        }
    }

    @Test
    fun promptsGateSkipsNonPromptServers() {
        val notes = mutableListOf<Pair<String, Boolean>>()
        val noPrompts = Client(capsHasPrompts = false).apply { items.add(CowSyncItem("cow/a", "c")) }
        CowSkillSync.syncAll(mapOf("s1" to noPrompts), Registry()) { m, d -> notes.add(m to d) }
        assertEquals(0, notes.size) // 无 prompts 能力直接跳过
    }

    @Test
    fun collisionSkipsWithNotice() {
        val notes = mutableListOf<Pair<String, Boolean>>()
        val client = Client(capsHasPrompts = true).apply {
            items.add(CowSyncItem("cow/a", "c1"))
            items.add(CowSyncItem("cow/a", "c2")) // 撞名
        }
        val registry = Registry()
        CowSkillSync.syncAll(mapOf("s1" to client), registry) { m, d -> notes.add(m to d) }
        assertEquals(listOf("cow/a"), registry.registered) // 撞名跳过不覆盖既有
        assertEquals(1, notes.size)
        assertTrue(notes[0].second) // danger 通告
    }

    @Test
    fun syncFailureDegradesWithoutBlocking() {
        val notes = mutableListOf<Pair<String, Boolean>>()
        val client = Client(capsHasPrompts = true).apply { throws = true }
        val registry = Registry()
        CowSkillSync.syncAll(mapOf("s1" to client), registry) { m, d -> notes.add(m to d) }
        // Polyfill 降级：失败仅通告（非 danger），不阻断装配
        assertTrue(notes[0].first.contains("Polyfill 降级"))
        assertTrue(!notes[0].second)
    }

    @Test
    fun nullContentItemsSkipped() {
        val notes = mutableListOf<Pair<String, Boolean>>()
        val client = Client(capsHasPrompts = true).apply { items.add(CowSyncItem("cow/a", null)) }
        val registry = Registry()
        CowSkillSync.syncAll(mapOf("s1" to client), registry) { m, d -> notes.add(m to d) }
        assertEquals(0, registry.registered.size) // content null = 跳过
    }
}
