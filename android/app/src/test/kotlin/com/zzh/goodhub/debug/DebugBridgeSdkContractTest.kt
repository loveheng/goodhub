package com.zzh.goodhub.debug

import com.appdebugbridge.DebugRouteRegistry
import com.appdebugbridge.action.DebugActions
import com.appdebugbridge.actions.ActionContract
import com.appdebugbridge.ui.ActionDriver
import com.appdebugbridge.ui.DebugNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * app-debug-bridge 0.5.2 → 0.5.5 宿主接入契约钉（JVM 纯单测，零 adb / 零真机）：
 *
 * 本仓装配依赖 SDK 的四个新增契约面——勾选态投影（0.5.3）、`wait_ui` / 布尔锚点
 * （0.5.4）、`backDispatcherProvider`（0.5.4，宿主已注入）、带参路由（0.5.4）。
 * 这些断言撤掉任一升级即编译失败或红测，防「只改版本号、能力未真正接上」的假升级。
 */
class DebugBridgeSdkContractTest {

    @Test
    fun `locators_勾选与可编辑是布尔硬过滤锚点`() {
        val checked = ActionContract.LOCATORS["checked"] as? Map<*, *>
        val editable = ActionContract.LOCATORS["editable"] as? Map<*, *>
        assertEquals("boolean", checked?.get("type"))
        assertEquals("boolean", editable?.get("type"))
    }

    @Test
    fun `wait_ui_契约在位且复用同一套锚点`() {
        assertTrue(ActionContract.BUILTIN_IDS.contains("wait_ui"))
        val spec = ActionContract.BUILTIN.first { it.id == "wait_ui" }
        val args = spec.argsSpec ?: error("wait_ui argsSpec 缺失")
        assertNotNull(args["timeoutMs"])
        assertNotNull(args["pollIntervalMs"])
        assertEquals("boolean", (args["checked"] as Map<*, *>)["type"])
    }

    @Test
    fun `debug_node_勾选关闭与无勾选语义严格区分`() {
        val off = DebugNode(key = "toggle", checked = false, toggleState = "off").toMap()
        assertEquals(false, off["checked"])
        assertEquals("off", off["toggleState"])
        assertFalse(DebugNode(key = "plain").toMap().containsKey("checked"))
    }

    @Test
    fun `route_registry_带参与无参白名单并存且参数透传`() {
        val calls = mutableListOf<Map<String, Any?>>()
        val registry = DebugRouteRegistry(
            builders = mapOf("home" to { calls += emptyMap() }),
            paramBuilders = mapOf("detail" to { args -> calls += args }),
        )
        assertTrue(registry.contains("home"))
        assertTrue(registry.contains("detail"))
        assertFalse(registry.contains("not_whitelisted"))
        assertEquals(setOf("home", "detail"), registry.pages.toSet())

        registry.builderFor("home")?.invoke()
        registry.builderForWithArgs("detail")?.invoke(mapOf("id" to "42"))
        assertEquals(listOf(emptyMap<String, Any?>(), mapOf("id" to "42")), calls)
    }

    @Test
    fun `debug_actions_接受宿主注入的back分发器端口`() {
        // 编译期钉：DebugActions 构造尾部新增 backDispatcherProvider 后，宿主装配的
        // 具名参数签名仍有效（0.5.2 上此测试直接编译失败）。
        val actions = DebugActions(
            rootProvider = { null },
            nodeProvider = { emptyList() },
            actionDriver = ActionDriver.COMPOSE_SEMANTICS,
            backDispatcherProvider = { null },
        )
        assertNotNull(actions)
    }
}
