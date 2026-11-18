package goodhub.core.cloud

import com.google.gson.JsonObject
import goodhub.core.tool.AssembledToolCall

/**
 * OpenAI / Anthropic 双协议纯映射（Dart openai/anthropic_chat_client.dart 语义
 * 镜像，P1 云客户端族抽纯）。HTTP 传输面（sendSseRequest）留平台侧——本件只
 * 承载请求体构造与 SSE→引擎事件流两个纯映射面，均独立供向量对拍。
 *
 * 契约（两侧同口径）：收尾 chunk 携带 finish_reason/stop_reason 结算；流终止
 * 仍未结算 → [CloudProtocolException]（禁猜测性兜底——部分兼容端漏发收尾属于
 * 必须显式暴露的契约违规，静默补 stop 会污染 T2 熔断与结算语义）。
 */

// —— JSON 基元（Dart decodeJsonObject 同语义：非 JSON/非 object = 契约违规） ——

fun decodeJsonObject(data: String, source: String): JsonObject =
    try {
        val el = com.google.gson.JsonParser.parseString(data)
        if (!el.isJsonObject) throw CloudProtocolException("$source 非 JSON object")
        el.asJsonObject
    } catch (e: CloudProtocolException) {
        throw e
    } catch (e: Exception) {
        throw CloudProtocolException("$source 非 JSON: ${e.message}")
    }

/** JSON 字符串 → Gson object（工具入参原文；空/纯空白 = 空 object）。 */
fun decodeToolArguments(argumentsJson: String): JsonObject {
    if (argumentsJson.isBlank()) return JsonObject()
    return decodeJsonObject(argumentsJson, "工具入参 JSON")
}

// —— OpenAI Chat Completions ——

/** OpenAI 请求体构造（纯函数；temperature 双缺省则不下发该字段）。 */
fun buildOpenAiBody(
    request: CloudChatRequest,
    model: String,
    defaultTemperature: Double? = null,
): JsonObject {
    val body = JsonObject()
    body.addProperty("model", model)
    val messages = com.google.gson.JsonArray()
    for (m in request.messages) {
        val o = JsonObject()
        when (m) {
            is SystemMessage -> {
                o.addProperty("role", "system")
                o.addProperty("content", m.content)
            }
            is UserMessage -> {
                o.addProperty("role", "user")
                o.addProperty("content", m.content)
            }
            is AssistantMessage -> {
                o.addProperty("role", "assistant")
                // Dart 'content': ?content —— null 或缺省均省键
                if (m.content != null) o.addProperty("content", m.content)
                if (m.toolCalls.isNotEmpty()) {
                    val calls = com.google.gson.JsonArray()
                    for (c in m.toolCalls) {
                        val fn = JsonObject()
                        fn.addProperty("name", c.name)
                        fn.addProperty("arguments", c.argumentsJson)
                        val e = JsonObject()
                        e.addProperty("id", c.id)
                        e.addProperty("type", "function")
                        e.add("function", fn)
                        calls.add(e)
                    }
                    o.add("tool_calls", calls)
                }
            }
            is ToolResultMessage -> {
                // OpenAI 无 is_error 字段：错误结果以 content 文本表达（契约如此）
                o.addProperty("role", "tool")
                o.addProperty("tool_call_id", m.toolCallId)
                o.addProperty("content", m.content)
            }
        }
        messages.add(o)
    }
    body.add("messages", messages)
    if (request.tools.isNotEmpty()) {
        val tools = com.google.gson.JsonArray()
        for (t in request.tools) {
            val fn = JsonObject()
            fn.addProperty("name", t.name)
            fn.addProperty("description", t.description)
            // G5/§8.2：递归字典序归一，键序不随上游 MCP 返回漂移
            fn.add("parameters", CloudToolSchema.canonicalParameters(t.parametersSchema).toGson())
            val e = JsonObject()
            e.addProperty("type", "function")
            e.add("function", fn)
            tools.add(e)
        }
        body.add("tools", tools)
    }
    val temp = request.temperature ?: defaultTemperature
    if (temp != null) body.addProperty("temperature", temp)
    if (request.maxTokens != null) body.addProperty("max_tokens", request.maxTokens)
    body.addProperty("stream", true)
    return body
}

