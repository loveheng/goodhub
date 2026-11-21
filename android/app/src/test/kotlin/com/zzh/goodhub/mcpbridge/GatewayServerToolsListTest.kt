package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.ToolExecutor
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolSchemaMirror
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 网关 tools/list 投影向量（插件挂载批）：真面接通 + inputSchema 形状；撤即红。 */
class GatewayServerToolsListTest {

    private val noop = ToolExecutor { _ -> ToolExecutionResult(content = "", isError = false) }

    private fun startServer(tools: List<ToolSchemaMirror>): GatewayServer {
        val server = GatewayServer(
            executor = noop,
            audit = { _, _, _ -> },
            executorProvider = { noop },
            toolsProvider = { tools },
        )
        assertTrue(server.start(0, null))
        return server
    }

    private fun post(port: Int, body: String): Pair<Int, String> =
        java.net.Socket("127.0.0.1", port).use { sock ->
            val req = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
            sock.getOutputStream().write(req.toByteArray())
            val resp = sock.getInputStream().bufferedReader().readText()
            val code = resp.substringAfter(" ").substringBefore(" ").toInt()
            val bodyStart = resp.indexOf("\r\n\r\n") + 4
            code to resp.substring(bodyStart)
        }

    @Test
    fun `tools list serves real schemas`() {
        val server = startServer(
            listOf(
                ToolSchemaMirror(
                    name = "goodshare__toolB",
                    description = "B 工具",
                    parametersSchema = """{"type":"object","properties":{"q":{"type":"string"}}}""",
                    visibility = "shared",
                ),
                ToolSchemaMirror(name = "goodshare__toolA", description = "A", visibility = "private"),
            ),
        )
        try {
            val (code, body) = post(server.boundPort, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
            assertEquals(200, code)
            assertTrue(body.contains("goodshare__toolB"))
            assertTrue(body.contains("inputSchema"))
            assertTrue(body.contains("\"q\""))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `tools list without provider stays honest empty`() {
        val server = GatewayServer(executor = noop, audit = { _, _, _ -> })
        assertTrue(server.start(0, null))
        try {
            val (_, body) = post(server.boundPort, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
            assertFalse(body.contains("toolA"))
            assertTrue(body.contains("tools"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `多字节 UTF-8 请求体按字节读齐不超时`() {
        // 回归钉（T3.11 联调实证）：旧实现经 InputStreamReader 按「字符」凑
        // content-length 字节数，中文参数体恒差读 → 30s soTimeout 杀连接。
        val seen = mutableListOf<String>()
        val server = GatewayServer(
            executor = { call -> seen += call.argumentsJson; ToolExecutionResult(content = "ok", isError = false) },
            audit = { _, _, _ -> },
        )
        assertTrue(server.start(0, null))
        try {
            val call =
                """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"t","arguments":{"content":"写链重测 1121","title":"标题"}}}"""
            val bytes = call.toByteArray(Charsets.UTF_8)
            val resp = java.net.Socket("127.0.0.1", server.boundPort).use { sock ->
                sock.getOutputStream().write(
                    ("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(),
                )
                sock.getOutputStream().write(bytes)
                sock.getOutputStream().flush()
                sock.getInputStream().bufferedReader().readText()
            }
            assertTrue("resp=$resp", resp.contains("200"))
            assertEquals(1, seen.size)
            assertTrue(seen.single().contains("写链重测"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `executor provider consumed per request`() {
        var generation = 0
        val server = GatewayServer(
            executor = noop,
            audit = { _, _, _ -> },
            executorProvider = {
                ToolExecutor { _ ->
                    // 连字符标记（Gson HTML-safe 转义会写 '=' 为 \u003d，禁撞）
                    ToolExecutionResult(content = "gen-$generation", isError = false)
                }
            },
        )
        assertTrue(server.start(0, null))
        try {
            val call = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"x","arguments":{}}}"""
            val (_, body1) = post(server.boundPort, call)
            assertTrue("body1=$body1", body1.contains("gen-0"))
            generation = 1
            val (_, body2) = post(server.boundPort, call)
            assertTrue("body2=$body2", body2.contains("gen-1"))
        } finally {
            server.stop()
        }
    }
}
