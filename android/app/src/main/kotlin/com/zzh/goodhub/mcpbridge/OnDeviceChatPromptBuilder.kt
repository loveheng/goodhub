package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.CloudChatMessage
import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.SystemMessage
import goodhub.core.cloud.ToolResultMessage
import goodhub.core.cloud.UserMessage
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * 端侧对话 prompt 构造（多轮 ChatML 消息序列）Kotlin 对位（语义源
 * lib/llm/on_device_chat_prompt.dart + hybrid_route_probes.buildDevicePrompt +
 * on_device_history_policy_store.dart，契约逐位镜像；native-migration P3 剩余面
 * 之「buildDevicePrompt/HistoryPolicySelection 裁剪链随端侧 prompt builder 接线」
 * 增量件）。
 *
 * 保留的三个纯逻辑职责（与 Dart 同源）：
 * 1. system 合并（多条 → 一条）+ ChatML 控制 token 清洗；
 * 2. 历史字符预算裁剪（策略族承接口径见 [HistoryPolicy.kt]）；
 * 3. 序列化 = `[{"role":"system"|"user"|"assistant","content":"..."}]`，
 *    角色由 `:engine` 侧 ChatMLComposer 模板承载。
 */

/** ChatML 控制 token（Qwen 系）：出现在任何正文里都会破坏模板边界。 */
private val kChatMLControlToken =
    Regex("<\\|(?:im_start|im_end|im_sep|endoftext)\\|>")

/** 清洗 ChatML 控制 token（模板拥有方的最后一道防线）。 */
fun sanitizeChatMLControlTokens(text: String): String =
    text.replace(kChatMLControlToken, "")

/** 历史轮次字符预算（超出从最早一轮起裁剪）——2B 模型 KV-Cache 推理窗口约束。 */
const val K_ON_DEVICE_HISTORY_CHAR_BUDGET = 1200

/** 输出预留 512：与 GenerationConfig.maxTokens 默认值对齐。 */
const val K_CONTEXT_OUTPUT_RESERVE_TOKENS = 512

/** 系统+用户预留 256：system 指令 ~64 + 当前 user 轮弹性。 */
const val K_CONTEXT_SYSTEM_USER_RESERVE_TOKENS = 256

/** 消息序列 → (合并后的 system 段, 时序轮次)：拆分单源。 */
fun splitChatPromptTurns(
    messages: List<CloudChatMessage>
): Pair<List<String>, List<HistoryTurn>> {
    val systemParts = mutableListOf<String>()
    val turns = mutableListOf<HistoryTurn>()
    for (m in messages) {
        when (m) {
            is SystemMessage -> if (m.content.isNotBlank()) systemParts.add(m.content)
            is UserMessage -> if (m.content.isNotBlank()) turns.add(HistoryTurn("user", m.content))
            is AssistantMessage -> {
                val c = m.content
                if (c != null && c.isNotBlank()) turns.add(HistoryTurn("assistant", c))
            }
            is ToolResultMessage -> if (m.content.isNotBlank()) turns.add(HistoryTurn("user", m.content))
        }
    }
    return Pair(systemParts, turns)
}

/**
 * 异步构造端侧对话消息序列（JSON 数组字符串，跨 AIDL 契约 = promptJson）。
 *
 * 规则：全 SystemMessage 合并为一条（\n\n 分隔）；user/assistant/工具结果按序
 * 保留独立消息；全部 content 清洗 ChatML 控制 token；历史超预算交
 * [historyPolicy] 选取（默认 ① 滑窗 = 存量同源行为）。
 *
 * [contextTokens]（模型上下文窗口）非 null 时历史预算按
 * `contextTokens - 输出预留 - 系统+用户预留` 动态推导；null = 保持全局
 * [K_ON_DEVICE_HISTORY_CHAR_BUDGET]（存量 GenieX 系口径）。
 */
fun buildOnDeviceChatPromptJson(
    messages: List<CloudChatMessage>,
    contextTokens: Int? = null,
    historyPolicy: OnDeviceHistoryPolicy = DropOldestHistoryPolicy(),
): String {
    val (systemParts, turns) = splitChatPromptTurns(messages)
    val out = JsonArray()
    // dropsSystem（2026-11-03 ⓪ 真裸语义）：策略要求连 system 一起丢。
    if (systemParts.isNotEmpty() && !historyPolicy.dropsSystem) {
        out.add(
            JsonObject().apply {
                addProperty("role", "system")
                addProperty("content", sanitizeChatMLControlTokens(systemParts.joinToString("\n\n")))
            }
        )
    }
    val budget = deriveHistoryBudget(contextTokens)
    val selected = historyPolicy.select(turns, budget)
    for ((role, content) in selected) {
        out.add(
            JsonObject().apply {
                addProperty("role", role)
                addProperty("content", sanitizeChatMLControlTokens(content))
            }
        )
    }
    return out.toString()
}

/** 历史预算 = 模型感知动态推导（contextTokens 在场）或全局字符预算（存量口径）。 */
fun deriveHistoryBudget(contextTokens: Int?): Int =
    contextTokens?.let {
        (it - K_CONTEXT_OUTPUT_RESERVE_TOKENS - K_CONTEXT_SYSTEM_USER_RESERVE_TOKENS)
            .coerceIn(200, 1 shl 30)
    } ?: K_ON_DEVICE_HISTORY_CHAR_BUDGET