/** OpenAI SSE → 引擎事件流（正文与 tool_calls 分离；纯映射）。 */
fun mapOpenAiSse(events: Sequence<SseEvent>): List<CloudStreamEvent> {
    val out = mutableListOf<CloudStreamEvent>()
    var settled = false
    for (e in events) {
        if (e.data == "[DONE]") break
        val m = decodeJsonObject(e.data, "OpenAI SSE data")
        val err = m.get("error")
        if (err != null && !err.isJsonNull) {
            throw CloudHttpException("云端流内错误: ${gsonScalar(err)}")
        }
        val choices = m.get("choices")
        if (choices == null || !choices.isJsonArray || choices.asJsonArray.size() == 0) continue // usage-only 等无 choices 帧
        val choice = choices.asJsonArray[0]
        if (!choice.isJsonObject) throw CloudProtocolException("choices[0] 非 object")
        val delta = choice.asJsonObject.get("delta")
        if (delta != null && delta.isJsonObject) {
            val content = delta.asJsonObject.get("content")
            if (content != null && content.isJsonPrimitive && content.asString.isNotEmpty()) {
                out.add(CloudTextDelta(content.asString))
            }
            // 思考过程（reasoning_content，OpenAI 兼容侧推理型模型）：
            // 展示 only 契约——不进 accumulator、不过滤、不入历史。
            val reasoning = delta.asJsonObject.get("reasoning_content")
            if (reasoning != null && reasoning.isJsonPrimitive && reasoning.asString.isNotEmpty()) {
                out.add(CloudThinkingDelta(reasoning.asString))
            }
            val calls = delta.asJsonObject.get("tool_calls")
            if (calls != null && calls.isJsonArray) {
                for (c in calls.asJsonArray) {
                    if (!c.isJsonObject) throw CloudProtocolException("tool_calls 增量非 object")
                    val index = c.asJsonObject.get("index")
                    if (!index.isJsonPrimitive) throw CloudProtocolException("tool_calls 增量缺 index")
                    val fn = c.asJsonObject.get("function")
                    out.add(
                        CloudToolCallDelta(
                            index = index.asInt,
                            id = if (c.asJsonObject.get("id")?.isJsonPrimitive == true) c.asJsonObject.get("id").asString else null,
                            name = if (fn is JsonObject && fn.get("name")?.isJsonPrimitive == true) fn.get("name").asString else null,
                            argumentsDelta = if (fn is JsonObject && fn.get("arguments")?.isJsonPrimitive == true) fn.get("arguments").asString else "",
                        ),
                    )
                }
            }
        }
        val finish = choice.asJsonObject.get("finish_reason")
        if (finish != null && finish.isJsonPrimitive && !settled) {
            settled = true
            out.add(CloudDone(CloudFinishReason.fromOpenAi(finish.asString)))
        }
    }
    if (!settled) {
        throw CloudProtocolException("流终止未交付 finish_reason（OpenAI 契约要求收尾 chunk 结算）")
    }
    return out
}

// —— Anthropic Messages ——

/** Anthropic 契约必填 max_tokens 的协议缺省。 */
const val ANTHROPIC_DEFAULT_MAX_TOKENS = 4096

