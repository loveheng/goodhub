package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpNetworkException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 本地插件 Binder 传输向量（插件挂载批）：状态机/挂起队列/冷启动超时/_async
 * 终帧等待/事件路由三分/死亡收敛/rebind，语义镜像旧 HostTransport +
 * binder_transport.dart。撤传输规则即红。
 */
class LocalPluginTransportTest {

    private class FakeChannel(
        private val responder: (String) -> String,
    ) : McpChannelFace {
        val answered = mutableListOf<String>()
        override fun call(requestJson: String): String = responder(requestJson)
        override fun answerReverse(responseJson: String) {
            answered.add(responseJson)
        }
    }

    private class FakeBinderOps : BinderOps {
        var onEvent: ((String) -> Unit)? = null
        var onReadyCb: ((McpChannelFace) -> Unit)? = null
        var onDisconnectedCb: (() -> Unit)? = null
        var bindCount = 0
        var unbindCount = 0

        /** connect 先于 bind 的挂起通道（bind 时冲正，覆盖冷启动时序）。 */
        private var pendingChannel: McpChannelFace? = null

        override fun bind(
            onEvent: (String) -> Unit,
            onReady: (McpChannelFace) -> Unit,
            onDisconnected: () -> Unit,
        ) {
            bindCount++
            this.onEvent = onEvent
            this.onReadyCb = onReady
            this.onDisconnectedCb = onDisconnected
            pendingChannel?.let { onReady(it) }
        }

        override fun unbind() {
            unbindCount++
        }

        fun connect(channel: McpChannelFace) {
            pendingChannel = channel
            onReadyCb?.invoke(channel)
        }

        fun die() {
            onDisconnectedCb?.invoke()
        }
    }

    private fun newTransport(
        ops: FakeBinderOps,
        coldStart: Long = 200,
        asyncTerminal: Long = 500,
    ) = LocalPluginTransport(
        transportId = "local:p_s1",
        binderOps = ops,
        coldStartTimeoutMs = coldStart,
        asyncTerminalTimeoutMs = asyncTerminal,
        reconnectBaseDelayMs = 10,
    )

    @Test
    fun `sync call roundtrip`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        ops.connect(FakeChannel { """{"jsonrpc":"2.0","id":1,"result":{"ok":true}}""" })
        val resp = transport.send("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        assertEquals(200, resp.statusCode)
        assertTrue(resp.body.contains("\"ok\":true"))
    }

    @Test
    fun `pending queue flush on connect`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        val result = java.util.concurrent.CompletableFuture<goodhub.core.mcp.SyncTransportResponse>()
        Thread {
            runCatching { result.complete(transport.send("""{"jsonrpc":"2.0","id":7,"method":"initialize"}""" )) }
                .onFailure { result.completeExceptionally(it) }
        }.start()
        Thread.sleep(50) // 请求已入队（CONNECTING）
        ops.connect(FakeChannel { """{"jsonrpc":"2.0","id":7,"result":{"connected":true}}""" })
        val resp = result.get(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(resp.body.contains("connected"))
    }

    @Test
    fun `cold start timeout fails pending`() {
        val ops = FakeBinderOps() // 永不 connect
        val transport = newTransport(ops, coldStart = 150)
        try {
            transport.send("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""")
            fail("冷启动超时必须抛错")
        } catch (e: Exception) {
            assertTrue(e.message!!.contains("cold-start timeout"))
        }
    }

