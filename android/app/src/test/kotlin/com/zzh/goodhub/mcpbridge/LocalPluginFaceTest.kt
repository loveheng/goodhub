package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonParser
import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpNetworkException
import goodhub.core.mcp.McpProtocolException
import goodhub.core.mcp.StreamTransportResponse
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import goodhub.core.tool.AssembledToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地插件工具面向量（插件挂载批）：tools/list 分页/契约违规/可见性与注解解析/
 * tools/call 内容信封提取/入参防御/异常回填，语义镜像 mcp_tool_face.dart。撤即红。
 */
class LocalPluginFaceTest {

    /** 脚本化传输（按 method 回罐头 JSON-RPC 响应）。 */
    private class ScriptedTransport(
        private val responder: (method: String, body: String) -> String,
        private val streamLines: ((method: String, body: String) -> List<String>)? = null,
    ) : TransportMirror {
        val sent = mutableListOf<String>()
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)

        override fun send(body: String): SyncTransportResponse {
            sent.add(body)
            return SyncTransportResponse(200, "application/json", responder(methodOf(body), body))
        }

        override fun sendStream(body: String): StreamTransportResponse {
            sent.add(body)
            val m = methodOf(body)
            val lines = streamLines?.invoke(m, body)
                ?: listOf("data: " + responder(m, body), "")
            return StreamTransportResponse(200, "text/event-stream", lines)
        }

        override fun close() {
            closed.set(true)
        }

