package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.time.Duration
import java.time.Instant

/**
 * sampling 反向推理消费面（语义源 lib/mcp/sampling.dart，D3 拍板配额语义 +
 * createMessage → 引擎单发映射，契约逐位镜像）。
 *
 * 临时会话语义：推理只用请求自带 messages + systemPrompt，无记忆沙盒注入、
 * 无 UI 轨迹。引擎经 [SamplingEngine] 最小端口注入，消息货币为 core
 * [ChatMessageData]。
 */

/** 单次输出硬顶（D3：宿主 maxTokens clamp；云端预算默认口径）。 */
const val SAMPLING_MAX_TOKENS_CAP = 1024

/**
 * D3 拍板配额：per-server 滑动窗口次数制——默认 20 次 / 60min；内存态不落盘
 * （重启清零，定位防滥用非计费）。超限抛 -32000（data 带 retry hint）。
 *
 * pool 分池：server 经 sampling params 平级字段 `pool`（Tier 1 私有约定）
 * 声明档位；**pool 是 server 传入的不可信值**——只有 [caps] 登记的档位名才
 * 分池，未登记 pool 归默认池与 serverKey 共享额度（防伪造 pool 名每名一池
 * 绕过限额）。
 */
class SamplingQuota(
    val maxPerWindow: Int = 20,
    val window: Duration = Duration.ofMinutes(60),
    caps: Map<String, Int> = mapOf("instant" to 60),
) {
    /** 分池档位覆盖表：pool 名 → 窗口次数上限。仅表内档位参与分池（白名单）。 */
    val caps: Map<String, Int> = caps.toMap()

    private val hits = mutableMapOf<String, MutableList<Instant>>()

    private fun resolveKey(serverKey: String, pool: String?): Pair<String, Int> {
        val pooled = !pool.isNullOrEmpty() && caps.containsKey(pool)
        return if (pooled) "$serverKey:$pool" to caps[pool]!! else serverKey to maxPerWindow
    }

    /**
     * 扣减一次配额：允许返回 null；拒绝返回建议重试等待时长。
     * 白名单判定在本方法内单点完成——伪造 pool 名在此归一，无第二判定处可漂移。
     */
    fun tryConsume(serverKey: String, now: Instant, pool: String? = null): Duration? {
        val (key, cap) = resolveKey(serverKey, pool)
        val list = hits.getOrPut(key) { mutableListOf() }
        list.removeAll { Duration.between(it, now) > window }
        if (list.size >= cap) {
            val retry = window - Duration.between(list.first(), now)
            return if (retry.isNegative) Duration.ZERO else retry
        }
        list.add(now)
        return null
    }

    /**
     * 只读预检（W5 调用方配额）：与 [tryConsume] 同一窗口/容量判定，但**不
     * 消耗额度**——频次消耗点归「实际产出」，受理段失败不计（K22）。
     * 禁在产出路径用它替代 tryConsume（预检+消耗分离，双消耗即重复扣）。
     */
    fun peek(serverKey: String, now: Instant, pool: String? = null): Duration? {
        val (key, cap) = resolveKey(serverKey, pool)
        val list = hits[key] ?: return null
        val live = list.filter { Duration.between(it, now) <= window }
        if (live.size >= cap) {
            val retry = window - Duration.between(live.first(), now)
            return if (retry.isNegative) Duration.ZERO else retry
        }
        return null
    }

    /**
     * 命中记录快照（epoch 毫秒；超窗条目就地清出）——ConversationArchive 落盘
     * 消费（防杀进程刷新额度）。
     */
    fun snapshotHits(now: Instant): Map<String, List<Long>> =
        hits.entries.associate { (k, v) ->
            k to v.filter { Duration.between(it, now) <= window }.map { it.toEpochMilli() }
        }

    /** 恢复落盘的命中记录（进程重启语义；超窗条目由 tryConsume 惰性清除）。 */
    fun restoreHits(restored: Map<String, List<Long>>) {
        hits.clear()
        for ((k, v) in restored) {
            hits[k] = v.map { Instant.ofEpochMilli(it) }.toMutableList()
        }
    }
}

/** D2 收敛：sampling 统一 complete 核心端口（路由/限流/审计单源在注入侧）。 */
fun interface SamplingCompleteCore {
    fun complete(instruction: String, input: String, maxTokens: Int?): CompleteCoreResult
    data class CompleteCoreResult(val text: String, val model: String)
}

/** sampling 反向推理引擎最小端口：单发文本推理 + 引擎名（临时会话语义由实现保证）。 */
interface SamplingEngine {
    val name: String

    /** 单发推理：产出正文增量（临时会话——无历史、无记忆注入）。 */
    fun sendText(messages: List<ChatMessageData>, maxTokens: Int): List<String>
}

/** sampling 反向请求处理器（McpClient.onServerRequest 对位）。 */
fun interface SamplingRequestHandler {
    /**
     * 反向请求处理（[emit] = 帧间下发通道，多帧 _async 承载批：受理链经此
     * 下发 progress phase 帧；null = 单帧形状——调用方无下行通道时保持兼容）。
     */
    fun handle(method: String, params: JsonElement?, emit: ((JsonObject) -> Unit)?): JsonObject?
}