    @Test
    fun `async placeholder waits terminal frame`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        // responder 内先推终帧再回占位——覆盖「占位前注册 completer」的竞态窗口。
        ops.connect(FakeChannel { body ->
            if (body.contains("tools/call")) {
                ops.onEvent?.invoke("""{"jsonrpc":"2.0","id":9,"result":{"final":"done"}}""")
                """{"jsonrpc":"2.0","id":9,"result":{"_async":true}}"""
            } else {
                """{"jsonrpc":"2.0","id":0,"result":{}}"""
            }
        })
        val resp = transport.send("""{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{}}""")
        assertTrue(resp.body.contains("\"final\":\"done\""))
        assertTrue(!resp.body.contains("_async"))
    }

    @Test
    fun `async terminal timeout fails fast`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops, asyncTerminal = 150)
        ops.connect(FakeChannel { body ->
            if (body.contains("tools/call")) {
                // 占位后永不推终帧（插件死亡/漏推场景）
                """{"jsonrpc":"2.0","id":3,"result":{"_async":true}}"""
            } else {
                """{"jsonrpc":"2.0","id":0,"result":{}}"""
            }
        })
        try {
            transport.send("""{"jsonrpc":"2.0","id":3,"method":"tools/call"}""")
            fail("_async 终帧超时必须抛错")
        } catch (e: McpNetworkException) {
            assertTrue(e.message!!.contains("终帧超时"))
        }
    }

    @Test
    fun `string id terminal matching`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        ops.connect(FakeChannel { body ->
            if (body.contains("tools/call")) {
                ops.onEvent?.invoke("""{"jsonrpc":"2.0","id":"abc","result":{"ok":1}}""")
                """{"jsonrpc":"2.0","id":"abc","result":{"_async":true}}"""
            } else {
                """{"jsonrpc":"2.0","id":"x","result":{}}"""
            }
        })
        val resp = transport.send("""{"jsonrpc":"2.0","id":"abc","method":"tools/call"}""")
        assertTrue(resp.body.contains("\"ok\":1"))
    }

    @Test
    fun `sendStream carries progress then terminal`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        ops.connect(FakeChannel { body ->
            if (body.contains("tools/call")) {
                ops.onEvent?.invoke(
                    """{"jsonrpc":"2.0","method":"notifications/progress","params":{"progressToken":"t9","progress":50,"total":100}}""",
                )
                ops.onEvent?.invoke("""{"jsonrpc":"2.0","id":5,"result":{"done":true}}""")
                """{"jsonrpc":"2.0","id":5,"result":{"_async":true}}"""
            } else {
                """{"jsonrpc":"2.0","id":0,"result":{}}"""
            }
        })
        val resp = transport.sendStream(
            """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"_meta":{"progressToken":"t9"}}}""",
        )
        assertEquals("text/event-stream", resp.contentType)
        assertTrue(resp.lines.any { it.contains("notifications/progress") })
        assertTrue(resp.lines.any { it.contains("\"done\":true") })
    }

    @Test
    fun `reverse request answered via handler`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops).apply {
            reverseHandler = { method, id, params ->
                assertEquals("sampling/createMessage", method)
                assertEquals("r1", id)
                com.google.gson.JsonObject().apply { addProperty("role", "assistant") }
            }
        }
        val channel = FakeChannel { """{"jsonrpc":"2.0","id":0,"result":{}}""" }
        ops.connect(channel)
        transport.send("""{"jsonrpc":"2.0","id":0,"method":"ping"}""") // 先建连（channel 就位）
        transport.onEvent(
            """{"jsonrpc":"2.0","id":"r1","method":"sampling/createMessage","params":{"q":1}}""",
        )
        // answerReverse oneway 走执行池——轮询等落。
        val deadline = System.currentTimeMillis() + 2000
        while (channel.answered.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(channel.answered.isNotEmpty())
        assertTrue(channel.answered[0].contains("\"role\":\"assistant\""))
    }

    @Test
    fun `reverse request without handler rejects 32601`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        val channel = FakeChannel { """{"jsonrpc":"2.0","id":0,"result":{}}""" }
        ops.connect(channel)
        transport.send("""{"jsonrpc":"2.0","id":0,"method":"ping"}""") // 先建连
        transport.onEvent("""{"jsonrpc":"2.0","id":"r2","method":"sampling/createMessage"}""")
        val deadline = System.currentTimeMillis() + 2000
        while (channel.answered.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(channel.answered[0].contains("-32601"))
    }

    @Test
    fun `death fails in-flight async waiters`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        ops.connect(FakeChannel { body ->
            if (body.contains("tools/call")) {
                """{"jsonrpc":"2.0","id":11,"result":{"_async":true}}"""
            } else {
                """{"jsonrpc":"2.0","id":0,"result":{}}"""
            }
        })
        val error = java.util.concurrent.CompletableFuture<Throwable>()
        Thread {
            runCatching { transport.send("""{"jsonrpc":"2.0","id":11,"method":"tools/call"}""" ) }
                .onSuccess { error.complete(IllegalStateException("should fail")) }
                .onFailure { error.complete(it) }
        }.start()
        Thread.sleep(50)
        ops.die() // 死亡信封：在途终帧等待秒级收敛
        val e = error.get(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(e is McpNetworkException)
        assertTrue(e.message!!.contains("SERVER_DIED"))
    }

    @Test
    fun `rebind after death on next send`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        ops.connect(FakeChannel { """{"jsonrpc":"2.0","id":1,"result":{}}""" })
        transport.send("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        ops.die()
        // DEAD → 下次 send 自动 rebind（bind 计数 +1）
        val resp = transport.send("""{"jsonrpc":"2.0","id":2,"method":"ping"}""")
        assertEquals(200, resp.statusCode)
        assertTrue(ops.bindCount >= 2)
    }

    @Test
    fun `close unbinds and rejects further failure`() {
        val ops = FakeBinderOps()
        val transport = newTransport(ops)
        ops.connect(FakeChannel { """{"jsonrpc":"2.0","id":1,"result":{}}""" })
        transport.send("""{"jsonrpc":"2.0","id":1,"method":"ping"}""") // 先建连（bind 发生）
        transport.close()
        assertEquals(1, ops.unbindCount)
        // close 后：closedByOwner 终止退避重连；死亡回调面已注册。
        assertTrue(ops.onDisconnectedCb != null)
    }
}
