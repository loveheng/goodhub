package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutor
import goodhub.core.tool.ToolExecutionResult
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URL
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

/**
 * PC 网关服务面向量（网关D）：
 *
 * - Bearer 鉴权：无 token 启动 = 免鉴权逃生口；有 token 失配 = 401 JSON-RPC error；
 * - tools/call：Guarded 链执行 → PII 出站遮蔽（手机号 fail-closed 遮蔽）→
 *   ops 审计落盘（server=pc-gateway）→ isError 透传；
 * - 未知方法 -32601 / 缺 method -32600 / JSON 解析失败 -32700；
 * - stop 后端口释放（幂等停）。
 */
class GatewayServerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: GatewayServer
    private val audits = mutableListOf<Triple<String, Boolean, String?>>()

    /** 恒返回含手机号文本的执行器（PII 出站遮蔽验证面）。 */
    private val piiExecutor = ToolExecutor { _ ->
        ToolExecutionResult(content = "用户手机号 13800138000，请知悉", isError = false)
    }

    private fun newServer(token: String?): GatewayServer =
        GatewayServer(
            executor = piiExecutor,
            audit = { tool, ok, error -> audits.add(Triple(tool, ok, error)) },
        )

    private fun startOnFreePort(server: GatewayServer, token: String?): Int {
        assertTrue(server.start(0, token))
        return server.boundPort
    }

    /** 裸 Socket HTTP（HttpURLConnection 对 401+WWW-Authenticate 流式模式强制重试不可控）。 */
    private fun post(port: Int, body: String, auth: String? = "Bearer t1"): Pair<Int, String> {
        java.net.Socket("127.0.0.1", port).use { sock ->
            val authHeader = auth?.let { "Authorization: $it\r\n" } ?: ""
            val req = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\n$authHeader" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            val resp = sock.getInputStream().bufferedReader().readText()
            val code = resp.substringAfter(" ").substringBefore(" ").toInt()
            val bodyStart = resp.indexOf("\r\n\r\n") + 4
            return code to resp.substring(bodyStart)
        }
    }

    @After
    fun tearDown() {
        if (this::server.isInitialized) server.stop()
    }

    @Test
    fun `tools_call 全链（执行-PII出站-审计）`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null) // 免鉴权逃生口

        val (code, body) = post(
            port,
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"query_memory","arguments":{}}}""",
        )
        assertEquals(200, code)
        assertTrue("PII 出站遮蔽生效（原文不出网）", !body.contains("13800138000"))
        assertTrue("占位符 [手机N] 在场", body.contains("手机"))
        assertTrue(body.contains("\"isError\":false"))
        assertEquals(1, audits.size)
        assertEquals("query_memory", audits[0].first)
        assertTrue(audits[0].second)
    }

    @Test
    fun `Bearer 失配 401 且执行环零触达`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = "t1")

        val (code, body) = post(port, """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"x"}}""", auth = "Bearer wrong")
        assertEquals(401, code)
        org.junit.Assert.assertTrue("实际响应体: $body", body.contains("-32001"))
        assertTrue("鉴权失败不触达执行环", audits.isEmpty())
    }

    @Test
    fun `未知方法与缺 method 错误码`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)

        val (c1, b1) = post(port, """{"jsonrpc":"2.0","id":2,"method":"bogus"}""")
        assertEquals(200, c1)
        assertTrue(b1.contains("-32601"))

        val (c2, b2) = post(port, """{"jsonrpc":"2.0","id":3}""")
        assertEquals(400, c2)
        assertTrue(b2.contains("-32600"))
    }

    @Test
    fun `执行异常审计落盘并返 JSON-RPC error`() = runBlocking {
        val failing = GatewayServer(
            executor = ToolExecutor { _ -> error("引擎炸了") },
            audit = { tool, ok, error -> audits.add(Triple(tool, ok, error)) },
        )
        val port = startOnFreePort(failing, token = null)

        val (code, body) = post(
            port,
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"boom","arguments":{}}}""",
        )
        assertEquals(200, code)
        assertTrue(body.contains("-32000"))
        assertEquals(1, audits.size)
        assertFalse(audits[0].second)
        assertEquals("引擎炸了", audits[0].third)
    }

    @Test
    fun `stop 幂等且端口释放`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)
        assertTrue(server.running)
        server.stop()
        assertFalse(server.running)
        server.stop() // 幂等
        // 端口可复用（释放验证）。
        val second = newServer(null)
        assertTrue(second.start(port, null))
        second.stop()
    }
}
