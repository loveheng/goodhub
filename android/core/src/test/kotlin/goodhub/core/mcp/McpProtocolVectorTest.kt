package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCP 协议族向量候选（P2｜1，源 = lib/mcp/json_rpc.dart / mcp_task_queue.dart /
 * server_capabilities.dart 实测行为锚定；待人工过目固化）。
 */
class McpProtocolVectorTest {

    // —— json_rpc：请求编码（id 计数器 + params 带入）——
    @Test
    fun jsonRpcRequestEncode() {
        val req = JsonRpcRequest("tools/list", notify = true)
        val el = JsonParser.parseString(req.encode().toString())
        assertTrue(el.asJsonObject.get("id") == null)
        assertEquals("tools/list", el.asJsonObject.get("method").asString)
        assertEquals("2.0", el.asJsonObject.get("jsonrpc").asString)
    }

    @Test
    fun jsonRpcRequestEncodeWithParamsAndId() {
        val req = JsonRpcRequest("tools/call", params = JsonObject().apply { addProperty("name", "claim_ai_task") })
        val el = JsonParser.parseString(req.encode().toString()).asJsonObject
        assertTrue(el.get("id").asInt > 0)
        assertEquals("claim_ai_task", el.get("params").asJsonObject.get("name").asString)
    }

    // —— json_rpc：响应解析（error 对象 / 宽松 id / 形状违规）——
    @Test
    fun jsonRpcResponseErrorObject() {
        val resp = JsonRpcResponse.parse(JsonParser.parseString("""{"error":{"code":-32000,"message":"no","data":{"x":1}},"id":"str-id"}"""))
        assertEquals(-32000, resp.error?.code)
        assertEquals("no", resp.error?.message)
        assertEquals("str-id", resp.id) // A02 宽松：string id 保留
    }

    @Test
    fun jsonRpcResponseIdLooseParsing() {
        // int id / string id / 畸形 id
        assertEquals(7, JsonRpcResponse.parse(JsonParser.parseString("""{"result":{},"id":7}""")).id)
        assertNull(JsonRpcResponse.parse(JsonParser.parseString("""{"result":{},"id":true}""")).id)
        assertNull(JsonRpcResponse.parse(JsonParser.parseString("""{"result":{}}""")).id)
    }

    @Test
    fun jsonRpcResponseMalformedErrorThrows() {
        assertFailsWith<McpProtocolException> {
            JsonRpcResponse.parse(JsonParser.parseString("""{"error":{"code":"not-int","message":"m"}}"""))
        }
        assertFailsWith<McpProtocolException> {
            JsonRpcResponse.parse(JsonParser.parseString("[]"))
        }
    }

    // —— server_capabilities：Tier 判定 + 字段缺省降级 ——
    @Test
    fun capabilitiesTier1AndSampling() {
        val caps = ServerCapabilities.parse(JsonParser.parseString(
            """{"protocolVersion":"2025-06-18","capabilities":{"tools":{},"prompts":{},"resources":{"subscribe":true},"sampling":{}},"serverInfo":{"name":"s","version":"1"}}"""
        ))
        assertTrue(caps.isTier1)
        assertTrue(caps.hasSampling)
        assertTrue(caps.hasSubscriptions)
        assertEquals("s", caps.serverName)
        assertEquals("1", caps.serverVersion)
    }

    @Test
    fun capabilitiesTier2DefaultDowngrade() {
        // 字段缺省 = 无该能力 = Polyfill 接管，不抛异常
        val caps = ServerCapabilities.parse(JsonParser.parseString("""{"capabilities":{"tools":{}}}"""))
        assertTrue(caps.isTier2)
        assertTrue(!caps.hasSampling)
        assertEquals("2025-06-18", caps.protocolVersion) // 缺省回退协议版本
    }

    @Test
    fun capabilitiesNonObjectThrows() {
        assertFailsWith<McpProtocolException> { ServerCapabilities.parse(JsonParser.parseString("[]")) }
    }