/**
 * 历史策略选择持久化 + 解析器 Kotlin 对位（语义源
 * lib/llm/on_device_history_policy_store.dart）。
 *
 * 策略挂模型本身：每模型独立一档（键 = dirName 身份锚点）。平台偏好存储
 * 经 [prefsReader] 注入（生产 = SharedPreferences getString 对位；同步读，
 * 与 Dart SharedPreferences.getInstance 异步面语义等价——坏/缺读一律落侧别默认）。
 */
object HistoryPolicyIds {
    /** ⓪ 裸 prompt（对照实验 / 无状态单发）。 */
    const val BARE = "bare"

    /** ① 滑窗丢最老（云端存量默认）。 */
    const val DROP_OLDEST = "drop_oldest"

    /** ② 锚点+近窗（≥2k 窗口推荐）。 */
    const val ANCHOR_RECENT = "anchor_recent"

    /** ③ 滚动摘要（实验位，≥4k 窗口）。 */
    const val ROLLING_SUMMARY = "rolling_summary"

    /** 全部合法 id（存储校验白名单）。 */
    val ALL = setOf(BARE, DROP_OLDEST, ANCHOR_RECENT, ROLLING_SUMMARY)
}

object HistoryPolicySelection {
    private const val KEY_PREFIX = "llm.history_policy.model."

    /** 端侧默认策略 = ⓪ 真裸（用户拍板 2026-11-03：复读触发器整根拔除）。 */
    const val K_DEVICE_DEFAULT_POLICY_ID = HistoryPolicyIds.BARE

    /** 云端默认策略 = ① 滑窗（存量零变化）。 */
    const val K_CLOUD_DEFAULT_POLICY_ID = HistoryPolicyIds.DROP_OLDEST

    /** 偏好键（锚点拼装单源：端侧 dirName / 云端 profile id 共用命名空间）。 */
    fun keyFor(modelKey: String): String = "$KEY_PREFIX$modelKey"

    /**
     * 读某模型的历史策略偏好：prefs > 侧别默认（端侧 ⓪ / 云端 ①）。
     * 非法 id / prefs 不可达 → 侧别默认。
     */
    fun readForModel(
        modelKey: String,
        prefsReader: ((String) -> String?)? = null,
        device: Boolean = false,
    ): String {
        if (prefsReader != null) {
            val id = try {
                prefsReader(keyFor(modelKey))
            } catch (e: Exception) {
                null // DEGRADE: prefs 不可达 → 默认
            }
            if (id != null && id in HistoryPolicyIds.ALL) return id
        }
        return if (device) K_DEVICE_DEFAULT_POLICY_ID else K_CLOUD_DEFAULT_POLICY_ID
    }

    /**
     * 解析偏好 id → 策略实例。③ 摘要器注入位缺省时选 ③ 显式回落 ①——
     * 实验位未通电不假装可用。
     */
    fun resolve(id: String, summarizer: HistorySummarizer? = null): OnDeviceHistoryPolicy =
        when (id) {
            HistoryPolicyIds.BARE -> BarePromptHistoryPolicy()
            HistoryPolicyIds.ANCHOR_RECENT -> AnchorAndRecentHistoryPolicy()
            HistoryPolicyIds.ROLLING_SUMMARY -> {
                val s = summarizer
                if (s == null) DropOldestHistoryPolicy()
                else RollingSummaryHistoryPolicy(summarize = s)
            }
            HistoryPolicyIds.DROP_OLDEST -> DropOldestHistoryPolicy()
            else -> DropOldestHistoryPolicy()
        }
}

/**
 * 构造端侧实际载荷并给出裁剪后内容字符数（send 主路径与旁路兜底共用单源，
 * 禁二次构造 / 禁两套估法）——buildDevicePrompt Kotlin 对位。
 *
 * `contentChars` = 各 content 字符长度之和（estimateTokens 字符级上界口径），
 * 不含 +64 JSON 脚手架开销——判据侧由 CapabilityRouter.onDeviceInputOverflows
 * 统一补齐，禁在此重复计入。
 *
 * [prefsReader]：历史策略偏好读取注入位（null = 策略恒侧别默认——端侧 ⓪）。
 * [policySummarizer]：③ 摘要器注入位（缺省 = ③ 回落 ①）。
 */
fun buildDevicePrompt(
    request: CloudChatRequest,
    selected: RouteProbes.ModelOption?,
    prefsReader: ((String) -> String?)? = null,
    policySummarizer: HistorySummarizer? = null,
): RouteProbes.DevicePrompt {
    val model = selected
    val deviceKey = model?.dirName ?: "device-default"
    val devicePolicyId = HistoryPolicySelection.readForModel(
        deviceKey, prefsReader = prefsReader, device = true,
    )
    val policy = HistoryPolicySelection.resolve(devicePolicyId, summarizer = policySummarizer)
    val promptJson = buildOnDeviceChatPromptJson(
        request.messages,
        contextTokens = model?.contextTokens,
        historyPolicy = policy,
    )
    var contentChars = 0
    val arr = com.google.gson.JsonParser.parseString(promptJson).asJsonArray
    for (m in arr) {
        contentChars += (m as? JsonObject)?.get("content")?.asString?.length ?: 0
    }
    return RouteProbes.DevicePrompt(
        promptJson = promptJson,
        contentChars = contentChars,
        selectedModel = model,
    )
}
