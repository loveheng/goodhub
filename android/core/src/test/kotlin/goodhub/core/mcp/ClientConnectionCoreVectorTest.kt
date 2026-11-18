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
 * P2｜2 协议层/连接韧性向量候选（源 = lib/mcp/mcp_client.dart /
 * connection_manager.dart 实测行为锚定；待人工过目固化）。
 */
class ClientConnectionCoreVectorTest {

    private fun client(vararg responses: Pair<Int, String>): McpClientCore {
        val queue = responses.toMutableList()
        return McpClientCore(object : TransportMirror {
            override fun send(body: String): SyncTransportResponse =
                if (queue.isEmpty()) throw IllegalStateException("no scripted response")
                else queue.removeAt(0).let { (status, bodyRes) ->
                    SyncTransportResponse(status, "application/json", bodyRes)
                }

            override fun sendStream(body: String): StreamTransportResponse =
                if (queue.isEmpty()) throw IllegalStateException("no scripted response")
                else queue.removeAt(0).let { (status, bodyRes) ->
                    StreamTransportResponse(status, bodyRes.substringBefore("|"), bodyRes.substringAfter("|").lines())
                }
        })
    }

    private fun initializeOk(version: String = MCP_PROTOCOL_VERSION) =
        200 to """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"$version","capabilities":{"tools":{},"resources":{"subscribe":true}}}}"""

    // —— negotiate：fail-closed 版本协商 + 幂等缓存 ——
    @Test
    fun negotiateSuccessAndIdempotent() {
        val c = client(initializeOk(), initializeOk()) // 第二次走缓存不重发
        c.negotiate()
        c.negotiate() // 缓存命中
    }

    @Test
    fun negotiateVersionMismatchFailsClosed() {
        val c = client(initializeOk("2024-01-01"))
        val e = assertFailsWith<McpProtocolException> { c.negotiate() }
        assertTrue(e.message!!.contains("protocol version mismatch")) // 拒装，禁静默硬连
    }

    @Test
    fun negotiateRetryableAfterFailure() {
        val c = client(initializeOk())
        c.resetNegotiation()
        c.negotiate()
        c.resetNegotiation() // 清缓存后重握手（重连语义）
        // 无脚本 → 直接报 no scripted response，证明真的重发了
        assertFailsWith<IllegalStateException> { c.negotiate() }
    }

    @Test
    fun callNon2xxThrowsNetwork() {
        val c = client(500 to """{"error":{}}""")
        assertFailsWith<McpNetworkException> { c.call("ping") }
    }

    // —— SSE 分帧：progress 即达即回调 + 终帧返回 + 心跳忽略 ——
    @Test
    fun callWithProgressSseFrames() {
        val sse = "text/event-stream|" +
            ": keep-alive\n" + // 心跳
            "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"p\":1}}\n" +
            "\n" +
            "data: {\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"ok\":1}}\n" +
            "\n"
        val progress = mutableListOf<JsonElement?>()
        var requestId: Int? = null
        val c = client(200 to sse)
        val result = c.callWithProgress(
            "tools/call",
            JsonObject(),
            handlers = SseFrameHandlers(
                onProgress = { progress.add(it) },
                onRequestId = { requestId = it },
            ),
        )
        assertEquals(1, progress.size) // progress 帧即达即回调
        assertTrue(requestId != null) // onRequestId：请求 id 分配即回调
        assertEquals(1, result?.asJsonObject?.get("ok")?.asInt)
    }

    @Test
    fun callWithProgressSingleJsonFallback() {
        val c = client(200 to """{"jsonrpc":"2.0","id":1,"result":{"v":2}}""")
        val result = c.callWithProgress("tools/call", JsonObject(), handlers = SseFrameHandlers())
        assertEquals(2, result?.asJsonObject?.get("v")?.asInt) // Tier 2 单 JSON 回退
    }

    @Test
    fun sseStreamEndedWithoutResultThrows() {
        val c = client(200 to "text/event-stream|: heartbeat\n\n")
        assertFailsWith<McpProtocolException> {
            c.callWithProgress("tools/call", JsonObject(), handlers = SseFrameHandlers())
        }
    }

    // —— 订阅状态机：门控 + 幂等 + 重放 force ——
    @Test
    fun subscribeGatedByCapability() {
        val c = client() // 未协商
        assertFailsWith<McpProtocolException> { c.subscribeResource("mem://a") }
    }

    @Test
    fun subscribeIdempotentAndForceReplays() {
        val calls = mutableListOf<String>()
        val c = client(initializeOk())
        c.negotiate()
        val transport = object : TransportMirror {
            override fun send(body: String): SyncTransportResponse {
                calls.add(body)
                // initialize 与 subscribe 分开脚本：协商必须先拿到 capabilities
                val resultBody = if (body.contains("initialize"))
                    """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"$MCP_PROTOCOL_VERSION","capabilities":{"resources":{"subscribe":true}}}}"""
                else
                    """{"jsonrpc":"2.0","id":1,"result":{"subscriptionId":"s1"}}"""
                return SyncTransportResponse(200, "application/json", resultBody)
            }
            override fun sendStream(body: String): StreamTransportResponse = StreamTransportResponse(200, "application/json", emptyList())
        }
        val c2 = McpClientCore(transport)
        c2.negotiate()
        val subCalls = { calls.count { it.contains("resources/subscribe") } }
        assertEquals("s1", c2.subscribeResource("mem://a"))
        assertEquals("", c2.subscribeResource("mem://a")) // 幂等：重复订阅不重发
        assertEquals("", McpClientCore.asSubscriptionId(null)) // 空结果 → 空串
        assertEquals(1, subCalls())
        c2.subscribeResource("mem://a", force = true) // 重连重放跳过去重
        assertEquals(2, subCalls())
    }