/**
 * sampling/createMessage → 引擎单发推理 → MCP createMessage result 形状。
 * 配额超限抛 McpRpcException(-32000，data 带 retry hint)；参数违规 -32602；
 * 未知反向请求 -32601。推理异常原样上抛——由 client 回程层统一转 -32603 error 帧。
 *
 * D2 收敛：[completeCore] 非空时本处理器退化为统一 complete 受理链的**适配壳**
 * （messages 编排映射为 complete 语义：systemPrompt → instruction，对话消息 →
 * 角色前缀 transcript）；null = 过渡期引擎直连路径。生产装配必须传核心
 * （禁长期双路径）。
 */
fun samplingRequestHandler(
    engine: SamplingEngine,
    quota: SamplingQuota,
    serverKey: String,
    completeCore: SamplingCompleteCore? = null,
    now: () -> Instant = { Instant.now() },
): SamplingRequestHandler = SamplingRequestHandler { method, params, _ ->
    if (method != "sampling/createMessage") {
        throw McpRpcException(-32601, "未知反向请求: $method")
    }
    val p = if (params != null && params.isJsonObject) params.asJsonObject else JsonObject()
    val rawPool = p.get("pool")
    val denial = quota.tryConsume(
        serverKey,
        now(),
        pool = if (rawPool != null && rawPool.isJsonPrimitive && rawPool.asJsonPrimitive.isString) rawPool.asString else null,
    )
    if (denial != null) {
        throw McpRpcException(
            -32000,
            "sampling 配额超限（滑动窗口次数制）",
            JsonObject().apply {
                addProperty("hint", "retry after ${denial.seconds}s")
                addProperty("retry_after_seconds", denial.seconds)
            },
        )
    }
    val rawMax = p.get("maxTokens")
    val maxTokens = if (rawMax != null && rawMax.isJsonPrimitive && rawMax.asJsonPrimitive.isNumber &&
        rawMax.asInt > 0
    ) {
        minOf(rawMax.asInt, SAMPLING_MAX_TOKENS_CAP)
    } else {
        SAMPLING_MAX_TOKENS_CAP
    }
    val messages = mutableListOf<ChatMessageData>()
    val transcriptParts = mutableListOf<String>()
    val systemPrompt = p.get("systemPrompt")
    if (systemPrompt != null && systemPrompt.isJsonPrimitive && systemPrompt.asJsonPrimitive.isString &&
        systemPrompt.asString.isNotEmpty()
    ) {
        messages.add(SystemChatMessage(systemPrompt.asString))
    }
    val rawMessages = p.get("messages")
    if (rawMessages == null || !rawMessages.isJsonArray || rawMessages.asJsonArray.size() == 0) {
        throw McpRpcException(-32602, "sampling/createMessage 缺少 messages")
    }
    for (m in rawMessages.asJsonArray) {
        if (!m.isJsonObject) {
            throw McpRpcException(-32602, "sampling messages 含非对象条目")
        }
        val o = m.asJsonObject
        val contentEl = o.get("content")
        val text = if (contentEl != null && contentEl.isJsonObject) contentEl.asJsonObject.get("text") else null
        if (text == null || !text.isJsonPrimitive || !text.asJsonPrimitive.isString) {
            throw McpRpcException(-32602, "sampling message 缺少 text 内容")
        }
        messages.add(
            if (o.get("role")?.isJsonPrimitive == true && o.get("role").asJsonPrimitive.asString == "assistant") {
                AssistantChatMessage(content = text.asString)
            } else {
                UserChatMessage(text.asString)
            }
        )
        // D2 适配壳 transcript（角色前缀；与 messages 解析同轮单遍——禁二次遍历双源）。
        val role = o.get("role")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: "user"
        transcriptParts.add("[$role] ${text.asString}")
    }
    if (completeCore != null) {
        val core = completeCore.complete(
            instruction = if (systemPrompt != null && systemPrompt.isJsonPrimitive &&
                systemPrompt.asJsonPrimitive.isString && systemPrompt.asString.isNotEmpty()
            ) systemPrompt.asString else "完成对话中的用户请求，直接输出结果，无寒暄前缀、无解释包裹",
            input = transcriptParts.joinToString("\n\n"),
            maxTokens = maxTokens,
        )
        return@SamplingRequestHandler JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("model", core.model)
            add("content", JsonObject().apply {
                addProperty("type", "text")
                addProperty("text", core.text)
            })
        }
    }
    // 单发推理：聚合正文（临时会话——无历史、无记忆注入）。
    val buf = StringBuilder()
    for (chunk in engine.sendText(messages = messages, maxTokens = maxTokens)) {
        buf.append(chunk)
    }
    JsonObject().apply {
        addProperty("role", "assistant")
        addProperty("model", engine.name)
        add("content", JsonObject().apply {
            addProperty("type", "text")
            addProperty("text", buf.toString())
        })
    }
}
