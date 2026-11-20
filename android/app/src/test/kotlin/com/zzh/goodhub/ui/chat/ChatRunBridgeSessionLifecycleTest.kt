package com.zzh.goodhub.ui.chat

import com.zzh.goodhub.chat.ChatSessionServiceKt
import goodhub.core.loop.AgentLoopEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 会话生命周期桥面向量（保真A｜1）：
 *
 * - 发送即懒建（首个任务起 ensureCurrent 落盘，标题取首行）；
 * - 新建会话：当前会话保底落盘（含草稿）+ 内核态回懒建态；
 * - 加载历史：adoptSnapshot + 轨道解码恢复 + 草稿回传；
 * - 删除当前 = 内核态回懒建态；重命名同步列表与当前标题；
 * - 列表投影 = ChatSessionServiceKt.list（updatedAt 倒序）真数据源。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class ChatRunBridgeSessionLifecycleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 恒空执行器（会话生命周期不触引擎；Run 事件面归编排核测试）。 */
    private val emptyExecutor = object : ChatRunExecutor {
        override fun run(
            systemPrompt: String,
            userPrompt: String,
            sink: ChatStatusController,
        ): List<AgentLoopEvent> = emptyList()

        override fun abort() {}
    }

    private fun newService(): ChatSessionServiceKt =
        ChatSessionServiceKt(tmp.newFolder().absolutePath).apply { init() }

    private fun newBridge(svc: ChatSessionServiceKt): ChatRunBridge =
        ChatRunBridge(
            executor = emptyExecutor,
            sessionService = svc,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )

    /** 发送一轮并等 Run 收口落盘（判据 = 快照轨道非空：run 收尾 persistIfAny 已过）。 */
    private fun sendAndSettle(bridge: ChatRunBridge, svc: ChatSessionServiceKt, prompt: String) {
        bridge.send(prompt, ChatStatusController())
        runBlocking {
            withTimeout(5_000) {
                val id = svc.currentId
                while (id != null && svc.loadSnapshot(id)?.track.isNullOrEmpty()) delay(10)
            }
        }
    }

    @Test
    fun `发送即懒建会话并落盘`() = runBlocking {
        val svc = newService()
        val bridge = newBridge(svc)
        assertNull(svc.currentId)

        sendAndSettle(bridge, svc, "介绍自己")
        val list = bridge.conversations()
        assertEquals(1, list.size)
        assertEquals("介绍自己", list[0].title)
        assertEquals(svc.currentId, bridge.currentId())
    }

    @Test
    fun `新建会话保底落盘含草稿并回懒建态`() = runBlocking {
        val svc = newService()
        val bridge = newBridge(svc)
        sendAndSettle(bridge, svc, "第一轮")
        val firstId = svc.currentId!!

        bridge.newSession(TrackEntryCodecBridge.encodeTrack(emptyList()), draft = "未发送草稿")
        assertNull("新建后应回懒建态", bridge.currentId())
        assertEquals("新建只关当前会话，不产生新条目", 1, bridge.conversations().size)
        assertEquals("旧会话草稿随切换落盘", "未发送草稿", svc.loadSnapshot(firstId)?.draft)
    }

    @Test
    fun `加载历史会话恢复轨道与草稿`() = runBlocking {
        val svc = newService()
        val bridge = newBridge(svc)
        val sink = ChatStatusController()
        bridge.send("带轨道的一轮", sink)
        withTimeout(5_000) {
            while (svc.currentId == null || svc.loadSnapshot(svc.currentId!!)?.track.isNullOrEmpty()) delay(10)
        }
        val oldId = svc.currentId!!
        val oldTrackJson = svc.loadSnapshot(oldId)!!.track
        assertTrue("发送轮已落盘 TrackUser", oldTrackJson.isNotEmpty())

        // 切走时页面传真实 flushedTracks（非空表——空表会把当前快照轨道覆盖抹掉）。
        val currentTrackJson = TrackEntryCodecBridge.encodeTrack(sink.flushedTracks)
        bridge.newSession(currentTrackJson, null)
        val restore = bridge.loadSession(oldId, currentTrackJson, draft = "切换前的新草稿")
        assertNotNull(restore)
        assertEquals("轨道经编解码往返恢复", oldTrackJson.size, restore!!.tracks.size)
        assertEquals(svc.currentId, oldId)
        // 切换前「当前会话」为懒建态（persistIfAny 早退），不产生影子会话。
        assertEquals(1, bridge.conversations().size)
    }

    @Test
    fun `删除当前会话回懒建态`() = runBlocking {
        val svc = newService()
        val bridge = newBridge(svc)
        sendAndSettle(bridge, svc, "待删会话")
        val id = svc.currentId!!

        assertTrue(bridge.deleteSession(id, emptyList()))
        assertNull("删除当前后回懒建态", bridge.currentId())
        assertEquals(0, bridge.conversations().size)
        assertNull(svc.loadSnapshot(id))
    }

    @Test
    fun `删除非当前会话不影响当前内核态`() = runBlocking {
        val svc = newService()
        val bridge = newBridge(svc)
        sendAndSettle(bridge, svc, "保留会话")
        val keepId = svc.currentId!!
        bridge.newSession(emptyList(), null)
        sendAndSettle(bridge, svc, "另一会话")
        val currentAfterSwitch = svc.currentId!!

        assertTrue(bridge.deleteSession(keepId, emptyList()))
        assertEquals("当前会话不因删他者被重置", currentAfterSwitch, svc.currentId)
        assertEquals(1, bridge.conversations().size)
    }

    @Test
    fun `重命名同步列表与当前标题`() = runBlocking {
        val svc = newService()
        val bridge = newBridge(svc)
        sendAndSettle(bridge, svc, "旧标题")
        val id = svc.currentId!!

        assertTrue(bridge.renameSession(id, "新标题"))
        assertEquals("新标题", bridge.conversations().first { it.id == id }.title)
        assertEquals("当前会话标题同步内核", "新标题", bridge.currentTitle())
    }

    @Test
    fun `服务缺席时生命周期方法安全降级`() = runBlocking {
        val bridge = ChatRunBridge(executor = emptyExecutor, sessionService = null)
        bridge.newSession(emptyList(), null)
        assertNull(bridge.loadSession("any", emptyList(), null))
        assertEquals(false, bridge.deleteSession("any", emptyList()))
        assertEquals(false, bridge.renameSession("any", "t"))
        assertTrue(bridge.conversations().isEmpty())
    }
}
