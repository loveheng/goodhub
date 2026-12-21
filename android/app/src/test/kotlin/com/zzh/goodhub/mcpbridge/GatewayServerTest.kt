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
import org.junit.Assert.assertNull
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

    /** 裸 Socket HTTP（HttpURLConnection 对 401+WWW-Authenticate 流式模式强制重试不可控）。
     *  ②：返回三元组（状态码 / 响应头 / 体）——会话头断言要用响应头段。 */
    private fun postFull(port: Int, body: String, auth: String? = "Bearer t1", session: String? = null): Triple<Int, String, String> {
        java.net.Socket("127.0.0.1", port).use { sock ->
            val authHeader = auth?.let { "Authorization: $it\r\n" } ?: ""
            val sessionHeader = session?.let { "Mcp-Session-Id: $it\r\n" } ?: ""
            val req = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\n$authHeader$sessionHeader" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            val resp = sock.getInputStream().bufferedReader().readText()
            val code = resp.substringAfter(" ").substringBefore(" ").toInt()
            val headerEnd = resp.indexOf("\r\n\r\n")
            val headers = resp.substring(0, headerEnd)
            val bodyStart = headerEnd + 4
            return Triple(code, headers, resp.substring(bodyStart))
        }
    }

    private fun post(port: Int, body: String, auth: String? = "Bearer t1"): Pair<Int, String> {
        val (code, _, bodyStr) = postFull(port, body, auth)
        return code to bodyStr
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
    fun `并发连接不被慢 tools_call 阻塞（④每连接一线程）`() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = GatewayServer(
            executor = ToolExecutor { _ ->
                gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                ToolExecutionResult(content = "slow", isError = false)
            },
            audit = { _, _, _ -> },
        )
        val port = startOnFreePort(slow, token = null)
        try {
            val worker = Thread {
                runCatching {
                    post(port, """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"slow","arguments":{}}}""")
                }
            }
            worker.start()
            Thread.sleep(500) // 让慢请求先占住一个处理线程
            val t0 = System.currentTimeMillis()
            val (code, body) = post(port, """{"jsonrpc":"2.0","id":0,"method":"ping","params":{}}""")
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("ping 应在慢执行期间即时返回（耗时 " + elapsed + " ms）", elapsed < 3000)
            assertEquals(200, code)
            assertTrue(body.contains("pong"))
            gate.countDown()
            worker.join(6000)
        } finally {
            slow.stop()
        }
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

    // —— initialize 握手（② conformance 适配批：标准 MCP 客户端首帧；撤即红）——

    @Test
    fun `initialize 回显协议版本与 tools 能力`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)

        val (code, body) = post(
            port,
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"conf","version":"0.1"}}}""",
        )
        assertEquals(200, code)
        assertTrue("协议版本原样回显: $body", body.contains("\"protocolVersion\":\"2025-06-18\""))
        assertTrue("tools 能力在场: $body", body.contains("\"tools\""))
        assertTrue("serverInfo 在场: $body", body.contains("serverInfo"))
        assertFalse("不得回 -32601: $body", body.contains("-32601"))
    }

    @Test
    fun `initialize 缺省版本回宿主常量且不依赖请求参数`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)

        val (code, body) = post(port, """{"jsonrpc":"2.0","id":2,"method":"initialize"}""")
        assertEquals(200, code)
        assertTrue("缺省回 MCP_PROTOCOL_VERSION: $body",
            body.contains("\"protocolVersion\":\"${goodhub.core.mcp.MCP_PROTOCOL_VERSION}\""))
    }

    @Test
    fun `initialized 通知帧空 result 不回错误`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)

        val (code, body) = post(port, """{"jsonrpc":"2.0","id":3,"method":"notifications/initialized"}""")
        assertEquals(200, code)
        assertFalse("通知帧不得回错误码: $body", body.contains("\"error\""))
    }

    @Test
    fun `serverInfo 注入位覆盖内置缺省`() = runBlocking {
        val custom = GatewayServer(
            executor = piiExecutor,
            audit = { _, _, _ -> },
            serverInfo = mapOf("name" to "goodhub-test", "version" to "9.9.9"),
        )
        val port = startOnFreePort(custom, token = null)
        val (_, body) = post(port, """{"jsonrpc":"2.0","id":4,"method":"initialize"}""")
        assertTrue("注入 serverInfo 生效: $body", body.contains("goodhub-test") && body.contains("9.9.9"))
        custom.stop()
    }

    // —— 会话面（② conformance 适配 + ③ 占槽持久：撤即红）——

    /** initialize 取会话 id（响应头 Mcp-Session-Id）。 */
    private fun initializeSession(port: Int): String {
        val (code, headers, body) = postFull(port, """{"jsonrpc":"2.0","id":0,"method":"initialize"}""")
        assertEquals(200, code)
        assertFalse("initialize 不得回错误: $body", body.contains("\"error\""))
        val sid = headers.lineSequence()
            .firstOrNull { it.startsWith("Mcp-Session-Id:") }
            ?.substringAfter(":")?.trim()
        assertTrue("initialize 必须下发 Mcp-Session-Id 头: headers=$headers", !sid.isNullOrEmpty())
        return sid!!
    }

    @Test
    fun `initialize 下发会话头且会话绑定可写读`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)
        val sid = initializeSession(port)
        // 会话在场：绑定读取得到（未占槽 = null 纯公共语义）。
        assertNull("未占槽会话绑定应为 null", server.sessionBinding(sid))
        server.stop()
        // C7：会话终 = 绑定终（stop 清会话表）。
        assertNull("stop 后会话应清", server.sessionBinding(sid))
    }

    @Test
    fun `带会话头的 tools_call 走会话级执行器`() = runBlocking {
        val seen = mutableListOf<String>()
        server = GatewayServer(
            executor = piiExecutor,
            audit = { _, _, _ -> },
            sessionExecutorProvider = { sid ->
                seen.add(sid)
                ToolExecutor { _ -> ToolExecutionResult(content = "session-exec", isError = false) }
            },
        )
        val port = startOnFreePort(server, token = null)
        val sid = initializeSession(port)
        val (code, _, body) = postFull(
            port,
            """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"x","arguments":{}}}""",
            session = sid,
        )
        assertEquals(200, code)
        assertTrue("会话级执行器应被消费: $body", body.contains("session-exec"))
        assertEquals(listOf(sid), seen)
    }

    @Test
    fun `use_server 占槽写回会话且后续请求读取一致`() = runBlocking {
        val slotReads = mutableListOf<String?>()
        server = GatewayServer(
            executor = piiExecutor,
            audit = { _, _, _ -> },
            sessionExecutorProvider = { sid ->
                slotReads.add(server.sessionBinding(sid))
                ToolExecutor { call ->
                    if (call.name == goodhub.core.tool.DiscoveryExecutor.USE_SERVER) {
                        ToolExecutionResult(content = "已切换私有域至 goodshare", isError = false)
                    } else {
                        ToolExecutionResult(content = "ok", isError = false)
                    }
                }
            },
        )
        val port = startOnFreePort(server, token = null)
        val sid = initializeSession(port)

        // 首请求：占槽（use_server goodshare）。
        postFull(port, """{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"use_server","arguments":{"server_id":"goodshare"}}}""", session = sid)
        assertEquals("占槽应写回会话", "goodshare", server.sessionBinding(sid))

        // 次请求：会话级执行器读到的绑定应与占槽一致（③ 核心断言）。
        postFull(port, """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"goodshare__list_items","arguments":{}}}""", session = sid)
        assertEquals("次请求会话绑定应持久（撤写回即红）", "goodshare", slotReads.last())

        // 清空槽位："all" → 显式公共（null 语义）。
        postFull(port, """{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"use_server","arguments":{"server_id":"all"}}}""", session = sid)
        assertNull("use_server(all) 应清空会话绑定", server.sessionBinding(sid))
    }

    @Test
    fun `无会话头请求回落无会话语义路径`() = runBlocking {
        var sessionExecCalls = 0
        server = GatewayServer(
            executor = piiExecutor,
            audit = { _, _, _ -> },
            sessionExecutorProvider = { _ ->
                sessionExecCalls++
                ToolExecutor { _ -> ToolExecutionResult(content = "session-exec", isError = false) }
            },
        )
        val port = startOnFreePort(server, token = null)
        // 不带会话头的 tools/call：既有的单帧 curl 客户端零破坏——走 executorProvider/executor。
        val (code, _, body) = postFull(port, """{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"x","arguments":{}}}""")
        assertEquals(200, code)
        assertFalse("无会话不得触达会话级执行器: $body", body.contains("session-exec"))
        assertEquals(0, sessionExecCalls)
    }

    @Test
    fun `会话级豁免集按会话隔离不跨会话提权`() = runBlocking {
        server = newServer(null)
        val port = startOnFreePort(server, token = null)
        val sidA = initializeSession(port)
        val sidB = initializeSession(port)
        val grantsA = server.sessionGrantsFor(sidA)
        val grantsB = server.sessionGrantsFor(sidB)
        grantsA.add("goodshare__write_thing")
        assertTrue("会话 A 豁免在场", "goodshare__write_thing" in grantsA)
        assertFalse("会话 B 不得继承会话 A 豁免（P0-B 教训）", "goodshare__write_thing" in grantsB)
        // 查无会话 = 空集（非法会话回落公共语义）。
        assertTrue("非法会话应得空集", server.sessionGrantsFor("gw-nonexistent").isEmpty())
    }
}
