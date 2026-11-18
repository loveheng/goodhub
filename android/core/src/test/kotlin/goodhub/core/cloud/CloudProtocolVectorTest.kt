package goodhub.core.cloud

import com.google.gson.JsonParser
import goodhub.core.tool.AssembledToolCall
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * 云客户端族向量对拍（P1｜12，向量候选以 Dart 源实现行为为锚，待人工过目固化）：
 * SSE 分帧 / OpenAI 映射 / Anthropic 映射 / 请求体构造 / schema 归一。
 */
class CloudProtocolVectorTest {
    private fun sse(vararg data: String) =
        parseSse(data.asSequence())

    private fun obj(json: String) = JsonParser.parseString(json).asJsonObject

    // —— SSE 分帧（WHATWG 常用子集） ——

    @Test
    fun sse_framing_core() {
        val events = parseSse(
            sequenceOf(
                "\uFEFF: heartbeat\r\nevent: add\r\ndata: {\"a\":1}\r\n\r\n",
                "data: line1\ndata: line2\n\n", // 多行 data 跨块 \r\n/\n 双兼容
                "event: only_event\n\n", // 无 data 空行 → 整帧丢弃
            ),
        ).toList()
        assertEquals(listOf("add", "message"), events.map { it.event })
        assertEquals("{\"a\":1}", events[0].data) // BOM 剥除 + 前导空格规则
        assertEquals("line1\nline2", events[1].data) // 多行 data 以 \n 连接
    }

    @Test
    fun sse_chunk_boundary_no_loss_and_unterminated_frame_dropped() {
        // 分片边界切在行中间：跨块不丢字
        val events = parseSse(sequenceOf("data: he", "llo\n\n", "data: tail")).toList()
        assertEquals("hello", events[0].data)
        // 流终止残余未结算帧丢弃（无终止空行 = 帧未完结，不猜测补全）
        assertEquals(1, events.size)
    }

    // —— OpenAI 映射 ——

    private fun frame(json: String) = SseEvent("message", json)

