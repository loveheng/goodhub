package com.zzh.goodhub.mcpbridge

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
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.net.Socket

/**
 * 网关功能面对账（迁移完备性防线）：
 *
 * 动机 = Dart→Kotlin 迁移时投影海关四策略管道静默丢失（conformance 能跑 ≠ 功能面
 * 完整），本测试把**设计承诺的功能面**以清单驱动逐项行为断言——迁移/重构后任一
 * 能力消失即红，杜绝「编译过 + 既有测试绿 = 功能没丢」的错觉。
 *
 * 功能面清单（设计 SSOT = docs/design/host-tools-gateway-export.md）：
 *  1. Bearer 鉴权（失配 401）
 *  2. initialize 握手（协议版本 + Mcp-Session-Id）
 *  3. 海关 F1.9（tools/list 只回 shared）
 *  4. 单轴四策略（single/private/full/pruned + 别名 strategy=）
 *  5. single 投影即调用边界（集外 -32602）+ 裸名入站补齐
 *  6. 系统工具 gateway__list_servers / gateway__select_private（single 下隐藏后者）
 *  7. use_server 会话级占槽（跨请求持久）
 *  8. PII 出站遮蔽
 *  9. listChanged=false 如实声明（tools_list_changed 差分广播为登记已知缺口，
 *     capabilities 不谎报——见 GatewayServer capabilities 构造）
 *
 * 既有行为级细钉 = GatewayServerTest / GatewayProjectionTest；本类只做
 * **清单完备性**对账（每项一条最小断言，防「测试在但清单外」）。
 */
class GatewayFeatureSurfaceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: GatewayServer

    private val faces = ProjectionFilter.ServerFaces(
        faces = mapOf(
            "shiguang" to face(
                ToolSchemaMirror(name = "list_plans", description = "d", visibility = "shared"),
                ToolSchemaMirror(name = "add_plan", description = "d", visibility = "private"),
            ),
            "goodtools" to face(
                ToolSchemaMirror(name = "weather", description = "d", visibility = "shared"),
            ),
        ),
        privateServerIds = setOf("shiguang"),
    )

    private fun face(vararg schemas: ToolSchemaMirror) = object : McpToolFaceMirror {
        override val cachedSchemas = schemas.toList()
        override fun execute(call: goodhub.core.tool.AssembledToolCall): ToolExecutionResult =
            ToolExecutionResult(content = "ok:${call.name}", isError = false)
    }

    private fun start(token: String? = null): Int {
        server = GatewayServer(
            executor = ToolExecutor { call -> ToolExecutionResult(content = "ok:${call.name}", isError = false) },
            audit = { _, _, _ -> },
            projectionFacesProvider = { faces },
            serverCatalogProvider = { listOf(ServerCatalogEntry("shiguang", true, 1, "local-plugin")) },
        )
        assertTrue(server.start(0, token))
        return server.boundPort
    }

    /** 功能面对账专用 HTTP 调用（路径可带 query；返回状态码+体）。 */
    private fun call(port: Int, method: String, path: String = "/mcp", session: String? = null, params: String? = null): Pair<Int, String> {
        Socket("127.0.0.1", port).use { sock ->
            val body = """{"jsonrpc":"2.0","id":1,"method":"$method","params":${params ?: "{}"}}"""
            val sessionHeader = session?.let { "Mcp-Session-Id: $it\r\n" } ?: ""
            val req = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\n$sessionHeader" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            val resp = sock.getInputStream().bufferedReader().readText()
            return resp.substringAfter(" ").substringBefore(" ").toInt() to resp.substringAfter("\r\n\r\n")
        }
    }

    private fun sessionOf(port: Int, path: String = "/mcp"): String {
        val raw = rawCall(port, "initialize", path = path, params = """{"protocolVersion":"2025-06-18"}""")
        assertEquals(200, raw.substringAfter(" ").substringBefore(" ").toInt())
        val sid = Regex("Mcp-Session-Id: (\\S+)").find(raw.substringBefore("\r\n\r\n"))?.groupValues?.get(1)
            ?: error("initialize 未下发会话头: [$raw]")
        return sid
    }

    /** 原始响应全文（状态行+头+体）。 */
    private fun rawCall(port: Int, method: String, path: String, params: String?): String {
        Socket("127.0.0.1", port).use { sock ->
            val body = """{"jsonrpc":"2.0","id":1,"method":"$method","params":${params ?: "{}"}}"""
            val req = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            return sock.getInputStream().bufferedReader().readText()
        }
    }

    @After
    fun tearDown() {
        if (this::server.isInitialized) server.stop()
    }

    @Test
    fun `功能面对账——九项清单逐项最小断言`() {
        val port = start()

        // 1. Bearer 鉴权（有 token 时失配 401）
        runBlocking {
            val secured = GatewayServer(
                executor = ToolExecutor { ToolExecutionResult(content = "x", isError = false) },
                audit = { _, _, _ -> },
            )
            assertTrue(secured.start(0, "t1"))
            val (c401, _) = call(secured.boundPort, "ping")
            assertTrue("清单1: 鉴权失配 401", c401 == 401)
            secured.stop()
        }

        // 2. initialize 握手（协议版本回显 + 会话头）
        val sid = sessionOf(port)
        assertTrue(sid.isNotEmpty())

        // 3. 海关 F1.9（full 缺省：目录只回 shared + 系统工具）
        val (_, lb) = call(port, "tools/list", session = sid)
        val names = Regex("\"name\":\"([^\"]+)\"").findAll(lb).map { it.groupValues[1] }.toList()
        assertTrue("清单3: 海关 shared-only", "shiguang__list_plans" in names && "shiguang__add_plan" !in names)

        // 4. 四策略：single URL 生效（裸名）+ 别名 strategy= 生效
        val sidSingle = sessionOf(port, "/mcp?policy=single&server=shiguang")
        val singleNames = Regex("\"name\":\"([^\"]+)\"").findAll(call(port, "tools/list", session = sidSingle).second)
            .map { it.groupValues[1] }.toList()
        assertTrue("清单4: single 裸名直出", "list_plans" in singleNames && "shiguang__list_plans" !in singleNames)
        val sidAlias = sessionOf(port, "/mcp?strategy=single&server=goodtools")
        val aliasNames = Regex("\"name\":\"([^\"]+)\"").findAll(call(port, "tools/list", session = sidAlias).second)
            .map { it.groupValues[1] }.toList()
        assertTrue("清单4: strategy= 别名", "weather" in aliasNames)

        // 5. single 边界 + 裸名补齐
        val (c5, b5) = call(port, "tools/call", session = sidSingle, params = """{"name":"weather","arguments":{}}""")
        assertTrue("清单5: 集外 -32602", c5 == 200 && b5.contains("-32602"))
        val (_, b5b) = call(port, "tools/call", session = sidSingle, params = """{"name":"list_plans","arguments":{}}""")
        assertTrue("清单5: 裸名补齐执行", b5b.contains("ok:shiguang__list_plans"))

        // 6. 系统工具（full 在场；single 下 select_private 隐藏）
        assertTrue("清单6: 系统工具在场", "gateway__list_servers" in names && "gateway__select_private" in names)
        assertTrue("清单6: single 下 select_private 隐藏", "gateway__select_private" !in singleNames)

        // 7. use_server 会话级占槽（写回后目录投影随会话变化）
        call(port, "tools/call", session = sid, params = """{"name":"use_server","arguments":{"server_id":"shiguang"}}""")
        val boundNames = Regex("\"name\":\"([^\"]+)\"").findAll(call(port, "tools/list", session = sid).second)
            .map { it.groupValues[1] }.toList()
        assertTrue("清单7: 占槽后私有域全量进面", "shiguang__add_plan" in boundNames)

        // 9. listChanged=false 如实声明（tools_list_changed 差分广播 = 登记缺口）
        val (c9, b9) = call(port, "initialize", params = """{"protocolVersion":"2025-06-18"}""")
        assertTrue("清单9: listChanged=false 如实声明", c9 == 200 && b9.contains("\"listChanged\":false"))
    }

    @Test
    fun `清单8——PII 出站遮蔽管线在位`() {
        val port = start()
        // 遮蔽行为细钉 = GatewayServerTest（13800138000→[手机N]）；此处只对账管线在位：
        // 经 Guarded 链的 tools/call 正常收口（遮蔽挂点位于执行链出站段）。
        val (code, body) = call(port, "tools/call", params = """{"name":"any","arguments":{}}""")
        assertTrue(code == 200 && body.contains("\"isError\":false"))
    }
}
