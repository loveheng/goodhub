package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.CloudChatMessage
import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudThinkingDelta
import goodhub.core.cloud.CloudToolCallDelta
import goodhub.core.cloud.SystemMessage
import goodhub.core.cloud.ToolResultMessage
import goodhub.core.cloud.UserMessage
import goodhub.core.tool.AssembledToolCall

/** 云端引擎契约最小面（Dart CloudLlmEngine.name/send 镜像；:app 桥侧承载）。 */
interface CloudLlmEngineFace {
    val name: String
    fun send(request: CloudChatRequest, onActivity: (() -> Unit)? = null): Sequence<CloudStreamEvent>
}

/** D4 围栏分派（null = 无人值守 fail-closed）。 */
interface PiiFenceDelegate {
    fun onMaskBlocked(engineName: String, failureMessage: String, cause: Throwable): Boolean
}

/** 云引擎围栏装饰器：遮蔽出站 + 反向还原入站流（D1 单咽喉——端侧路径不设防）。 */
class FencedCloudEngine(
    private val inner: CloudLlmEngineFace,
    private val delegate: PiiFenceDelegate? = null,
    private val maskOverride: ((String) -> String)? = null,
) : CloudLlmEngineFace {

    /** D2：一个实例 = 一次 Run 的映射集（按 Run 装配的纪律）。 */
    private val session = PiiFence.Session()

    override val name: String = "fenced(${inner.name})"

    class PiiSendBlockedException(message: String, cause: Throwable? = null) : Exception(message, cause)

    override fun send(request: CloudChatRequest, onActivity: (() -> Unit)?): Sequence<CloudStreamEvent> {
        val masked = maskRequest(request)
        val textRestorer = session.streamRestorer()
        // 思考流独立 restorer：出站请求已遮蔽，模型思考里可能复述占位符——
        // 与正文流分开缓冲，防跨流串缓冲；Done 前先冲刷放行，保持事件顺序契约。
        val thinkingRestorer = session.streamRestorer()
        val argRestorers = mutableMapOf<Int, PiiFence.StreamRestorer>()
        return sequence {
            for (e in inner.send(masked, onActivity)) {
                when (e) {
                    is CloudThinkingDelta -> {
                        // 展示 only 透传：还原占位符后原样放行（失败不阻断思考流）。
                        val restored = runCatching { thinkingRestorer.push(e.text) }
                        val out = restored.getOrNull()
                        when {
                            restored.isFailure -> yield(e)
                            !out.isNullOrEmpty() -> yield(CloudThinkingDelta(out))
                            else -> {}
                        }
                    }

                    is CloudTextDelta -> {
                        val out = textRestorer.push(e.text)
                        if (out.isNotEmpty()) yield(CloudTextDelta(out))
                    }

                    is CloudToolCallDelta -> {
                        var args = e.argumentsDelta
                        if (args.isNotEmpty()) {
                            // 并行多工具调用按 index 各持缓冲，防跨流串缓冲
                            val r = argRestorers.getOrPut(e.index) { session.streamRestorer() }
                            args = r.push(args)
                        }
                        if (e.id != null || e.name != null || args.isNotEmpty()) {
                            yield(CloudToolCallDelta(index = e.index, id = e.id, name = e.name, argumentsDelta = args))
                        }
                    }

                    is CloudDone -> {
                        // 流收尾：先冲刷全部扣留缓冲再放行 Done（保持「每流恰一 Done」与事件顺序）。
                        val textTail = textRestorer.flush()
                        if (textTail.isNotEmpty()) yield(CloudTextDelta(textTail))
                        val thinkingTail = thinkingRestorer.flush()
                        if (thinkingTail.isNotEmpty()) yield(CloudThinkingDelta(thinkingTail))
                        for ((index, r) in argRestorers) {
                            val argsTail = r.flush()
                            if (argsTail.isNotEmpty()) {
                                yield(CloudToolCallDelta(index = index, argumentsDelta = argsTail))
                            }
                        }
                        yield(e)
                    }
                }
            }
        }
    }

    /** 出站遮蔽：逐消息遮蔽（AssistantMessage 成品工具入参历史同样遮蔽——重发须再遮）。 */
    private fun maskRequest(request: CloudChatRequest): CloudChatRequest {
        val messages: List<CloudChatMessage> = try {
            request.messages.map { m ->
                when (m) {
                    is SystemMessage -> SystemMessage(mask(m.content))
                    is UserMessage -> UserMessage(mask(m.content))
                    is AssistantMessage -> AssistantMessage(
                        content = m.content?.let { mask(it) },
                        toolCalls = m.toolCalls.map { c ->
                            AssembledToolCall(id = c.id, name = c.name, argumentsJson = mask(c.argumentsJson))
                        },
                    )
                    is ToolResultMessage -> ToolResultMessage(
                        toolCallId = m.toolCallId,
                        content = mask(m.content),
                        isError = m.isError,
                    )
                }
            }
        } catch (e: PiiFence.PiiMaskException) {
            val d = delegate
                ?: throw PiiSendBlockedException("PII 围栏失败且无人值守，fail-closed 拦截发送: ${e.message}", e)
            val approved = d.onMaskBlocked(inner.name, e.message ?: "", e)
            if (!approved) {
                throw PiiSendBlockedException("用户取消发送（PII 围栏失败: ${e.message}）", e)
            }
            return request // 明文发送一次：仅本次、不记忆不豁免（下次失败再确认）
        }
        return CloudChatRequest(
            messages = messages,
            tools = request.tools,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
        )
    }

    private fun mask(text: String): String {
        val override = maskOverride ?: return session.mask(text).text
        return override(text)
    }
}
