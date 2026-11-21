package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.ServerEndpoint
import goodhub.core.mcp.ServerPrivacyTier
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 远程端点目录存储桥向量（接线③ R1；语义源 server_endpoints.dart
 * ServerEndpointStore，契约镜像）：JSON 往返 / 损坏空目录 / 安全键域 / 坏条目跳过。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class ServerEndpointStoreBridgeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class MemSecure : SecureKeyValue {
        val store = mutableMapOf<String, String>()
        override fun read(key: String): String? = store[key]
        override fun write(key: String, value: String) {
            store[key] = value
        }
        override fun delete(key: String) {
            store.remove(key)
        }
    }

    private fun ep(
        id: String = "srv_1",
        name: String = "我的服务",
        tier: ServerPrivacyTier = ServerPrivacyTier.PRIVATE,
        enabled: Boolean = true,
    ) = ServerEndpoint(id = id, name = name, endpoint = "http://192.168.1.10:8765/mcp", tier = tier, enabled = enabled)

    @Test
    fun `目录往返含分层与挂载位`() {
        val dir = tmp.newFolder()
        val b = ServerEndpointStoreBridge(File(dir, "mcp_servers.json"), MemSecure())
        b.save(listOf(ep(), ep(id = "srv_2", tier = ServerPrivacyTier.PUBLIC, enabled = false)))
        val loaded = b.load()
        assertEquals(2, loaded.size)
        assertEquals(ServerPrivacyTier.PRIVATE, loaded[0].tier)
        assertTrue(loaded[0].enabled)
        assertEquals(ServerPrivacyTier.PUBLIC, loaded[1].tier)
        assertFalse("卸载态往返（配置保留）", loaded[1].enabled)
    }

    @Test
    fun `损坏文件按空目录且不炸`() {
        val f = File(tmp.newFolder(), "bad.json")
        val b = ServerEndpointStoreBridge(f, MemSecure())
        // 缺失文件 = 空目录。
        assertTrue(b.load().isEmpty())
        // 损坏 JSON = 空目录（宁空勿炸，不抛穿）。
        f.writeText("{not-json")
        assertTrue(b.load().isEmpty())
        // 根非数组 = 空目录。
        f.writeText("""{"a":1}""")
        assertTrue(b.load().isEmpty())
    }

    @Test
    fun `坏条目跳过不拖垮整表`() {
        val f = File(tmp.newFolder(), "mixed.json")
        val b = ServerEndpointStoreBridge(f, MemSecure())
        f.writeText(
            """[{"id":"","name":"x","endpoint":"http://a/mcp"},{"id":"ok","name":"OK","endpoint":"http://b/mcp"},"junk"]""",
        )
        val loaded = b.load()
        assertEquals("坏条目跳过，好条目保留", 1, loaded.size)
        assertEquals("ok", loaded[0].id)
    }

    @Test
    fun `令牌走安全键域且 null 删除`() {
        val dir = tmp.newFolder()
        val secure = MemSecure()
        val b = ServerEndpointStoreBridge(File(dir, "mcp_servers.json"), secure)
        b.setApiKey("srv_1", "sk-abc")
        assertEquals("键域 mcpserver.key.<id> 单源", "sk-abc", secure.store[ServerEndpointStoreBridge.keyFor("srv_1")])
        assertEquals("sk-abc", b.apiKey("srv_1"))
        // null / 空串 = 删除（Dart setApiKey 语义镜像）。
        b.setApiKey("srv_1", null)
        assertFalse(secure.store.containsKey(ServerEndpointStoreBridge.keyFor("srv_1")))
        assertNull(b.apiKey("srv_1"))
        // 配置文件不含密钥明文（F1.12：JSON 只存 hasKey 布尔）。
        b.setApiKey("srv_1", "sk-abc")
        b.save(listOf(ep()))
        val raw = File(dir, "mcp_servers.json").readText()
        assertFalse("密钥明文禁入配置文件", raw.contains("sk-abc"))
        assertTrue("存档只承载 hasKey 布尔位", raw.contains("\"hasKey\""))
    }
}
