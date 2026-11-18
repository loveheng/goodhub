package goodhub.core.cloud

import goodhub.core.tool.AssembledToolCall

/**
 * 云端 BYOK LLM 引擎契约与数据模型（Dart `cloud_llm.dart` 语义镜像，P1 云客户端
 * 族抽纯）。流式契约：每流**恰好一个** [CloudDone]；协议/传输失败以
 * [CloudLlmException] 子类终止，禁裸异常穿透。HTTP 传输面留平台侧，本包只承载
 * 纯映射（请求体构造 / SSE→事件流）。
 */

/** 云端异常基类（契约违规立即暴露，禁猜测性兜底）。 */
open class CloudLlmException(message: String) : RuntimeException(message)

class CloudHttpException(message: String, val statusCode: Int? = null) : CloudLlmException(message)

class CloudProtocolException(message: String) : CloudLlmException(message)

/** 结算原因（跨协议归一）。 */
enum class CloudFinishReason {
    /** 自然结束（OpenAI 'stop' / Anthropic 'end_turn'/'stop_sequence'）。 */
    stop,

    /** 要求执行工具后继续（OpenAI 'tool_calls' / Anthropic 'tool_use'）。 */
    toolCalls,

    /** 输出触达 token 上限。 */
    length,

    /** 内容安全拦截（OpenAI 'content_filter'）。 */
    contentFilter,

    /** 未识别的收尾原因（原样保底，禁丢弃——审计可见）。 */
    other;

    companion object {
        fun fromOpenAi(raw: String): CloudFinishReason = when (raw) {
            "stop" -> stop
            "tool_calls" -> toolCalls
            "length" -> length
            "content_filter" -> contentFilter
            else -> other
        }

        fun fromAnthropic(raw: String): CloudFinishReason = when (raw) {
            "end_turn", "stop_sequence" -> stop
            "tool_use" -> toolCalls
            "max_tokens" -> length
            else -> other
        }
    }
}

/** Prompt Caching 断点标记：Anthropic 显式打点；OpenAI 侧禁止序列化。 */
enum class CacheControl { ephemeral }

/** 会话消息（协议无关形状，各客户端自行映射到线格式）。 */
sealed class CloudChatMessage(val cacheControl: CacheControl? = null)

class SystemMessage(val content: String, cacheControl: CacheControl? = null) :
    CloudChatMessage(cacheControl)

class UserMessage(val content: String, cacheControl: CacheControl? = null) :
    CloudChatMessage(cacheControl)

/** 助手消息：纯文本，或（Agent Loop 多轮态）带成品 tool_calls 的结算消息。 */
class AssistantMessage(
    val content: String? = null,
    val toolCalls: List<AssembledToolCall> = emptyList(),
    cacheControl: CacheControl? = null,
) : CloudChatMessage(cacheControl)

/** 工具执行结果回传（OpenAI role=tool / Anthropic tool_result 块）。 */
class ToolResultMessage(
    val toolCallId: String,
    val content: String,
    val isError: Boolean = false,
) : CloudChatMessage()

/** 下发给模型的工具声明（MCP tools/list Schema 直通形状）。 */
data class CloudToolSchema(
    val name: String,
    val description: String,
    val parametersSchema: Map<String, Any?>,
) {
    /**
     * 规范云端序列化（G5 / SSOT §8.2，前缀缓存命中的隐藏前提）：一级键插入序
     * 固定 name → description → input_schema；parametersSchema 递归字典序归一。
     */
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "description" to description,
        "input_schema" to canonicalParameters(parametersSchema),
    )

    companion object {
        /** 递归按 key 字典序归一 JSON Schema（Map 键全排序；List 保序）。 */
        @JvmStatic
        fun canonicalParameters(schema: Map<String, Any?>): Map<String, Any?> =
            sortDeep(schema) as Map<String, Any?>

        private fun sortDeep(v: Any?): Any? = when (v) {
            is Map<*, *> -> buildMap {
                v.keys.map { it as String }.sorted().forEach { k -> put(k, sortDeep(v[k])) }
            }
            is List<*> -> v.map { sortDeep(it) }
            else -> v
        }
    }
}

/** 一次对话推理请求。 */
class CloudChatRequest(
    val messages: List<CloudChatMessage>,
    val tools: List<CloudToolSchema> = emptyList(),
    val temperature: Double? = null,
    /** 输出上限 token。OpenAI 可省略；Anthropic 必填（客户端兜协议缺省）。 */
    val maxTokens: Int? = null,
)

/** 流式事件：正文 token 与 tool_calls 分离。 */
sealed class CloudStreamEvent

data class CloudTextDelta(val text: String) : CloudStreamEvent()

/** 思考过程增量（OpenAI 兼容侧 reasoning_content）：展示 only，四不（不入历史/不过滤/不回放/不置 sawOutput）。 */
data class CloudThinkingDelta(val text: String) : CloudStreamEvent()

/** 工具调用增量：按 index 拼接；id/name 仅首个增量出现，argumentsDelta 逐片追加。 */
data class CloudToolCallDelta(
    val index: Int,
    val id: String? = null,
    val name: String? = null,
    val argumentsDelta: String = "",
) : CloudStreamEvent()

/** 结算事件：finish_reason 落定，每流恰好一次（缺失 = 协议违规）。 */
data class CloudDone(val finishReason: CloudFinishReason) : CloudStreamEvent()