    @Test
    fun openai_map_core_flow() {
        val events = mapOpenAiSse(
            listOf(
                frame("""{"choices":[{"delta":{"content":"你"},"index":0}]}"""),
                frame("""{"choices":[{"delta":{"reasoning_content":"想"},"index":0}]}"""),
                frame("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"f","arguments":"{\"a\""}}]}}]}"""),
                frame("""{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"""),
                frame("[DONE]"),
                frame("""{"choices":[{"delta":{"content":"永不到达"}}]}"""), // DONE 后不可达
            ).asSequence(),
        )
        assertEquals(
            listOf("text", "think", "tool", "done"),
            events.map {
                when (it) {
                    is CloudTextDelta -> "text"
                    is CloudThinkingDelta -> "think"
                    is CloudToolCallDelta -> "tool"
                    is CloudDone -> "done"
                }
            },
        )
        assertEquals(CloudToolCallDelta(0, "c1", "f", "{\"a\""), events[2])
        assertEquals(CloudFinishReason.toolCalls, (events[3] as CloudDone).finishReason)
    }

    @Test
    fun openai_usage_only_frame_skipped_and_error_frame_throws() {
        val events = mapOpenAiSse(
            listOf(
                frame("""{"usage":{"total":1}}"""),
                frame("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""),
            ).asSequence(),
        )
        assertEquals(listOf(CloudTextDelta("ok"), CloudDone(CloudFinishReason.stop)), events)
        val ex = assertThrows(CloudHttpException::class.java) {
            mapOpenAiSse(listOf(frame("""{"error":{"message":"boom"}}""")).asSequence()).toList()
        }
        assertTrue(ex.message!!.contains("boom"))
    }

    @Test
    fun openai_unsettled_stream_is_protocol_violation() {
        assertThrows(CloudProtocolException::class.java) {
            mapOpenAiSse(listOf(frame("""{"choices":[{"delta":{"content":"x"}}]}""")).asSequence()).toList()
        }
    }

    // —— Anthropic 映射 ——

    @Test
    fun anthropic_map_core_flow() {
        val events = mapAnthropicSse(
            listOf(
                frame("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t1","name":"f"}}"""),
                frame("""{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"k\":"}}"""),
                frame("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"答"}}"""),
                frame("""{"type":"message_delta","delta":{"stop_reason":"tool_use"}}"""),
                frame("""{"type":"message_stop"}"""),
            ).asSequence(),
        )
        assertEquals(
            listOf(
                CloudToolCallDelta(0, "t1", "f"),
                CloudToolCallDelta(0, argumentsDelta = "{\"k\":"),
                CloudTextDelta("答"),
                CloudDone(CloudFinishReason.toolCalls),
            ),
            events,
        )
    }

    @Test
    fun anthropic_error_and_unsettled_violation() {
        assertThrows(CloudHttpException::class.java) {
            mapAnthropicSse(listOf(frame("""{"type":"error","error":{"message":"oops"}}""")).asSequence()).toList()
        }
        assertThrows(CloudProtocolException::class.java) {
            mapAnthropicSse(listOf(frame("""{"type":"message_start"}""")).asSequence()).toList()
        }
    }

    // —— 请求体构造 ——

    @Test
    fun openai_body_line_format() {
        val body = buildOpenAiBody(
            CloudChatRequest(
                messages = listOf(
                    SystemMessage("sys"),
                    UserMessage("u"),
                    AssistantMessage(content = null, toolCalls = listOf(AssembledToolCall("c1", "f", "{}"))),
                    ToolResultMessage("c1", "结果"),
                ),
                tools = listOf(CloudToolSchema("f", "d", mapOf("properties" to mapOf("z" to mapOf<String, Any?>(), "a" to mapOf<String, Any?>())))),
            ),
            model = "m1",
        )
        assertEquals("m1", body.get("model").asString)
        // assistant content=null → 键省略（'content': ?content）
        val assistant = body.getAsJsonArray("messages")[2].asJsonObject
        assertTrue(!assistant.has("content"))
        assertTrue(assistant.getAsJsonArray("tool_calls")[0].asJsonObject.has("type"))
        // temperature 双缺省 → 键省略
        assertTrue(!body.has("temperature"))
        assertEquals(true, body.get("stream").asJsonPrimitive.asBoolean)
        // tools parameters 递归字典序归一（顶层 properties 保留，内层键序 a<z）
        assertEquals("""{"properties":{"a":{},"z":{}}}""", body.getAsJsonArray("tools")[0].asJsonObject
            .getAsJsonObject("function").getAsJsonObject("parameters").toString())
    }

    @Test
    fun openai_temperature_fallback_and_max_tokens() {
        val body = buildOpenAiBody(
            CloudChatRequest(messages = listOf(UserMessage("u")), maxTokens = 99),
            model = "m",
            defaultTemperature = 0.7,
        )
        assertEquals(0.7, body.get("temperature").asDouble)
        assertEquals(99, body.get("max_tokens").asInt)
    }

    @Test
    fun anthropic_body_system_join_tool_result_grouping() {
        val body = buildAnthropicBody(
            CloudChatRequest(
                messages = listOf(
                    SystemMessage("s1"),
                    UserMessage("问"),
                    AssistantMessage(content = "用工具", toolCalls = listOf(AssembledToolCall("t1", "f", """{"k":1}"""))),
                    ToolResultMessage("t1", "答"),
                    ToolResultMessage("t2", "错", isError = true),
                    UserMessage("续"),
                ),
            ),
            model = "m",
        )
        assertEquals("s1", body.get("system").asString) // 无断点 = 字符串 join
        val msgs = body.getAsJsonArray("messages")
        assertEquals("assistant", msgs[1].asJsonObject.get("role").asString)
        // tool_result 整组落在一条 user 消息，紧跟 tool_use
        val grouped = msgs[2].asJsonObject
        assertEquals("user", grouped.get("role").asString)
        assertEquals(2, grouped.getAsJsonArray("content").size())
        assertTrue(grouped.getAsJsonArray("content")[1].asJsonObject.get("is_error").asBoolean)
        // max_tokens 必填兜协议缺省
        assertEquals(ANTHROPIC_DEFAULT_MAX_TOKENS, body.get("max_tokens").asInt)
    }

    @Test
    fun anthropic_body_cache_control_block_forms() {
        val body = buildAnthropicBody(
            CloudChatRequest(
                messages = listOf(
                    SystemMessage("s", CacheControl.ephemeral),
                    UserMessage("u", CacheControl.ephemeral),
                ),
            ),
            model = "m",
        )
        // system 带断点 = 块数组（cache_control 只能挂内容块）
        assertTrue(body.get("system").isJsonArray)
        assertTrue(body.get("system").asJsonArray[0].asJsonObject.has("cache_control"))
        val user = body.getAsJsonArray("messages")[0].asJsonObject
        assertTrue(user.getAsJsonArray("content")[0].asJsonObject.has("cache_control"))
    }

    @Test
    fun anthropic_empty_assistant_rejected() {
        assertThrows(CloudProtocolException::class.java) {
            buildAnthropicBody(
                CloudChatRequest(messages = listOf(AssistantMessage(content = null))),
                model = "m",
            )
        }
    }

    @Test
    fun tool_arguments_blank_is_empty_object() {
        assertEquals(0, decodeToolArguments("  ").entrySet().size)
        assertEquals(1, decodeToolArguments("""{"a":1}""").get("a").asInt)
    }
}
