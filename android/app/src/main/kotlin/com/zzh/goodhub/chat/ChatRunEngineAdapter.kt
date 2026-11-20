package com.zzh.goodhub.chat

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.CloudChatMessage
import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudThinkingDelta
import goodhub.core.cloud.CloudToolCallDelta
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.SystemMessage
import goodhub.core.cloud.ToolResultMessage
import goodhub.core.cloud.UserMessage
import goodhub.core.loop.Engine
import goodhub.core.loop.EngineEvent
import goodhub.core.loop.ToolCall
import goodhub.core.loop.ToolResult

/**
 * 引擎适配器（P5｜3 混合推理接线）：把 mcpbridge 装配出的 EngineFace（hybrid
 * send 请求面）适配为 :core AgentLoop 的 Engine 轮接口——
 *
 * - **轮间 transcript 推进**：AgentLoop 的 round(turns) 无参、不喂回结果——
 *   适配器自持 transcript（System + User + Assistant(toolCalls) + ToolResult），
 *   tool 结果经 [appendToolResult] 由桥面在 LoopToolCallFinished 映射时回填
 *   （配对完整是恢复/续跑前提，architecture §12）；
 * - **流事件映射**：CloudTextDelta→TextFrame（逐帧透传，AgentLoop 侧 append）、
 *   CloudToolCallDelta→聚合收齐后 ToolCallFrame、CloudDone→Done(reason 映射
 *   tool_calls→toolCalls / 其余 stop)；
 * - **思考轨不进历史**（D8 契约）：CloudThinkingDelta 直接丢弃（展示 only，
 *   语义源 lib/llm/cloud/cloud_llm.dart CloudThinkingDelta 注释）。
 */
class ChatRunEngineAdapter(
    private val engineFace: EngineFace,
    private val tools: List<goodhub.core.cloud.CloudToolSchema> = emptyList(),
    systemPrompt: String,
    userPrompt: String,
) : Engine {

    /** 引擎请求面（mcpbridge 装配面：hybrid 云腿/端腿 send 镜像）。 */
    fun interface EngineFace {
        fun send(request: CloudChatRequest): List<CloudStreamEvent>
    }

    /** 轮间 transcript（System + User + Assistant(toolCalls) + ToolResult 配对）。 */
    private val transcript = mutableListOf<CloudChatMessage>()

    init {
        transcript.add(SystemMessage(systemPrompt))
        transcript.add(UserMessage(userPrompt))
    }

    /** tool 结果回填（桥面 LoopToolCallFinished 映射时调用：配对语义）。 */
    fun appendToolResult(call: ToolCall, result: goodhub.core.loop.ToolResult) {
        // Assistant(toolCalls) 已在 round 内聚合 toolCalls 时入轨；此处补 ToolResult。
        transcript.add(ToolResultMessage(toolCallId = call.id, content = result.content, isError = result.isError))
    }

    /** 本轮聚合中的 toolCalls（send 前入 Assistant 消息）。 */
    private val pendingToolCalls = mutableListOf<AssembledCall>()

    private data class AssembledCall(val id: String, val name: String, val argumentsJson: StringBuilder)

    override fun round(round: Int): List<EngineEvent> {
        val events = mutableListOf<EngineEvent>()
        // 上轮聚合的 toolCalls 先入 Assistant（配对前提：Assistant(tool_calls) → ToolResult*）。
        if (pendingToolCalls.isNotEmpty()) {
            transcript.add(
                AssistantMessage(
                    content = null,
                    toolCalls = pendingToolCalls.map {
                        goodhub.core.tool.AssembledToolCall(it.id, it.name, it.argumentsJson.toString())
                    },
                ),
            )
            pendingToolCalls.clear()
        }
        val stream = engineFace.send(CloudChatRequest(messages = transcript.toList(), tools = tools))
        var textBuffer = StringBuilder()
        var toolCallsAggregated = false
        var done: CloudDone? = null
        for (e in stream) {
            when (e) {
                is CloudTextDelta -> {
                    textBuffer.append(e.text)
                    events.add(EngineEvent.TextFrame(e.text))
                }
                is CloudThinkingDelta -> { /* 思考轨不进历史（D8）：展示态由 UI 侧自持 */ }
                is CloudToolCallDelta -> {
                    toolCallsAggregated = true
                    val call = pendingToolCalls.firstOrNull { it.id == e.id }
                        ?: AssembledCall(
                            id = e.id ?: "call_${pendingToolCalls.size + 1}",
                            name = e.name ?: "",
                            argumentsJson = StringBuilder(),
                        ).also { pendingToolCalls.add(it) }
                    if (e.name != null && call.name.isEmpty()) {
                        call.argumentsJson.clear() // 首帧修正占位
                    }
                    call.argumentsJson.append(e.argumentsDelta)
                }
                is CloudDone -> done = e
            }
        }
        // 聚合结算 flush（架构债 #29 补线）：每调用恰一帧 + 全量 argumentsJson——
        // ToolCallFrame 是 Loop 的执行触发器，分片逐 delta 发帧会导致重复执行；
        // 入参聚合在适配层收口（Dart accumulator 语义对位）。
        for (c in pendingToolCalls) {
            events.add(EngineEvent.ToolCallFrame(c.id, c.name, c.argumentsJson.toString()))
        }
        done?.let {
            events.add(
                EngineEvent.Done(
                    reason = if (it.finishReason == goodhub.core.cloud.CloudFinishReason.toolCalls) "toolCalls" else "stop",
                ),
            )
        }
        // 纯文本轮：文本入 transcript（Assistant 结算消息）。
        if (!toolCallsAggregated && textBuffer.isNotEmpty()) {
            transcript.add(AssistantMessage(content = textBuffer.toString()))
        }
        return events
    }
}
