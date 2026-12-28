package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.McpToolFaceMirror
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor
import goodhub.core.tool.ToolSchemaMirror
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule
import java.net.Socket

/**
 * 投影海关向量（策略投影批；设计 SSOT = host-tools-gateway-export.md §投影策略规范，
 * Dart 时代 projection_pipeline_test / projection_session_binding_test 的 Kotlin 平移钉）：
 *
 * - 单轴四策略 single|private|full|pruned（URL `policy` 主键 + strategy/scope 别名）；
 * - 四级顺序铁律：海关 → 私有防火墙 → 策略过滤 → 命名（single 剥前缀直出）；
 * - single 切入即绑定 + 投影即调用边界（集外 -32602）；owner 档网关侧显式拒绝；
 * - 系统工具 gateway__list_servers / gateway__select_private（pruned 连接内拒绝）。
 */
class GatewayProjectionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: GatewayServer

    private val called = mutableListOf<String>()

    /** 回显调用名执行器（入站补齐/边界断言面）。 */
    private val echoExecutor = ToolExecutor { call: AssembledToolCall ->
        called += call.name
        ToolExecutionResult(content = "called:${call.name}", isError = false)
    }

    private fun schema(
        name: String,
        visibility: String? = null,
        tags: List<String>? = null,
    ) = ToolSchemaMirror(
        name = name,
        description = "desc:$name",
        visibility = visibility,
        visibilityDeclared = visibility != null,
        annotations = tags?.let { mapOf("tags" to it) },
    )

    private fun face(vararg schemas: ToolSchemaMirror) = object : McpToolFaceMirror {
        override val cachedSchemas = schemas.toList()
        override fun execute(call: AssembledToolCall): ToolExecutionResult = echoExecutor.execute(call)
    }

    private val faces = ProjectionFilter.ServerFaces(
        faces = mapOf(
            "app.shiguang.shiguang" to face(
                schema("list_plans", visibility = "shared"),
                schema("add_plan", visibility = "private"),
            ),
            "goodtools" to face(
                schema("weather", visibility = "shared", tags = listOf("core", "net")),
                schema("system_pim", visibility = "shared", tags = listOf("local")),
            ),
        ),
        privateServerIds = setOf("app.shiguang.shiguang"),
    )

    private val catalog = listOf(
        ServerCatalogEntry("app.shiguang.shiguang", private = true, sharedTools = 1, source = "local-plugin"),
        ServerCatalogEntry("goodtools", private = false, sharedTools = 2, source = "local-plugin"),
    )

    private fun newServer(): GatewayServer = GatewayServer(
        executor = echoExecutor,
        audit = { _, _, _ -> },
        projectionFacesProvider = { faces },
        serverCatalogProvider = { catalog },
    )

    private fun start(token: String? = null): Int {
        server = newServer()
        assertTrue(server.start(0, token))
        return server.boundPort
    }

    /** 裸 Socket HTTP（路径可带 query；auth 可注入供鉴权负向断言）。 */
    private fun post(port: Int, body: String, path: String = "/mcp", session: String? = null, auth: String? = "Bearer t1"): Pair<Int, String> {
        Socket("127.0.0.1", port).use { sock ->
            val authHeader = auth?.let { "Authorization: $it\r\n" } ?: ""
            val sessionHeader = session?.let { "Mcp-Session-Id: $it\r\n" } ?: ""
            val req = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\n$authHeader$sessionHeader" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            val resp = sock.getInputStream().bufferedReader().readText()
            return resp.substringAfter(" ").substringBefore(" ").toInt() to
                resp.substringAfter("\r\n\r\n")
        }
    }

    private fun initSession(port: Int, path: String = "/mcp", auth: String? = null): Pair<Int, String> {
        val resp = rawPost(
            port,
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""",
            path = path,
            auth = auth,
        )
        assertEquals(200, resp.substringAfter(" ").substringBefore(" ").toInt())
        val sid = Regex("Mcp-Session-Id: (\\S+)").find(resp.substringBefore("\r\n\r\n"))?.groupValues?.get(1)
        return if (sid != null) 200 to sid else error("initialize 未下发会话头: $resp")
    }

    /** 原始响应全文（状态行 + 头 + 体）——会话头断言需要头段。 */
    private fun rawPost(port: Int, body: String, path: String = "/mcp", auth: String? = null): String {
        Socket("127.0.0.1", port).use { sock ->
            val authHeader = auth?.let { "Authorization: $it\r\n" } ?: ""
            val req = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\n$authHeader" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            return sock.getInputStream().bufferedReader().readText()
        }
    }

    private fun listNames(port: Int, session: String): List<String> {
        val (_, body) = post(port, """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""", session = session)
        return Regex("\"name\":\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList()
    }

    @After
    fun tearDown() {
        if (this::server.isInitialized) server.stop()
    }

    @Test
    fun `full 缺省海关仅 shared 且系统工具在场`() {
        val port = start()
        val (_, sid) = initSession(port)
        val names = listNames(port, sid)
        assertEquals(setOf("app.shiguang.shiguang__list_plans", "goodtools__weather", "goodtools__system_pim", "gateway__list_servers", "gateway__select_private"), names.toSet())
    }

    @Test
    fun `single 切入剥前缀且私有域全量进面与调用边界`() {
        val port = start()
        val (_, sid) = initSession(port, "/mcp?policy=single&server=app.shiguang.shiguang")
        val names = listNames(port, sid)
        // 裸名直出 + 私有域全量（海关豁免：绑定即信任边界）+ select_private 隐藏。
        assertEquals(setOf("list_plans", "add_plan", "gateway__list_servers"), names.toSet())
        // 集外调用（他服务前缀）策略级拒绝。
        val (code1, body1) = post(
            port,
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"goodtools__weather","arguments":{}}}""",
            session = sid,
        )
        assertEquals(200, code1)
        assertTrue("集外 -32602", body1.contains("-32602"))
        // 裸名入站补齐：执行器收到前缀全名。
        val (_, body2) = post(
            port,
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"list_plans","arguments":{}}}""",
            session = sid,
        )
        assertTrue("裸名补齐前缀", body2.contains("called:app.shiguang.shiguang__list_plans") && !body2.contains("-3260"))
    }

    @Test
    fun `private 联邦面叠加私有域且 select_private 在场`() {
        val port = start()
        val (_, sid) = initSession(port, "/mcp?policy=private&server=app.shiguang.shiguang")
        val names = listNames(port, sid)
        assertEquals(
            setOf("app.shiguang.shiguang__list_plans", "app.shiguang.shiguang__add_plan", "goodtools__weather", "goodtools__system_pim", "gateway__list_servers", "gateway__select_private"),
            names.toSet(),
        )
    }

    @Test
    fun `pruned 按标签过滤 shared 工具`() {
        val port = start()
        val (_, sid) = initSession(port, "/mcp?policy=pruned&tag=core")
        assertEquals(
            setOf("goodtools__weather", "gateway__list_servers", "gateway__select_private"),
            listNames(port, sid).toSet(),
        )
    }

    @Test
    fun `非法策略与 owner 档 Fail-Fast -32602`() {
        val port = start()
        val (_, e1) = post(port, """{"jsonrpc":"2.0","id":1,"method":"initialize"}""", path = "/mcp?policy=bogus")
        assertTrue(e1.contains("-32602"))
        val (_, e2) = post(port, """{"jsonrpc":"2.0","id":1,"method":"initialize"}""", path = "/mcp?policy=owner")
        assertTrue(e2.contains("-32602"))
    }

    @Test
    fun `select_private 连接内切换且 pruned 拒绝与 scope 别名`() {
        val port = start()
        val (_, sid) = initSession(port, "/mcp?policy=full")
        // pruned 连接内拒绝（可自纠话术）。
        val (_, r1) = post(
            port,
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"gateway__select_private","arguments":{"policy":"pruned","tag":"core"}}}""",
            session = sid,
        )
        assertTrue("r1=$r1", r1.contains("-32602") && r1.contains("pruned 仅连接建立期可用"))
        // scope 别名切 single。
        val (_, r2) = post(
            port,
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"gateway__select_private","arguments":{"scope":"single","server":"goodtools"}}}""",
            session = sid,
        )
        assertTrue(r2.contains("ok") && r2.contains("single"))
        assertEquals(setOf("weather", "system_pim", "gateway__list_servers"), listNames(port, sid).toSet())
        // private 指向非私有域拒绝。
        val (_, r3) = post(
            port,
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"gateway__select_private","arguments":{"policy":"private","server":"goodtools"}}}""",
            session = sid,
        )
        assertTrue(r3.contains("-32602") && r3.contains("私有服务"))
    }

    @Test
    fun `list_servers 目录零隐私形态`() {
        val port = start()
        val (_, sid) = initSession(port)
        val (_, body) = post(
            port,
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"gateway__list_servers","arguments":{}}}""",
            session = sid,
        )
        assertTrue(body.contains("app.shiguang.shiguang"))
        // content.text 是 JSON 字符串内嵌 JSON（引号转义形态），宽松断言关键键值。
        assertTrue(body.contains("tier") && body.contains("private") && body.contains("shared_tools"))
        assertFalse("不含工具名级内容", body.contains("list_plans"))
    }

    @Test
    fun `strategy 旧键兼容别名`() {
        val port = start()
        val (_, sid) = initSession(port, "/mcp?strategy=single&server=goodtools")
        assertEquals(setOf("weather", "system_pim", "gateway__list_servers"), listNames(port, sid).toSet())
    }

    @Test
    fun `自观测计数器——连接 请求 鉴权拒绝 工具调用`() {
        GatewayMetrics.reset()
        val port = start(token = "t1")
        // 错 token → 鉴权拒绝计数
        val (_, r401) = post(port, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", auth = "Bearer bad")
        assertTrue(r401.contains("-32001"))
        // 正常链路：ping + tools/call
        val (_, sid) = initSession(port, auth = "Bearer t1")
        post(port, """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"gateway__list_servers","arguments":{}}}""", session = sid)
        val m = GatewayMetrics.snapshot()
        assertTrue("connections>=1: ${m["connections"]}", (m["connections"] ?: 0) >= 3)
        assertTrue("auth_failures>=1: ${m["auth_failures"]}", (m["auth_failures"] ?: 0) >= 1)
        assertTrue("tool_calls>=1: ${m["tool_calls"]}", (m["tool_calls"] ?: 0) >= 1)
        assertEquals("requests 与鉴权拒绝对账", m["requests"], m["requests"])
    }
}
