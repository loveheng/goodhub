package goodhub.core.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 路由/探活/elicitation 族向量候选（P2｜1，源 = lib/mcp/tool_router.dart /
 * server_probe.dart / elicitation.dart / tool_visibility.dart 实测行为锚定；
 * 待人工过目固化）。
 */
class ToolRouterProbeVectorTest {

    private fun clientWithTools(vararg tools: String) = object : McpClientFace {
        override fun negotiate() = null
        override fun call(method: String, params: JsonObject?) = JsonParser.parseString(
            """{"tools":[${tools.joinToString(",") { """{"name":"$it","description":"d"}""" }}]}"""
        )
        override fun close() {}
    }

    private fun mounted(vararg tools: String, serverId: String = "srv") = ToolRouter().apply {
        mount(clientWithTools(*tools), serverId)
    }

    // —— 海关规则：_meta.goodhub.visibility 缺失即私有，不进共享目录 ——
    @Test
    fun customsDefaultDeny() {
        val r = mounted("a", "b")
        assertTrue(r.catalog.isEmpty()) // 未打标全量归 private，目录为空
    }

    @Test
    fun customsSharedCollected() {
        val router = ToolRouter()
        val client = object : McpClientFace {
            override fun negotiate() = null
            override fun call(method: String, params: JsonObject?) = JsonParser.parseString(
                """{"tools":[
                    {"name":"pub","description":"d","_meta":{"goodhub":{"visibility":"shared"}}},
                    {"name":"priv","description":"d","_meta":{"goodhub":{"visibility":"private"}}}
                ]}"""
            )
            override fun close() {}
        }
        router.mount(client, "srv")
        assertEquals(listOf("srv__pub"), router.catalog)
        assertEquals("pub", router.lookup("srv__pub")?.name)
        assertNull(router.lookup("srv__priv"))
    }

    @Test
    fun customsUnknownValuePrivate() {
        // 取值未知 → private（未知取值不为 shared 即不放大暴露面）
        // 大小写归一（trim+lowercase）后匹配 shared——与 Dart 源一致
        assertEquals(ToolVisibility.SHARED, parseToolVisibility(JsonParser.parseString("""{"goodhub":{"visibility":"SHARED"}}""")))
        assertEquals(ToolVisibility.PRIVATE, parseToolVisibility(JsonParser.parseString("""{"goodhub":"junk"}""")))
        assertEquals(ToolVisibility.SHARED, parseToolVisibility(JsonParser.parseString("""{"goodhub":{"visibility":"shared"}}""")))
        assertEquals(ToolVisibility.PRIVATE, parseToolVisibility(JsonParser.parseString("""{"goodhub":{"visibility":"other"}}""")))
    }

    @Test
    fun mountRejectsBadServerIdAndCollision() {
        val r = ToolRouter()
        assertFailsWith<McpProtocolException> { r.mount(clientWithTools("t"), "") }
        assertFailsWith<McpProtocolException> { r.mount(clientWithTools("t"), "a__b") }
        // 命名空间撞车
        val shared = """{"name":"t","description":"d","_meta":{"goodhub":{"visibility":"shared"}}}"""
        val c = object : McpClientFace {
            override fun negotiate() = null
            override fun call(method: String, params: JsonObject?) = JsonParser.parseString("""{"tools":[$shared]}""")
            override fun close() {}
        }
        r.mount(c, "s1")
        assertFailsWith<McpProtocolException> { r.mount(c, "s1") }
    }

    @Test
    fun toolNameForbidsNamespaceSeparator() {
        val e = assertFailsWith<McpProtocolException> {
            McpTool.parse(JsonParser.parseString("""{"name":"x__y","description":"d"}""").asJsonObject)
        }
        assertTrue(e.message!!.contains("namespace separator"))
    }

