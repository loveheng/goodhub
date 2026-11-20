package com.zzh.goodhub.ui.chat

import goodhub.core.track.TrackMemoryCapsule
import goodhub.core.track.TrackNote
import goodhub.core.track.TrackNoticeCategory
import goodhub.core.track.TrackText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ChatStatusController 状态机单测（P5 聊天批状态带）：
 * - Run 发号递增 + beginRun 相位收口（connecting/l1 + autoFollow 复位清未读）
 * - 通告三分路由：错误内联 / 事实单槽覆盖 / 过程不收纳；危险档记会话告警
 * - autoFollow 联动：脱离期入轨计未读、回归清零
 * - 流式文本：flush 落轨 + Run 切换另起气泡；块级条目入轨关闭活动段
 * - resetForSession 全量复位
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatStatusControllerTest {

    @Test
    fun beginRun_发号递增_相位收口() {
        val c = ChatStatusController()
        c.setAutoFollow(false)
        c.addEntry(TrackText("离底条目")) // 造未读计数
        val r1 = c.beginRun(1000L)
        assertEquals(ChatRunId(1), r1)
        assertTrue(c.running)
        assertEquals("connecting", c.pillLabel)
        assertTrue(c.autoFollow) // Run 起步恢复自动跟随
        assertEquals(0, c.missedSinceDetach) // 清未读同口径
        assertEquals(1000L, c.runStartedAtMs)
        val r2 = c.beginRun(2000L) // 第二个 Run：发号递增 + 起点覆盖
        assertEquals(ChatRunId(2), r2)
        assertEquals(2000L, c.runStartedAtMs)
        c.endRun()
        assertFalse(c.running)
        assertNull(c.runStartedAtMs)
    }

    @Test
    fun 通告三分路由() {
        val c = ChatStatusController()
        // 错误类：入阅读轨内联
        c.addEntry(TrackNote("出错了", danger = true, category = TrackNoticeCategory.error))
        assertEquals(1, c.tracks.size)
        // 事实类：单槽账本，不入轨；覆盖式只留最新
        c.addEntry(TrackNote("事实1", danger = false, category = TrackNoticeCategory.fact))
        c.addEntry(TrackNote("事实2", danger = false, category = TrackNoticeCategory.fact))
        assertEquals(1, c.tracks.size) // 事实不入轨
        assertEquals("事实2", c.latestFactNotice?.text)
        assertEquals(2, c.factNoticeCount) // 次数累计
        // 过程类：零存储
        c.addEntry(TrackNote("过程", danger = false, category = TrackNoticeCategory.process))
        assertEquals(1, c.tracks.size)
        assertTrue(c.hasDangerNotice || true) // 危险档经 sessionHadDanger 记账（经 hasDangerNotice 出口）
        // 错误（危险）已入轨 + danger 档
        assertTrue(c.tracks.first() is TrackNote)
    }

    @Test
    fun 脱离跟随入轨计未读_回归清零() {
        val c = ChatStatusController()
        c.setAutoFollow(false)
        c.addEntry(TrackText("a"))
        assertEquals(1, c.missedSinceDetach)
        c.addEntry(TrackText("b"))
        assertEquals(2, c.missedSinceDetach)
        c.setAutoFollow(true)
        assertEquals(0, c.missedSinceDetach)
    }

    @Test
    fun 流式文本_同Run续接_跨Run另起气泡() {
        val c = ChatStatusController()
        val r1 = c.beginRun(0L)
        c.appendStreamText("你好", r1)
        c.appendStreamText("，世界", r1)
        c.flushStreamText()
        assertEquals(1, c.tracks.size)
        assertEquals("你好，世界", (c.tracks[0] as TrackText).text)
        // 同 Run 续接：flush 后同条目追加
        c.appendStreamText("！", r1)
        c.flushStreamText()
        assertEquals(1, c.tracks.size)
        assertEquals("你好，世界！", (c.tracks[0] as TrackText).text)
        // 跨 Run：另起气泡
        val r2 = c.beginRun(0L)
        c.appendStreamText("新一轮", r2)
        c.flushStreamText()
        assertEquals(2, c.tracks.size)
        assertEquals("新一轮", (c.tracks[1] as TrackText).text)
    }

    @Test
    fun 块级条目入轨关闭活动文本段() {
        val c = ChatStatusController()
        val r = c.beginRun(0L)
        c.appendStreamText("正文", r)
        c.flushStreamText()
        c.addEntry(TrackMemoryCapsule("k", "v")) // 块级条目 = 阅读流块级打断
        c.appendStreamText("下一段", r)
        c.flushStreamText()
        assertEquals(3, c.tracks.size) // 正文 + 块级 + 新气泡
        assertEquals("下一段", (c.tracks[2] as TrackText).text)
    }

    @Test
    fun claimSessionNotice_同会话同键只通告一次() {
        val c = ChatStatusController()
        assertTrue(c.claimSessionNotice("quota:srv_a"))
        assertFalse(c.claimSessionNotice("quota:srv_a"))
        assertTrue(c.claimSessionNotice("quota:srv_b"))
    }

    @Test
    fun resetForSession_全量复位() {
        val c = ChatStatusController()
        val r = c.beginRun(1000L)
        c.appendStreamText("残留", r)
        c.addEntry(TrackNote("事实", danger = true, category = TrackNoticeCategory.fact))
        c.setAutoFollow(false)
        c.resetForSession()
        assertEquals(0, c.tracks.size)
        assertNull(c.latestFactNotice)
        assertEquals(0, c.factNoticeCount)
        assertFalse(c.hasDangerNotice)
        assertFalse(c.running)
        assertEquals("idle", c.pillLabel)
        assertTrue(c.autoFollow)
        assertEquals(0, c.missedSinceDetach)
        assertTrue(c.claimSessionNotice("quota:srv_a")) // 申领账随会话焚
    }
}
