package com.zzh.goodhub.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * 聊天页 UI 文案单源机械钉（ui-revamp 2026-11-21）：
 * ui-design §2「内部术语禁直出」的向量面——占位卡/删除确认文案一旦回归内部
 * 名词（L2/熔断/围栏/施工批号）即红；动态注入（工具名/会话标题）不丢。
 */
class ChatGateTrackCopyTest {

    /** 内部术语黑名单：出现任一即违 §2 人话口径。 */
    private val bannedTerms = listOf("L2", "熔断", "围栏", "批⑥", "Run", "pending", "gate")

    private fun assertHumanReadable(text: String) {
        for (term in bannedTerms) {
            assertFalse("文案「$text」直出内部术语「$term」", text.contains(term, ignoreCase = false))
        }
    }

    @Test
    fun `占位卡 - L2确认文案含工具名与待确认语义`() {
        val copy = confirmPendingCopy("update_memory")
        assertTrue(copy.contains("update_memory"))
        assertTrue(copy.contains("待确认"))
        assertHumanReadable(copy)
    }

    @Test
    fun `占位卡 - 工具报错文案含暂停语义并指向排查卡`() {
        val copy = breakerPendingCopy()
        assertTrue(copy.contains("暂停"))
        assertTrue(copy.contains("排查卡"))
        assertHumanReadable(copy)
    }

    @Test
    fun `占位卡 - 敏感信息文案含待确认语义`() {
        val copy = fencePendingCopy()
        assertTrue(copy.contains("敏感信息"))
        assertTrue(copy.contains("待确认"))
        assertHumanReadable(copy)
    }

    @Test
    fun `占位卡 - 任务计划文案含待批准语义`() {
        val copy = planConfirmPendingCopy()
        assertTrue(copy.contains("待批准"))
        assertHumanReadable(copy)
    }

    @Test
    fun `删除确认 - 正文含会话标题与不可撤销警示`() {
        val copy = deleteSessionNotice("测试会话 A")
        assertTrue(copy.contains("测试会话 A"))
        assertTrue(copy.contains("不可撤销"))
        assertTrue(copy.contains("永久删除"))
    }

    @Test
    fun `删除确认 - 标题含引号包裹防歧义`() {
        val copy = deleteSessionNotice("我的会话")
        assertTrue(copy.startsWith("「我的会话」"))
    }

    // —— fmtTime（ConversationDrawer 元信息行）——

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `fmtTime - 今天显示 HH点mm`() {
        val now = Calendar.getInstance()
        val ms = at(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH), 9, 5)
        assertEquals("09:05", fmtTime(ms))
    }

    @Test
    fun `fmtTime - 跨天显示 月日 加 HH点mm`() {
        // 固定锚日期：1999-02-03 07:08，必不与运行日同天。
        assertEquals("2/3 07:08", fmtTime(at(1999, 2, 3, 7, 8)))
    }
}