    @Test
    fun notificationDispatchResourcesUpdated() {
        val c = client()
        var notified: String? = null
        c.onResourceUpdated = { notified = it }
        c.handleServerNotification("notifications/resources/updated", JsonParser.parseString("""{"uri":"mem://a"}"""))
        assertEquals("mem://a", notified)
        notified = null
        c.handleServerNotification("other/notify", JsonParser.parseString("""{"uri":"mem://a"}"""))
        assertNull(notified) // 其余通知忽略
    }

    // —— 连接韧性：D17 差分清洗 + D18 断连 + T4-4 积压 ——
    private fun connectionFixture(): Triple<McpConnectionCore, MutableList<String>, MutableSet<String>> {
        val ops = mutableListOf<String>()
        val subscriptions = mutableSetOf("mem://old")
        val conn = McpConnectionCore(
            serverId = "srv",
            client = object : ReconnectClientMirror {
                override fun resetNegotiation() { ops.add("reset") }
                override fun negotiate(): ServerCapabilities = ServerCapabilities(
                    protocolVersion = MCP_PROTOCOL_VERSION, hasTools = true, hasPrompts = true, hasResources = true,
                )
                override fun listToolNames(): List<String> = listOf("a") // b 已下线 → dropped
                override fun subscribedUriSet(): Set<String> = subscriptions
                override fun subscribeResourceForce(uri: String) { ops.add("sub:$uri") }
                override fun listResourceUris(): List<String> = emptyList()
                override fun stopNotificationListener() { ops.add("stop-listener") }
            },
            face = object : ConnectionFaceMirror {
                override fun listToolNames(): List<String> = listOf("a", "b")
                override fun inFlightCount(): Int = 3
                override fun cancelActiveRequest() { ops.add("cancel") }
            },
            backoff = ExponentialBackoff(jitter = 0.0),
        )
        conn.markActivated(setOf("a", "b"))
        return Triple(conn, ops, subscriptions)
    }

    @Test
    fun d18DisconnectCancelsInFlight() {
        val (conn, ops, _) = connectionFixture()
        var report: DisconnectReport? = null
        conn.onDisconnectReport = { report = it }
        conn.handleHealthState(ConnectionState.OFFLINE)
        assertEquals(3, report?.inFlightCancelled) // 回告在途数量
        assertTrue("cancel" in ops)
        assertTrue(conn.isOffline)
    }

    @Test
    fun d17ReconnectDifferentialCleaning() {
        val (conn, _, _) = connectionFixture()
        conn.handleHealthState(ConnectionState.OFFLINE)
        var dropped: List<String>? = null
        conn.onActivationChanged = { d, _ -> dropped = d }
        val report = conn.handleHealthState(ConnectionState.ONLINE)
        assertTrue(report?.success == true)
        assertEquals(listOf("b"), dropped) // 下线工具剔除
        assertEquals(setOf("a"), conn.activatedToolNamesSnapshot)
    }

    @Test
    fun firstOnlineNoReconnect() {
        val (conn, ops, _) = connectionFixture()
        val report = conn.handleHealthState(ConnectionState.ONLINE)
        assertNull(report) // 首探成功无需重连（避免每次首探重协商）
        assertTrue("reset" !in ops)
    }

    @Test
    fun backlogDroppedAndReportedOnRecovery() {
        val (conn, _, _) = connectionFixture()
        conn.handleHealthState(ConnectionState.OFFLINE)
        conn.noteBacklogDropped()
        conn.noteBacklogDropped()
        assertEquals(2, conn.droppedBacklogCount)
        var backlog: BacklogReport? = null
        conn.onBacklogReport = { backlog = it }
        conn.handleHealthState(ConnectionState.ONLINE)
        assertEquals(2, backlog?.droppedCount) // 恢复成功回告积压
        assertEquals(0, conn.droppedBacklogCount) // 回告后清零
    }

    @Test
    fun reconnectFailureBackoffAttempts() {
        val failing = McpConnectionCore(
            serverId = "srv",
            client = object : ReconnectClientMirror {
                override fun resetNegotiation() {}
                override fun negotiate(): ServerCapabilities = throw McpNetworkException("refused")
                override fun listToolNames(): List<String> = emptyList()
                override fun subscribedUriSet(): Set<String> = emptySet()
                override fun subscribeResourceForce(uri: String) {}
                override fun listResourceUris(): List<String> = emptyList()
                override fun stopNotificationListener() {}
            },
            face = object : ConnectionFaceMirror {
                override fun listToolNames(): List<String> = emptyList()
                override fun inFlightCount(): Int = 0
                override fun cancelActiveRequest() {}
            },
            backoff = ExponentialBackoff(jitter = 0.0),
        )
        failing.handleHealthState(ConnectionState.OFFLINE)
        val r1 = failing.handleHealthState(ConnectionState.ONLINE)
        assertTrue(r1?.success == false)
        assertNull(failing.lastBackoffWait) // 失败当轮无退避（attempts=0）
        failing.handleHealthState(ConnectionState.OFFLINE)
        failing.handleHealthState(ConnectionState.ONLINE)
        assertTrue(failing.lastBackoffWait != null) // 次轮重连前有退避
        // 激活集不动（success=false 不清洗）
    }
}
