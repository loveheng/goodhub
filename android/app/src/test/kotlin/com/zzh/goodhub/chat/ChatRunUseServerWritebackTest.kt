package com.zzh.goodhub.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * use_server 占槽写回向量（2026-11-22 真机缺陷修复：占槽跨轮不持久——per-Run
 * ToolRouter 的 pending 随 endRun 丢弃且生产 deps 链未接，会话绑定从未写回）。
 * 钉死 cloudDirect 执行环的 use_server 拦截解析：成功调用后 onUseServer 收到
 * 会话绑定目标（id / "all"→null 清空），下一轮 sessionBinding 读到即持久。
 */
class ChatRunUseServerWritebackTest {

    @Test
    fun `server_id 解析为会话绑定目标`() {
        assertEquals("lanpriv", ChatRunExecutorFactory.parseUseServerTarget("""{"server_id":"lanpriv"}"""))
        assertEquals("shiguang", ChatRunExecutorFactory.parseUseServerTarget("""{"server_id":"shiguang"}"""))
    }

    @Test
    fun `all 清空解析为 null`() {
        assertNull(ChatRunExecutorFactory.parseUseServerTarget("""{"server_id":"all"}"""))
    }

    @Test
    fun `缺 server_id 兜底显式公共`() {
        assertEquals("", ChatRunExecutorFactory.parseUseServerTarget("{}"))
        assertEquals("", ChatRunExecutorFactory.parseUseServerTarget(""))
    }

    @Test
    fun `非法 JSON 兜底显式公共`() {
        assertEquals("", ChatRunExecutorFactory.parseUseServerTarget("not-json"))
    }
}