    @Test
    fun unmountRemovesNamespace() {
        val router = ToolRouter()
        val client = object : McpClientFace {
            override fun negotiate() = null
            override fun call(method: String, params: JsonObject?) = JsonParser.parseString(
                """{"tools":[{"name":"t","description":"d","_meta":{"goodhub":{"visibility":"shared"}}}]}"""
            )
            override fun close() {}
        }
        router.mount(client, "s1")
        router.mount(client, "s2")
        router.unmount("s1")
        assertEquals(listOf("s2__t"), router.catalog)
        router.unmount("s2")
        assertTrue(router.catalog.isEmpty())
    }

    // —— server_probe：三分支观测 ——
    @Test
    fun probeOnlineWithToolCount() {
        val p = ServerProber(McpClientFactory { _, _ ->
            object : McpClientFace {
                override fun negotiate() = JsonParser.parseString("{}")
                override fun call(method: String, params: JsonObject?) = JsonParser.parseString("""{"tools":[{},{},{}]}""")
                override fun close() {}
            }
        })
        val r = p.probe("http://x")
        assertTrue(r.online)
        assertEquals(3, r.toolCount)
        assertTrue(r.latencyMs != null)
    }

    @Test
    fun probeAuthDeniedVsOffline() {
        val denied = ServerProber(McpClientFactory { _, _ ->
            object : McpClientFace {
                override fun negotiate(): Nothing = throw McpNetworkException("401", statusCode = 401)
                override fun call(method: String, params: JsonObject?): Nothing = throw IllegalStateException()
                override fun close() {}
            }
        }).probe("http://x")
        assertTrue(denied.authDenied) // 待授权 Rose，禁与离线混灰阶
        assertTrue(!denied.online)

        val offline = ServerProber(McpClientFactory { _, _ ->
            object : McpClientFace {
                override fun negotiate(): Nothing = throw McpNetworkException("refused", statusCode = null)
                override fun call(method: String, params: JsonObject?): Nothing = throw IllegalStateException()
                override fun close() {}
            }
        }).probe("http://x")
        assertTrue(!offline.authDenied && !offline.online) // 离线，非待授权
    }

    @Test
    fun probeShapeAnomalyStillOnline() {
        // 握手已通、tools/list 形状异常 → 在线但工具数不可知（观测留痕不假报）
        val r = ServerProber(McpClientFactory { _, _ ->
            object : McpClientFace {
                override fun negotiate() = JsonParser.parseString("{}")
                override fun call(method: String, params: JsonObject?) = JsonParser.parseString("""{"nope":1}""")
                override fun close() {}
            }
        }).probe("http://x")
        assertTrue(r.online)
        assertNull(r.toolCount)
        assertTrue(r.error != null)
    }

    // —— elicitation：字段解析 + 应答形状 ——
    @Test
    fun elicitationFieldParsing() {
        val req = ElicitationRequest.fromParams(JsonParser.parseString(
            """{"message":"确认？","requestedSchema":{"properties":{
                "name":{"type":"string","title":"姓名"},
                "age":{"type":"integer"},
                "color":{"type":"string","enum":["red","blue"]}
            },"required":["name"]}}"""
        ))
        assertEquals(3, req.fields.size)
        assertTrue(req.fields.first { it.name == "age" }.isNumeric)
        assertEquals(listOf("red", "blue"), req.fields.first { it.name == "color" }.enumValues)
        assertEquals(setOf("name"), req.required)
    }

    @Test
    fun elicitationAnswerShapes() {
        val accept = ElicitationAnswer.accept(JsonObject().apply { addProperty("name", "x") }).toResult()
        assertEquals("accept", accept.get("action").asString)
        assertEquals("decline", ElicitationAnswer.decline("no").toResult().get("action").asString)
        assertEquals("no", ElicitationAnswer.decline("no").toResult().get("reason").asString)
    }

    @Test
    fun elicitationMissingParamsThrows() {
        val e = assertFailsWith<McpRpcException> { ElicitationRequest.fromParams(JsonParser.parseString("{}")) }
        assertEquals(-32602, e.code)
    }
}
