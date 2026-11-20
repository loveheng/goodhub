package com.zzh.goodhub.chat

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.SystemMessage
import goodhub.core.cloud.ToolResultMessage
import goodhub.core.cloud.UserMessage
import goodhub.core.tool.AssembledToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * 会话持久化单测（P5｜2 落盘面）：
 * - ConversationStore：存取往返 / 列表序 / 损坏文件跳过 / rename 保序 updatedAt / delete 幂等
 * - ChatMessageCodecKt：四分支编解码往返（字段名对齐 Dart 存储格式）/ system 跳过 / 未知类型计数
 * - ConversationArchiveKt 配额账本：HMAC 签名往返 + 篡改拒信
 */
class ChatSessionPersistenceTest {

    private fun newStore(): ConversationStore =
        ConversationStore(Files.createTempDirectory("conv-store-test").toFile())

    @Test
    fun save_load_往返恢复全字段() {
        val store = newStore()
        val track = listOf(mapOf("type" to "text", "text" to "你好"))
        val messages = listOf(
            mapOf("type" to "user", "content" to "帮我查天气"),
            mapOf(
                "type" to "assistant",
                "toolCalls" to listOf(mapOf("id" to "c1", "name" to "weather", "argumentsJson" to "{}")),
            ),
        )
        store.save("conv_1", "测试会话", track, messages, activePrivateServerId = "srv_9", draft = "草稿")
        val snap = store.load("conv_1")!!
        assertEquals("conv_1", snap.id)
        assertEquals("测试会话", snap.title)
        assertEquals("srv_9", snap.activePrivateServerId)
        assertEquals("草稿", snap.draft)
        assertEquals(1, snap.track.size)
        assertEquals(2, snap.messages.size)
        assertEquals("帮我查天气", snap.messages[0]["content"])
    }

    @Test
    fun list_按updatedAt倒序_并计消息数() {
        val store = newStore()
        store.save("conv_a", "A", emptyList(), listOf(mapOf("type" to "user", "content" to "x")), null, null)
        Thread.sleep(2)
        store.save("conv_b", "B", emptyList(), listOf(mapOf("type" to "user", "content" to "1"), mapOf("type" to "user", "content" to "2")), null, null)
        val metas = store.list()
        assertEquals(listOf("conv_b", "conv_a"), metas.map { it.id })
        assertEquals(2, metas.first().messageCount)
    }

    @Test
    fun load_缺失返null_损坏返null留痕() {
        val store = newStore()
        assertNull(store.load("conv_missing"))
        val corrupt = java.io.File(store.dir, "conv_bad.json")
        corrupt.writeText("{ not json")
        assertNull(store.load("conv_bad"))
    }

    @Test
    fun rename_只改标题_保留updatedAt() {
        val store = newStore()
        store.save("conv_1", "旧标题", emptyList(), emptyList(), null, null)
        val before = store.load("conv_1")!!.updatedAt
        assertTrue(store.rename("conv_1", "新标题"))
        val after = store.load("conv_1")!!
        assertEquals("新标题", after.title)
        assertEquals(before, after.updatedAt)
        assertFalse(store.rename("conv_missing", "任意"))
    }

    @Test
    fun delete_存在则删_缺失幂等() {
        val store = newStore()
        store.save("conv_1", "T", emptyList(), emptyList(), null, null)
        assertTrue(store.delete("conv_1"))
        assertNull(store.load("conv_1"))
        assertTrue(store.delete("conv_1"))
    }

    // —— ChatMessageCodecKt ——

    @Test
    fun codec_编码四分支字段名对齐Dart存储格式() {
        val encoded = ChatMessageCodecKt.encodeCloud(
            listOf(
                UserMessage("问题"),
                AssistantMessage(content = "回答", toolCalls = listOf(AssembledToolCall("c1", "weather", "{\"city\":\"x\"}"))),
                ToolResultMessage("c1", "结果", isError = true),
                SystemMessage("sys"),
            ),
        )
        assertEquals(
            mapOf("type" to "user", "content" to "问题"),
            encoded[0],
        )
        assertEquals("assistant", encoded[1]["type"])
        assertEquals("回答", encoded[1]["content"])
        assertEquals(listOf(mapOf("id" to "c1", "name" to "weather", "argumentsJson" to "{\"city\":\"x\"}")), encoded[1]["toolCalls"])
        assertEquals(
            mapOf("type" to "toolResult", "toolCallId" to "c1", "content" to "结果", "isError" to true),
            encoded[2],
        )
        assertEquals(mapOf("type" to "system"), encoded[3])
    }

    @Test
    fun codec_解码往返一致_system跳过_未知计数() {
        val roundtrip = listOf(
            UserMessage("问"),
            AssistantMessage(content = "回答", toolCalls = listOf(AssembledToolCall("c1", "t", "{}"))),
            ToolResultMessage("c1", "果", isError = false),
            SystemMessage("sys"),
        )
        // system 分支静默丢弃（transcript 口径不含 System，不进 skipped 计数）；
        // skipped 只计未知类型。消息族非 data class——按字段值断言。
        val (decoded, skipped) = ChatMessageCodecKt.decodeCloud(ChatMessageCodecKt.encodeCloud(roundtrip).map { it })
        assertEquals(3, decoded.size)
        assertEquals(0, skipped)
        val user = decoded[0] as UserMessage
        assertEquals("问", user.content)
        val assistant = decoded[1] as AssistantMessage
        assertEquals("回答", assistant.content)
        assertEquals(listOf(AssembledToolCall("c1", "t", "{}")), assistant.toolCalls)
        val toolResult = decoded[2] as ToolResultMessage
        assertEquals("c1", toolResult.toolCallId)
        assertEquals("果", toolResult.content)
        assertFalse(toolResult.isError)
    }

    @Test
    fun codec_解码缺省字段兜底() {
        val (out, skipped) = ChatMessageCodecKt.decodeCloud(
            listOf(
                mapOf("type" to "user"),                       // content 缺 → ""
                mapOf("type" to "toolResult", "toolCallId" to "c1"), // content/isError 缺 → ""/false
                mapOf("type" to "mystery"),                    // 未知 → 计数
            ),
        )
        assertEquals(2, out.size)
        assertEquals(1, skipped)
        assertEquals("", (out[0] as UserMessage).content)
        val tr = out[1] as ToolResultMessage
        assertEquals("c1", tr.toolCallId)
        assertEquals("", tr.content)
        assertFalse(tr.isError)
    }

    // —— ConversationArchiveKt 配额账本（HMAC 防篡改）——

    @Test
    fun 配额签名往返_篡改拒信() {
        val store = newStore()
        val archive = ConversationArchiveKt(store)
        val hits = mapOf("srv_a" to listOf(1L, 2L), "srv_b" to listOf<Long>())
        assertTrue(archive.saveQuota(hits))
        assertEquals(hits, archive.loadQuota())

        // 篡改 hits 后签名不符 → null（按无记录处理，宁可重置不信任被改数据）
        val quotaFile = java.io.File(store.dir, "sampling_quota.json")
        val tampered = quotaFile.readText().replace("srv_a", "srv_evil")
        quotaFile.writeText(tampered)
        assertNull(archive.loadQuota())
    }
}