    // —— static summary：take(3) + 预算截断 + 自动生成标注 ——
    @Test
    fun staticSummaryTruncation() {
        val tools = List(5) { "tool$it" to "描述$it" }
        val s = buildStaticSummary(tools)
        assertTrue(s.startsWith("（自动生成）"))
        assertTrue(s.contains("tool2: 描述2"))
        assertTrue(!s.contains("tool3")) // take(3) 防越界
    }

    @Test
    fun staticSummaryEmptyDescriptionFallback() {
        val s = buildStaticSummary(listOf("t" to ""))
        assertTrue(s.contains("t: （无描述）"))
    }

    // —— mcp_task_queue：claim 载荷三分支 + W4 锚提取 ——
    @Test
    fun claimedTaskFullPayload() {
        val t = ClaimedTask.parse(JsonParser.parseString(
            """{"status":"claimed","task_id":"t1","item_id":"i1","task_action":"write","text":"正文","version":3,"human_tags":["a"],"block_key":"b"}"""
        ))
        assertEquals("t1", t.taskId)
        assertEquals(3, t.version)
        assertEquals(listOf("a"), t.humanTags)
        assertEquals("b", t.blockKey)
        assertTrue(!t.isIdle && !t.notFound)
    }

    @Test
    fun claimedTaskIdle() {
        val t = ClaimedTask.parse(JsonParser.parseString("""{"status":"idle"}"""))
        assertTrue(t.isIdle)
    }

    @Test
    fun claimedTaskNotFound() {
        val t = ClaimedTask.parse(JsonParser.parseString(
            """{"status":"not_found","task_id":"t1","item_id":"i1","task_action":"write","note":"gone"}"""
        ))
        assertTrue(t.notFound)
        assertEquals("gone", t.notFoundNote)
    }

    @Test
    fun claimedTaskViolationCarriesAnchors() {
        // W4：违约时尽力提取回写锚
        val e = assertFailsWith<McpProtocolException> {
            ClaimedTask.parse(JsonParser.parseString("""{"status":"claimed","task_id":"t1","item_id":"i1"}"""))
        }
        assertEquals("t1", e.taskId)
        assertEquals("i1", e.itemId)
        // 连锚都提取不到
        val e2 = assertFailsWith<McpProtocolException> { ClaimedTask.parse(JsonParser.parseString("null")) }
        assertNull(e2.taskId)
    }

    // —— mcp_task_queue：tools/call 信封 + 首块 JSON 解包 ——
    @Test
    fun taskQueueEnvelopeAndUnwrap() {
        var captured: JsonObject? = null
        val api = McpTaskQueueApi(object : McpClientFace {
            override fun negotiate(): JsonElement? = null
            override fun call(method: String, params: JsonObject?): JsonElement? {
                captured = params
                return JsonParser.parseString("""{"content":[{"type":"text","text":"{\"status\":\"claimed\",\"task_id\":\"t\",\"item_id\":\"i\",\"task_action\":\"a\",\"text\":\"x\",\"version\":1}"}]}""")
            }
            override fun close() {}
        })
        val t = api.claim()
        assertEquals("claim_ai_task", captured?.get("name")?.asString) // 裸名信封
        assertEquals("t", t.taskId)
    }

    @Test
    fun taskQueueNonJsonTextPassthrough() {
        val api = McpTaskQueueApi(object : McpClientFace {
            override fun negotiate(): JsonElement? = null
            override fun call(method: String, params: JsonObject?) = JsonParser.parseString("""{"content":[{"type":"text","text":"ok"}]}""")
            override fun close() {}
        })
        api.touch("t1") // 非 JSON 文本不炸，原样透传（void 消费）
    }

    @Test
    fun taskQueueApplyRequiresOutput() {
        val api = McpTaskQueueApi(object : McpClientFace {
            override fun negotiate(): JsonElement? = null
            override fun call(method: String, params: JsonObject?): JsonElement? = null
            override fun close() {}
        })
        assertFailsWith<McpProtocolException> {
            api.apply(ApplyPayload(taskId = "t", itemId = "i"))
        }
    }
}