/** Anthropic 请求体构造（纯函数）：system 顶层参数、max_tokens 必填、tool_result 整组 user 消息。 */
fun buildAnthropicBody(
    request: CloudChatRequest,
    model: String,
    defaultTemperature: Double? = null,
): JsonObject {
    val systemBlocks = com.google.gson.JsonArray()
    val messages = com.google.gson.JsonArray()
    val toolResults = mutableListOf<JsonObject>()

    // tool_result 必须整组落在一条 user 消息里，且紧跟 tool_use 助手消息
    fun flushToolResults() {
        if (toolResults.isNotEmpty()) {
            val user = JsonObject()
            user.addProperty("role", "user")
            val arr = com.google.gson.JsonArray()
            toolResults.forEach { arr.add(it) }
            user.add("content", arr)
            messages.add(user)
            toolResults.clear()
        }
    }

    for (m in request.messages) {
        when (m) {
            is SystemMessage -> {
                // system 走顶层参数；带断点时须升级为块数组形式（cache_control 只能挂内容块）
                val block = JsonObject()
                block.addProperty("type", "text")
                block.addProperty("text", m.content)
                if (m.cacheControl != null) {
                    val cc = JsonObject()
                    cc.addProperty("type", "ephemeral")
                    block.add("cache_control", cc)
                }
                systemBlocks.add(block)
            }
            is UserMessage -> {
                flushToolResults()
                if (m.cacheControl == null) {
                    messages.add(
                        JsonObject().apply {
                            addProperty("role", "user")
                            addProperty("content", m.content)
                        },
                    )
                } else {
                    val block = JsonObject()
                    block.addProperty("type", "text")
                    block.addProperty("text", m.content)
                    val cc = JsonObject()
                    cc.addProperty("type", "ephemeral")
                    block.add("cache_control", cc)
                    val content = com.google.gson.JsonArray()
                    content.add(block)
                    messages.add(
                        JsonObject().apply {
                            addProperty("role", "user")
                            add("content", content)
                        },
                    )
                }
            }
            is AssistantMessage -> {
                flushToolResults()
                val blocks = com.google.gson.JsonArray()
                if (!m.content.isNullOrEmpty()) {
                    val block = JsonObject()
                    block.addProperty("type", "text")
                    block.addProperty("text", m.content)
                    blocks.add(block)
                }
                for (c in m.toolCalls) {
                    val block = JsonObject()
                    block.addProperty("type", "tool_use")
                    block.addProperty("id", c.id)
                    block.addProperty("name", c.name)
                    block.add("input", decodeToolArguments(c.argumentsJson))
                    blocks.add(block)
                }
                if (blocks.size() == 0) {
                    throw CloudProtocolException("assistant 消息既无文本也无 tool_use（Anthropic 拒绝空 content）")
                }
                messages.add(
                    JsonObject().apply {
                        addProperty("role", "assistant")
                        add("content", blocks)
                    },
                )
            }
            is ToolResultMessage -> {
                val block = JsonObject()
                block.addProperty("type", "tool_result")
                block.addProperty("tool_use_id", m.toolCallId)
                block.addProperty("content", m.content)
                if (m.isError) block.addProperty("is_error", true)
                toolResults.add(block)
            }
        }
    }
    flushToolResults()
    val temp = request.temperature ?: defaultTemperature
    val body = JsonObject()
    body.addProperty("model", model)
    if (systemBlocks.size() > 0) {
        // system 形态：无断点 = 字符串 join；带断点 = 块数组（cache_control 只能挂内容块）
        var anyBreakpoint = false
        for (b in systemBlocks) {
            if (b.asJsonObject.has("cache_control")) anyBreakpoint = true
        }
        if (anyBreakpoint) {
            body.add("system", systemBlocks)
        } else {
            val texts = systemBlocks.map { it.asJsonObject.get("text").asString }
            body.addProperty("system", texts.joinToString("\n\n"))
        }
    }
    body.add("messages", messages)
    if (request.tools.isNotEmpty()) {
        val tools = com.google.gson.JsonArray()
        // 规范 toJson（G5/§8.2）：一级键序固定 + parametersSchema 递归字典序
        for (t in request.tools) tools.add(t.toJson().toGson())
        body.add("tools", tools)
    }
    if (temp != null) body.addProperty("temperature", temp)
    body.addProperty("max_tokens", request.maxTokens ?: ANTHROPIC_DEFAULT_MAX_TOKENS)
    body.addProperty("stream", true)
    return body
}

