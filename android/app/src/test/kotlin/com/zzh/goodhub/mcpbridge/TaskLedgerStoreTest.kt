package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.chat.ChatRunBridge
import com.zzh.goodhub.ui.chat.ChatRunExecutor
import com.zzh.goodhub.ui.chat.ChatStatusController
import goodhub.core.loop.AgentLoopEvent
import goodhub.core.loop.LoopToolCallFinished
import goodhub.core.loop.LoopToolCallStarted
import goodhub.core.loop.ToolCall
import goodhub.core.loop.ToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 任务账本向量（保真B｜1c 账本件）：
 *
 * - 存储往返：append/load/clear + 损坏行跳过留痕；
 * - 桥挂钩：LoopToolCallFinished 记账，serverId 归因走前缀解析
 *   （srv 前缀工具 → serverId；宿主工具 → host）；
 * - 适配器映射：store Entry → TaskLedgerEntryUi（最新在上）。
 */
class TaskLedgerStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newStore() = TaskLedgerStore(tmp.root.resolve("task-ledger.jsonl"))

    @Test
    fun `存储往返与损坏行跳过`() {
        val store = newStore()
        store.append(TaskLedgerStore.Entry(1L, "srv1", null, "工具调用", "call_1", true, null))
        store.append(TaskLedgerStore.Entry(2L, "host", null, "工具调用", "call_2", false, "失败原因"))
        file_appendCorruptLine()

        val loaded = store.load()
        assertEquals(2, loaded.size)
        assertEquals("srv1", loaded[0].serverId)
        assertEquals(false, loaded[1].ok)
    }

    private fun file_appendCorruptLine() {
        tmp.root.resolve("task-ledger.jsonl").appendText("{not-json\n")
    }

    @Test
    fun `clear 清空`() {
        val store = newStore()
        store.append(TaskLedgerStore.Entry(1L, "srv1", null, "工具调用", "c", true, null))
        store.clear()
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun `桥挂钩记账并按前缀归因`() = runBlocking {
        val store = newStore()
        val executor = object : ChatRunExecutor {
            override fun run(
                systemPrompt: String,
                userPrompt: String,
                sink: ChatStatusController,
            ): List<AgentLoopEvent> = listOf(
                LoopToolCallStarted(ToolCall("c1", "srv1__read_file")),
                LoopToolCallFinished(
                    ToolCall("c1", "srv1__read_file"),
                    ToolResult(isError = false, content = "文件内容"),
                ),
                LoopToolCallStarted(ToolCall("c2", "update_memory")),
                LoopToolCallFinished(
                    ToolCall("c2", "update_memory"),
                    ToolResult(isError = true, content = "被拒绝"),
                ),
            )

            override fun abort() {}
        }
        val bridge = ChatRunBridge(
            executor = executor,
            taskLedger = store,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        bridge.send("触发记账", ChatStatusController())
        withTimeout(5_000) {
            while (store.load().size < 2) delay(10)
        }

        val entries = store.load().sortedBy { it.atMs }
        assertEquals(2, entries.size)
        assertEquals("srv1", entries[0].serverId)
        assertEquals(true, entries[0].ok)
        assertEquals("host", entries[1].serverId)
        assertEquals(false, entries[1].ok)
        assertEquals("被拒绝", entries[1].reason)
    }

    @Test
    fun `适配器映射最新在上`() = runBlocking {
        val store = newStore()
        store.append(TaskLedgerStore.Entry(1L, "srv1", null, "工具调用", "c1", true, null))
        store.append(TaskLedgerStore.Entry(2L, "host", null, "工具调用", "c2", true, null))
        val adapter = com.zzh.goodhub.ui.pages.TaskLedgerUiSourceBridge(store)
        adapter.load()
        assertEquals(2, adapter.recentEntries.size)
        assertEquals("c2", adapter.recentEntries.first().itemId)
        assertEquals(2L, adapter.recentEntries.first().atMs)
    }
}
