package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.mcp.AssistantChatMessage
import goodhub.core.mcp.ChatMessageData
import goodhub.core.mcp.SamplingEngine
import goodhub.core.mcp.SystemChatMessage
import goodhub.core.mcp.UserChatMessage

/**
 * sampling 反向推理引擎生产适配（反向 sampling 接线批；D3 临时会话语义：
 * 推理只用请求自带 messages + systemPrompt，无记忆沙盒注入、无 UI 轨迹——
 * 适配层只做消息货币映射与 TextDelta 聚合，路由/限流/审计归消费侧注入）。
 *
 * D2 收敛说明：completeCore 统一受理链（ai/complete 原语、per-caller 档案、
 * 死亡打断）归 ai-capability-export 移植批——当前生产装配走引擎直连路径
 * （samplingRequestHandler completeCore = null，Dart 过渡期同构）。
 */
class CloudSamplingEngineFace(
    private val cloud: CloudLlmEngineFace,
) : SamplingEngine {

    override val name: String get() = cloud.name

    override fun sendText(messages: List<ChatMessageData>, maxTokens: Int): List<String> {
        val req = CloudChatRequest(
            messages = messages.map(::toCloudMessage),
            maxTokens = maxTokens,
        )
        val events: Sequence<CloudStreamEvent> = cloud.send(req, onActivity = null)
        return events.filterIsInstance<CloudTextDelta>().map { it.text }.toList()
    }

    /** 消息货币映射（core ChatMessageData → 协议无关 CloudChatMessage；toolResult 不入 sampling 面——else 兜底降级为 user 帧留痕）。 */
    private fun toCloudMessage(m: ChatMessageData): goodhub.core.cloud.CloudChatMessage = when (m) {
        is SystemChatMessage -> goodhub.core.cloud.SystemMessage(m.content)
        is AssistantChatMessage -> goodhub.core.cloud.AssistantMessage(m.content ?: "")
        is UserChatMessage -> goodhub.core.cloud.UserMessage(m.content)
        else -> goodhub.core.cloud.UserMessage("[unsupported] ${m.javaClass.simpleName}")
    }
}