/** Anthropic SSE → 引擎事件流（纯映射）：message_delta 携带 stop_reason 结算，message_stop 收尾。 */
fun mapAnthropicSse(events: Sequence<SseEvent>): List<CloudStreamEvent> {
    val out = mutableListOf<CloudStreamEvent>()
    var settled = false
    for (e in events) {
        val m = decodeJsonObject(e.data, "Anthropic SSE data")
        if (m.get("type")?.asString == "error") {
            val err = m.get("error")
            throw CloudHttpException("云端流内错误: ${gsonScalar(err)}")
        }
        when (m.get("type")?.asString) {
            "content_block_start" -> {
                val index = m.get("index")
                if (!index.isJsonPrimitive) throw CloudProtocolException("content_block 缺 index")
                val block = m.get("content_block")
                if (block != null && block.isJsonObject && block.asJsonObject.get("type")?.asString == "tool_use") {
                    val id = block.asJsonObject.get("id")
                    val name = block.asJsonObject.get("name")
                    if (!id.isJsonPrimitive || !name.isJsonPrimitive) {
                        throw CloudProtocolException("tool_use 块缺 id/name")
                    }
                    out.add(CloudToolCallDelta(index = index.asInt, id = id.asString, name = name.asString))
                }
            }
            "content_block_delta" -> {
                val delta = m.get("delta")
                if (delta == null || !delta.isJsonObject) continue
                val index = m.get("index")
                if (!index.isJsonPrimitive) throw CloudProtocolException("content_block_delta 缺 index")
                when (delta.asJsonObject.get("type")?.asString) {
                    "text_delta" -> {
                        val text = delta.asJsonObject.get("text")
                        if (text != null && text.isJsonPrimitive && text.asString.isNotEmpty()) {
                            out.add(CloudTextDelta(text.asString))
                        }
                    }
                    "input_json_delta" -> {
                        val part = delta.asJsonObject.get("partial_json")
                        out.add(
                            CloudToolCallDelta(
                                index = index.asInt,
                                argumentsDelta = if (part != null && part.isJsonPrimitive) part.asString else "",
                            ),
                        )
                    }
                    else -> Unit // thinking_delta 等扩展类型：T1 不消费
                }
            }
            "message_delta" -> {
                val delta = m.get("delta")
                val stop = if (delta != null && delta.isJsonObject) delta.asJsonObject.get("stop_reason") else null
                if (stop != null && stop.isJsonPrimitive && !settled) {
                    settled = true
                    out.add(CloudDone(CloudFinishReason.fromAnthropic(stop.asString)))
                }
            }
            else -> Unit // message_start / message_stop / ping / content_block_stop：无事件产出
        }
    }
    if (!settled) {
        throw CloudProtocolException("流终止未交付 stop_reason（Anthropic 契约要求 message_delta 结算）")
    }
    return out
}

// —— Gson 辅助 ——

internal fun Map<String, Any?>.toGson(): JsonObject {
    val o = JsonObject()
    for ((k, v) in this) o.add(k, v.toGson())
    return o
}

internal fun Any?.toGson(): com.google.gson.JsonElement = when (this) {
    is String -> com.google.gson.JsonPrimitive(this)
    is Number -> com.google.gson.JsonPrimitive(this)
    is Boolean -> com.google.gson.JsonPrimitive(this)
    is Map<*, *> -> {
        val o = JsonObject()
        for ((k, v) in this) o.add(k as String, v.toGson())
        o
    }
    is List<*> -> {
        val a = com.google.gson.JsonArray()
        for (e in this) a.add(e.toGson())
        a
    }
    null -> com.google.gson.JsonNull.INSTANCE
    else -> com.google.gson.JsonPrimitive(toString())
}

/** 错误载荷标量化（Dart：err is Map ? err['message'] ?? err : err 的镜像）。 */
private fun gsonScalar(err: com.google.gson.JsonElement?): String =
    if (err != null && err.isJsonObject) {
        val msg = err.asJsonObject.get("message")
        if (msg != null && !msg.isJsonNull) msg.asString else err.asString
    } else if (err != null && err.isJsonPrimitive) {
        err.asString
    } else {
        err.toString()
    }
