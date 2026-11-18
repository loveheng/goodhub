package goodhub.core.session

import goodhub.core.cloud.CloudChatMessage
import goodhub.core.cloud.UserMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * mcp_runtime 纯语义面向量对拍（P1｜18，向量候选以 Dart 源实现行为为锚，待
 * 人工过目固化）：会话状态机三态绑定 / transcript 全量替换 / 绑定回退链。
 */
class SessionVectorTest {
    private val msg: CloudChatMessage = UserMessage("t")

    // —— ConversationSession：transcript 全量替换语义 ——

    @Test
    fun session_replace_transcript_full_not_append() {
        val s = ConversationSession()
        val first = listOf<CloudChatMessage>(UserMessage("a"))
        val second = listOf<CloudChatMessage>(UserMessage("b"), UserMessage("c"))
        s.replaceTranscript(first)
        assertEquals(1, s.transcript.size)
        s.replaceTranscript(second) // 全量替换非 append——跨轮不翻倍
        assertEquals(2, s.transcript.size)
        assertTrue(s.transcript.all { it is UserMessage && it.content != "a" })
    }

    @Test
    fun session_private_binding_three_states() {
        val s = ConversationSession()
        assertNull(s.activePrivateServerId) // null = 未绑定（走回退链）
        s.bindPrivateServer("srv")
        assertEquals("srv", s.activePrivateServerId) // id = 锁定
        s.unbindToPublic() // '' = 曾绑定但显式回公共（不再回退）
        assertEquals("", s.activePrivateServerId)
        // 二态归并会丢「显式公共」：'' 与 null 必须可区分
        s.bindPrivateServer(null)
        assertNull(s.activePrivateServerId)
    }

    // —— 绑定回退链（resolveBinding 纯函数） ——

    private fun ep(id: String, isPrivate: Boolean, isDefault: Boolean = false) =
        EndpointMirror(id, isPrivate, isDefault)

    @Test
    fun resolve_binding_explicit_wins_including_empty() {
        val eps = listOf(ep("a", isPrivate = true))
        assertEquals("a", resolveBinding(eps, bound = "a"))
        // '' → null = 显式公共（不回退）
        assertNull(resolveBinding(eps, bound = ""))
    }

    @Test
    fun resolve_binding_default_private_beats_first_private() {
        val eps = listOf(
            ep("first", isPrivate = true),
            ep("pinned", isPrivate = true, isDefault = true), // 全局钉选优先（虽列后）
        )
        assertEquals("pinned", resolveBinding(eps))
        // 无钉选 → 首个 private
        assertEquals("first", resolveBinding(listOf(eps[0], ep("second", isPrivate = true))))
        // 无 private → null（纯公共）
        assertNull(resolveBinding(listOf(ep("pub", isPrivate = false), ep("pub2", isPrivate = false))))
        // 空端点表 → null
        assertNull(resolveBinding(emptyList()))
    }

    // —— ConnectionReport 三工厂 ——

    @Test
    fun connection_report_factories() {
        val d = ConnectionReport.disconnect(3)
        assertEquals(ConnectionReportKind.disconnect, d.kind)
        assertEquals(3, d.inFlightCancelled)
        assertEquals(0, d.droppedCount)
        val b = ConnectionReport.backlog(5)
        assertEquals(ConnectionReportKind.backlog, b.kind)
        assertEquals(5, b.droppedCount)
        assertEquals(0, b.inFlightCancelled)
        val u = ConnectionReport.resourceUpdated("res://x")
        assertEquals(ConnectionReportKind.resourceUpdated, u.kind)
        assertEquals("res://x", u.uri)
    }
}
