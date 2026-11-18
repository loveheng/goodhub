package goodhub.core.mcp

/**
 * 通用领域消息模型（语义源 lib/core/chat_message_data.dart，契约逐位镜像）。
 * 纯数据契约——只含 role/content/toolCalls 原语，不感知任何 LLM 域类型。
 */

/** 工具调用原语（assistant 消息携带）。 */
data class ToolCallData(val id: String, val name: String, val argumentsJson: String)

/** 领域消息（transcript 序列的条目形态）。 */
sealed interface ChatMessageData

data class UserChatMessage(val content: String) : ChatMessageData

data class AssistantChatMessage(
    val content: String? = null,
    val toolCalls: List<ToolCallData> = emptyList(),
) : ChatMessageData

data class ToolResultChatMessage(
    val toolCallId: String,
    val content: String,
    val isError: Boolean = false,
) : ChatMessageData

/** 系统提示词内容（sampling 反向请求携带；transcript 口径不持久化）。 */
data class SystemChatMessage(val content: String) : ChatMessageData
