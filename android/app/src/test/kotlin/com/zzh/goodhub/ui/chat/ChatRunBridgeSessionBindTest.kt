package com.zzh.goodhub.ui.chat

import com.zzh.goodhub.chat.ChatSessionServiceKt
import goodhub.core.loop.AgentLoopEvent
import goodhub.core.plugin.LocalPluginInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 会话绑定面桥向量（会话接线批）：
 *
 * - 三态写回（Dart ConversationSession 语义镜像）：id=绑定 / ""=显式公共 /
 *   null=解除覆盖回钉选；
 * - 写回即保底落盘（快照 activePrivateServerId 往返）；
 * - 投影面：bound 透传 + 插件快照只读投影（titles 兜底 id）；
 * - 加载历史会话恢复绑定（adoptSnapshot → bindPrivateServer 闭环回归钉）；
 * - 服务缺席诚实降级（非假数据）。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class ChatRunBridgeSessionBindTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 恒空执行器（绑定面不触引擎）。 */
    private val emptyExecutor = object : ChatRunExecutor {
        override fun run(
            systemPrompt: String,
            userPrompt: String,
            sink: ChatStatusController,
        ): List<AgentLoopEvent> = emptyList()

        override fun abort() {}
    }

    /** 空扫描运行时（无插件环境：快照全空诚实投影；挂载语义归 runtime 测试面）。 */
    private fun emptyRuntime() = com.zzh.goodhub.mcpbridge.LocalPluginRuntime(
        scanner = object : com.zzh.goodhub.mcpbridge.PluginScanFace {
            override fun scan(): List<LocalPluginInfo> = emptyList()
        },
        trust = com.zzh.goodhub.mcpbridge.PluginTrustStore(
            object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
                val store = mutableMapOf<String, String>()
                override fun getString(key: String): String? = store[key]
                override fun putString(key: String, value: String) {
                    store[key] = value
                }
                override fun remove(key: String) {
                    store.remove(key)
                }
            },
        ),
        switches = com.zzh.goodhub.mcpbridge.PluginSwitchStore(
            object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
                val store = mutableMapOf<String, String>()
                override fun getString(key: String): String? = store[key]
                override fun putString(key: String, value: String) {
                    store[key] = value
                }
                override fun remove(key: String) {
                    store.remove(key)
                }
            },
        ),
        clientFactory = { error("空扫描不应建连") },
    )

    private fun newBridge(
        svc: ChatSessionServiceKt?,
        runtime: com.zzh.goodhub.mcpbridge.LocalPluginRuntime? = null,
    ): ChatRunBridge = ChatRunBridge(
        executor = emptyExecutor,
        sessionService = svc,
        pluginRuntime = runtime,
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    @Test
    fun `绑定三态写回内核并落盘往返`() = runBlocking {
        val svc = ChatSessionServiceKt(tmp.newFolder().absolutePath).apply { init() }
        val bridge = newBridge(svc, emptyRuntime())

        // 懒建会话（绑定写回路径含 persistIfAny——无当前会话早退口径）。
        svc.ensureCurrent("绑定测试")
        val id = svc.currentId!!

        // ① 绑定私有服务。
        assertTrue(bridge.bindSessionServer("goodshare", emptyList(), null))
        assertEquals("goodshare", svc.session.activePrivateServerId)
        // ② 显式公共（覆盖钉选）。
        assertTrue(bridge.bindSessionServer("", emptyList(), null))
        assertEquals("", svc.session.activePrivateServerId)
        // ③ 解除覆盖（回钉选默认）。
        assertTrue(bridge.bindSessionServer(null, emptyList(), null))
        assertNull(svc.session.activePrivateServerId)

        // 绑定态落盘往返（快照持久化 activePrivateServerId）。
        assertTrue(bridge.bindSessionServer("goodshare", emptyList(), "草稿"))
        val snap = svc.loadSnapshot(id)!!
        assertEquals("goodshare", snap.activePrivateServerId)
        assertEquals("草稿", snap.draft)
    }

    @Test
    fun `绑定投影透传与空快照诚实空集`() = runBlocking {
        val svc = ChatSessionServiceKt(tmp.newFolder().absolutePath).apply { init() }
        val bridge = newBridge(svc, emptyRuntime())
        svc.ensureCurrent("投影测试")

        assertTrue(bridge.bindSessionServer("goodshare", emptyList(), null))
        val ctx = bridge.sessionBindContext()!!
        assertEquals("bound 透传内核三态", "goodshare", ctx.bound)
        assertTrue("空扫描快照 → 插件选项诚实空集", ctx.plugins.isEmpty())
        assertNull("未钉选 → defaultId null", ctx.defaultId)
    }

    @Test
    fun `加载历史会话恢复绑定三态`() = runBlocking {
        val svc = ChatSessionServiceKt(tmp.newFolder().absolutePath).apply { init() }
        val bridge = newBridge(svc, emptyRuntime())
        svc.ensureCurrent("带绑定的会话")
        val id = svc.currentId!!
        svc.session.bindPrivateServer("goodshare")
        svc.persistIfAny(emptyList(), null)

        // 切走再切回：绑定经快照恢复（adoptSnapshot → bindPrivateServer 闭环）。
        bridge.newSession(emptyList(), null)
        bridge.loadSession(id, emptyList(), null)
        assertEquals("绑定随会话恢复", "goodshare", svc.session.activePrivateServerId)

        // 显式公共会话恢复（"" 非默认回退——三态镜像回归钉）。
        svc.session.bindPrivateServer("")
        svc.persistIfAny(emptyList(), null)
        bridge.newSession(emptyList(), null)
        bridge.loadSession(id, emptyList(), null)
        assertEquals("显式公共不回退钉选", "", svc.session.activePrivateServerId)
    }

    @Test
    fun `服务缺席绑定面诚实降级`() = runBlocking {
        val bridge = newBridge(null, emptyRuntime())
        assertFalse(bridge.bindSessionServer("goodshare", emptyList(), null))
        assertNull(bridge.sessionBindContext())
    }
}
