package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudToolSchema
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudHttpException
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudThinkingDelta
import goodhub.core.cloud.CloudToolCallDelta
import goodhub.core.cloud.CloudFinishReason
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * BYOK 云引擎直连（OpenAI chat.completions 兼容协议，对位 lib/llm/cloud/
 * cloud_llm.dart 的 HTTP 面）：SSE 流式解析 → CloudStreamEvent 序列。
 *
 * - **零新依赖**：HttpURLConnection 直连（:app 已有 java.net 面；禁 okhttp
 *   等新依赖未经确认）；
 * - SSE 口径：`data: {json}` 行 + `data: [DONE]` 终止；delta.content = 正文、
 *   delta.reasoning_content = 思考轨（展示 only）、delta.tool_calls[] = 工具增量；
 * - finish_reason 映射：stop→stop / toolCalls / length→length；
 * - 失败分类：HTTP 4xx/5xx → CloudHttpException(statusCode)（降级判据由
 *   CloudLeg 分类处置）；流中断 → CloudProtocolException。
 *
 * Anthropic 协议腿留同接口后续实现（ByokProfile.protocol 已留协议位）。
 */
class ByokCloudEngine(
    private val profile: ByokStoreBridge.ByokProfile,
    private val apiKey: String,
) : CloudLlmEngineFace {

    override val name: String = "${profile.name}·${profile.model}"

    override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?): Sequence<CloudStreamEvent> {
        // 同步解析为事件列表（消费面 CloudLeg.send 本就 .toList()；流式 onActivity
        // 心跳经逐行读取时触发）。
        val events = mutableListOf<CloudStreamEvent>()
        val url = URL("${profile.baseUrl.trimEnd('/')}/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            val body = GSON.toJson(
                linkedMapOf<String, Any?>(
                    "model" to profile.model,
                    "messages" to request.messages.map { encodeMessage(it) },
                    // OpenAI 兼容工具形状（Dart openai_chat_client.dart 口径镜像）：
                    // {type:"function", function:{name, description, parameters}}
                    // —— CloudToolSchema.toJson() 是 Anthropic 形状（input_schema），
                    // 直发即 HTTP 400（"A required tool parameter is missing" 实证）。
                    "tools" to request.tools.map { s ->
                        linkedMapOf<String, Any?>(
                            "type" to "function",
                            "function" to linkedMapOf<String, Any?>(
                                "name" to s.name,
                                "description" to s.description,
                                "parameters" to CloudToolSchema.canonicalParameters(s.parametersSchema),
                            ),
                        )
                    },
                    "stream" to true,
                    "temperature" to request.temperature,
                    "max_tokens" to request.maxTokens,
                ),
            )
            conn.outputStream.use { it.write(body.toByteArray()) }

            val status = conn.responseCode
            if (status >= 400) {
                val err = runCatching {
                    conn.errorStream?.readBytes()?.toString(Charsets.UTF_8)
                }.getOrNull()
                System.err.println("[DEGRADE] byok-cloud: HTTP $status $err")
                throw CloudHttpException(message = "HTTP $status $err", statusCode = status)
            }

            val reader = BufferedReader(InputStreamReader(conn.inputStream))
            val toolCalls = mutableMapOf<Int, ToolCallAcc>()
            var finishReason = CloudFinishReason.stop
            val dataLines = mutableListOf<String>()
            fun flushSse() {
                dataLines.forEach { data ->
                    if (data == "[DONE]") return@forEach
                    runCatching {
                        val chunk = GSON.fromJson(data, Map::class.java) as Map<*, *>
                        val choices = chunk["choices"] as? List<*> ?: return@runCatching
                        val choice = choices.firstOrNull() as? Map<*, *> ?: return@runCatching
                        val delta = choice["delta"] as? Map<*, *> ?: return@runCatching
                        (delta["reasoning_content"] as? String)?.let {
                            if (it.isNotEmpty()) events.add(CloudThinkingDelta(it))
                        }
                        (delta["content"] as? String)?.let {
                            if (it.isNotEmpty()) events.add(CloudTextDelta(it))
                        }
                        (delta["tool_calls"] as? List<*>)?.forEach { tc ->
                            (tc as? Map<*, *>)?.let { tm ->
                                val index = (tm["index"] as? Number)?.toInt() ?: 0
                                val fn = tm["function"] as? Map<*, *>
                                val acc = toolCalls.getOrPut(index) {
                                    ToolCallAcc(
                                        id = tm["id"] as? String ?: UUID.randomUUID().toString(),
                                        name = fn?.get("name") as? String ?: "",
                                    )
                                }
                                // 增量契约（CloudToolCallDelta：argumentsDelta 逐片追加）：
                                // 只发本片增量，禁发累计全量（消费面适配器逐片 append——
                                // 发全量即参数爆炸拼接，真机确认卡参数页实证）。
                                val before = acc.arguments.length
                                (fn?.get("arguments") as? String)?.let { acc.arguments.append(it) }
                                val increment = acc.arguments.substring(before)
                                events.add(
                                    CloudToolCallDelta(
                                        index = index,
                                        id = acc.id.takeIf { it.isNotEmpty() },
                                        name = acc.name.takeIf { it.isNotEmpty() },
                                        argumentsDelta = increment,
                                    ),
                                )
                            }
                        }
                        (choice["finish_reason"] as? String)?.let { raw ->
                            finishReason = CloudFinishReason.fromOpenAi(raw)
                        }
                    }
                }
                dataLines.clear()
            }
            reader.forEachLine { line ->
                when {
                    line.startsWith("data:") -> dataLines.add(line.removePrefix("data:").trim())
                    line.isBlank() && dataLines.isNotEmpty() -> flushSse()
                }
            }
            flushSse() // 收尾帧（无尾随空行的流）
            events.add(CloudDone(finishReason))
        } finally {
            conn.disconnect()
        }
        return events.asSequence()
    }

    /** OpenAI message 编码（role/content/tool_calls 三形状；协议无关形状映射）。 */
    private fun encodeMessage(m: goodhub.core.cloud.CloudChatMessage): Map<String, Any?> {
        val o = linkedMapOf<String, Any?>()
        when (m) {
            is goodhub.core.cloud.SystemMessage -> {
                o["role"] = "system"; o["content"] = m.content
            }
            is goodhub.core.cloud.UserMessage -> {
                o["role"] = "user"; o["content"] = m.content
            }
            is goodhub.core.cloud.AssistantMessage -> {
                o["role"] = "assistant"
                m.content?.let { o["content"] = it }
                if (m.toolCalls.isNotEmpty()) {
                    o["tool_calls"] = m.toolCalls.map { c ->
                        linkedMapOf<String, Any?>(
                            "id" to c.id,
                            "type" to "function",
                            "function" to linkedMapOf<String, Any?>(
                                "name" to c.name,
                                "arguments" to c.argumentsJson,
                            ),
                        )
                    }
                }
            }
            is goodhub.core.cloud.ToolResultMessage -> {
                o["role"] = "tool"
                o["tool_call_id"] = m.toolCallId
                o["content"] = m.content
            }
        }
        return o
    }

    private data class ToolCallAcc(
        var id: String,
        var name: String,
    ) {
        val arguments = StringBuilder()
    }
}

private val GSON = com.google.gson.Gson()