        private fun methodOf(body: String): String = runCatching {
            JsonParser.parseString(body).asJsonObject.get("method")?.takeIf {
                it.isJsonPrimitive && it.asJsonPrimitive.isString
            }?.asString ?: ""
        }.getOrDefault("")
    }

    private fun clientOf(responder: (String, String) -> String): McpClientCore =
        McpClientCore(ScriptedTransport(responder))

    /** JSON-RPC 响应信封（McpClientCore 消费面 = 信封级）。 */
    private fun envelope(payload: String) = """{"jsonrpc":"2.0","id":0,"result":$payload}"""

    /** initialize 握手罐头（tools 能力，无 sampling）。 */
    private val initializeReply: (String, String) -> String = { method, _ ->
        when (method) {
            "initialize" -> envelope(
                """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"FakeSrv","version":"1.0"}}""",
            )
            else -> throw McpNetworkException("unexpected method $method")
        }
    }

    @Test
    fun `listTools paginates by nextCursor`() {
        var page = 0
        val transport = ScriptedTransport({ method, body ->
            assertEquals("tools/list", method)
            if (body.contains("\"cursor\"")) {
                page = 2
                envelope("""{"tools":[{"name":"toolB","description":"B"}]}""")
            } else {
                page = 1
                envelope("""{"tools":[{"name":"toolA","description":"A"}],"nextCursor":"c2"}""")
            }
        })
        val face = LocalPluginFace("goodshare", McpClientCore(transport))
        face.listTools()
        assertEquals(2, page)
        assertEquals(listOf("toolA", "toolB"), face.cachedSchemas.map { it.name })
    }

    @Test(expected = McpProtocolException::class)
    fun `tool entry missing name is contract violation`() {
        val face = LocalPluginFace(
            "s",
            clientOf({ method, _ ->
                if (method == "initialize") initializeReply(method, "")
                else envelope("""{"tools":[{"description":"无名字"}]}""")
            }),
        )
        face.listTools()
    }

    @Test
    fun `visibility and annotations parsed from meta`() {
        val face = LocalPluginFace(
            "s",
            clientOf({ method, _ ->
                when (method) {
                    "initialize" -> initializeReply(method, "")
                    else -> envelope(
                        """{"tools":[
                        {"name":"t1","description":"d","_meta":{"goodhub":{"visibility":"shared"}},"annotations":{"readOnlyHint":false}},
                        {"name":"t2","description":"d"},
                        {"name":"t3","description":"d","_meta":{"goodhub":{"visibility":"weird"}}}
                    ]}""",
                    )
                }
            }),
        )
        face.listTools()
        assertEquals("shared", face.cachedSchemas[0].visibility)
        assertEquals(mapOf<String, Any?>("readOnlyHint" to false), face.cachedSchemas[0].annotations)
        assertEquals("private", face.cachedSchemas[1].visibility) // 缺失即 private
        assertEquals("private", face.cachedSchemas[2].visibility) // 未知取值保守归 private
    }

    @Test
    fun `execute extracts text content envelope`() {
        val face = LocalPluginFace(
            "goodshare",
            clientOf({ method, _ ->
                when (method) {
                    "initialize" -> initializeReply(method, "")
                    else -> envelope("""{"content":[{"type":"text","text":"A"},{"type":"text","text":"B"}],"isError":false}""")
                }
            }),
        )
        val r = face.execute(AssembledToolCall("c1", "toolA", """{"q":1}"""))
        assertFalse(r.isError)
        assertEquals("A\nB", r.content)
    }

    @Test
    fun `execute maps isError and empty content`() {
        val face = LocalPluginFace(
            "goodshare",
            clientOf({ method, _ ->
                when (method) {
                    "initialize" -> initializeReply(method, "")
                    else -> envelope("""{"content":[],"isError":true}""")
                }
            }),
        )
        val r = face.execute(AssembledToolCall("c1", "toolA", "{}"))
        assertTrue(r.isError)
        assertEquals("(工具无文本内容返回)", r.content)
    }

    @Test
    fun `broken arguments json degrades to isError`() {
        val face = LocalPluginFace(
            "s",
            clientOf({ method, _ ->
                if (method == "initialize") initializeReply(method, "") else envelope("""{"content":[],"isError":false}""")
            }),
        )
        val r = face.execute(AssembledToolCall("c1", "toolA", "{bad json"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("工具入参 JSON 损坏"))
    }

    @Test
    fun `non-object arguments rejected`() {
        val face = LocalPluginFace(
            "s",
            clientOf({ method, _ ->
                if (method == "initialize") initializeReply(method, "") else envelope("""{"content":[],"isError":false}""")
            }),
        )
        val r = face.execute(AssembledToolCall("c1", "toolA", "[1,2]"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("必须是 JSON object"))
    }

    @Test
    fun `mcp exception degrades to isError not throw`() {
        val face = LocalPluginFace(
            "goodshare",
            clientOf({ method, _ ->
                when (method) {
                    "initialize" -> initializeReply(method, "")
                    else -> throw McpNetworkException("plugin died")
                }
            }),
        )
        val r = face.execute(AssembledToolCall("c1", "toolA", "{}"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("工具执行失败"))
    }

    @Test
    fun `progress listener receives frames on stream path`() {
        val face = LocalPluginFace(
            "goodshare",
            McpClientCore(
                ScriptedTransport(
                    responder = { method, _ ->
                        when (method) {
                            "initialize" -> initializeReply(method, "")
                            else -> envelope("""{"content":[{"type":"text","text":"done"}],"isError":false}""")
                        }
                    },
                    streamLines = { method, body ->
                        assertEquals("tools/call", method)
                        // 进度帧在终帧前到达（SSE 行序承载即达语义；空行断帧）
                        listOf(
                            """data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":50,"total":100}}""",
                            "",
                            envelope("""{"content":[{"type":"text","text":"done"}],"isError":false}""").let { "data: $it" },
                            "",
                        )
                    },
                ),
            ),
        )
        val seen = mutableListOf<Triple<Double, Double?, String?>>()
        val listener = ProgressCallback { tool, progress, total, message ->
            assertEquals("toolA", tool)
            seen.add(Triple(progress, total, message))
        }
        face.addProgressListener(listener)
        val r = face.execute(AssembledToolCall("c1", "toolA", "{}"))
        assertFalse(r.isError)
        assertEquals(listOf(Triple(50.0, 100.0, null)), seen)
        face.removeProgressListener(listener)
    }

    @Test
    fun `ops audit receives outcome`() {
        val audits = mutableListOf<Triple<String, Boolean, String?>>()
        val face = LocalPluginFace(
            "goodshare",
            clientOf({ method, _ ->
                when (method) {
                    "initialize" -> initializeReply(method, "")
                    else -> envelope("""{"content":[{"type":"text","text":"ok"}],"isError":false}""")
                }
            }),
            opsAudit = { tool, ok, error -> audits.add(Triple(tool, ok, error)) },
        )
        face.execute(AssembledToolCall("c1", "toolA", "{}"))
        assertEquals(listOf(Triple("toolA", true, null)), audits)
    }
}
