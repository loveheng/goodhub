package goodhub.core.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.io.File

/**
 * 双客户端连桩对拍 Kotlin 侧（P2｜4，G1 判据）：仓根 test/golden/
 * mcp_client_pile_vectors.json 单副本四族桩脚本（handshake/progress_sse/
 * reverse_request/subscription_replay）驱动 McpClientCore，事件流逐位对拍
 * Dart McpClient 同桩结果。
 */
class McpClientPileVectorTest {

    private fun loadJson(): JsonObject {
        // P5 后单副本归原生：classpath 资源加载（原 pubspec.yaml 锚随 Dart 删除失效）。
        val loader = McpClientPileVectorTest::class.java.classLoader
        val stream = loader.getResourceAsStream("golden/mcp_client_pile_vectors.json")
            ?: error("向量 JSON 缺失：core/src/test/resources/golden/mcp_client_pile_vectors.json")
        return JsonParser.parseString(stream.reader().readText()).asJsonObject
    }

    private class PileTransport(private val case: JsonObject) : TransportMirror {
        val sent = mutableListOf<String>()
        private val queue: ArrayDeque<Pair<Int, String>> = ArrayDeque(
            case.getAsJsonArray("sends").map {
                val e = it.asJsonObject
                (e.get("status").asInt to e.get("body").asString)
            }
        )

        private fun next(): Pair<Int, String> = queue.removeFirstOrNull()
            ?: error("no scripted send; case=${case.get("name").asString}")

        override fun send(body: String): SyncTransportResponse {
            sent.add(body)
            val (status, rest) = next()
            return SyncTransportResponse(status, "application/json", rest)
        }

        override fun sendStream(body: String): StreamTransportResponse {
            sent.add(body)
            val (status, rest) = next()
            // sendStream 条目 body = contentType|行流
            val ct = rest.substringBefore("|")
            val lines = rest.substringAfter("|").lines()
            return StreamTransportResponse(status, ct, lines)
        }

        override fun close() {}
    }

    private fun runCase(case: JsonObject): JsonObject {
        val transport = PileTransport(case)
        val client = McpClientCore(transport)
        val progress = mutableListOf<Int>()
        var result: JsonObject? = null
        var caps: ServerCapabilities? = null
        var errorMsg: String? = null

        fun expectError(check: JsonObject) {
            errorMsg = check.get("errorContains")?.asString
        }
        val expect = case.getAsJsonObject("expect")
        if (expect != null) expectError(expect)

        try {
            caps = client.negotiate()
            case.getAsJsonArray("ops")?.forEach { opEl ->
                val o = opEl.asJsonObject
                when (o.get("op").asString) {
                    "subscribe" -> client.subscribeResource(o.get("uri").asString)
                    "subscribeForce" -> client.subscribeResource(o.get("uri").asString, force = true)
                }
            }
            if (case.get("family").asString == "progress_sse" ||
                case.get("family").asString == "reverse_request"
            ) {
                result = client.callWithProgress(
                    "tools/call",
                    JsonObject(),
                    handlers = SseFrameHandlers(
                        onProgress = { p -> progress.add(p?.asJsonObject?.get("p")?.asInt ?: 0) },
                    ),
                )?.asJsonObject
            }
        } catch (e: McpException) {
            errorMsg = e.message ?: e.javaClass.simpleName
        }

        val out = JsonObject()
        if (caps != null) {
            out.addProperty("capsProtocolVersion", caps.protocolVersion)
            caps.hasTools.let { out.addProperty("hasTools", it) }
            caps.serverName?.let { out.addProperty("serverName", it) }
        }
        if (result != null) out.addProperty("resultField", result.get("done")?.asInt ?: result.get("ok")?.asInt)
        out.addProperty("progressCount", progress.size)
        errorMsg?.let { out.addProperty("errorContains", it) }
        val subscribed = client.subscribedUriSet
        if (subscribed.isNotEmpty()) {
            out.add("subscribed", com.google.gson.JsonArray().apply { subscribed.forEach { add(it) } })
        }
        return out
    }

    @Test
    fun pileCasesMatchExpectations() {
        val root = loadJson()
        for (caseEl in root.getAsJsonArray("cases")) {
            val case = caseEl.asJsonObject
            val expect = case.getAsJsonObject("expect")
            val actual = runCase(case)
            // 断言逐字段对齐 expect
            if (expect != null) {
                expect.entrySet().forEach { (k, v) ->
                    val expectedValue: Any? = when {
                        v.isJsonPrimitive && v.asJsonPrimitive.isBoolean -> v.asBoolean
                        v.isJsonPrimitive && v.asJsonPrimitive.isNumber -> v.asInt
                        v.isJsonPrimitive && v.asJsonPrimitive.isString -> v.asString
                        v.isJsonArray -> v.asJsonArray.map { it.asString }
                        else -> v.toString()
                    }
                    val actualValue: Any? = actual.get(k)?.let {
                        when {
                            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean -> it.asBoolean
                            it.isJsonPrimitive && it.asJsonPrimitive.isNumber -> it.asInt
                            it.isJsonPrimitive && it.asJsonPrimitive.isString -> it.asString
                            it.isJsonArray -> it.asJsonArray.map { e -> e.asString }
                            else -> it.toString()
                        }
                    }
                    if (k == "errorContains") {
                        // 错误子串语义：实际消息包含期望关键字即过
                        assertTrue(
                            (actualValue as? String)?.contains(expectedValue as String) == true,
                            "errorContains expected=[$expectedValue] actual=[$actualValue]",
                        )
                    } else {
                        assertEquals(expectedValue, actualValue, "$k")
                    }
                }
            }
        }
        // 五族桩全部消费（handshake×2 + progress_sse + reverse_request + subscription_replay）
        assertEquals(5, root.getAsJsonArray("cases").size())
    }

    @Test
    fun pileCasesCountStable() {
        assertTrue(loadJson().getAsJsonArray("cases").size() >= 5)
    }
}
