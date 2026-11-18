package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Server 能力协商结果与 Tier 2 静态摘要（语义源 lib/mcp/server_capabilities.dart）。
 * 契约 SSOT：goodshare 仓 ai-app-split.md §3.6（Tier 分类）。
 * 解析防御口径：字段缺省 = 无该能力 = Polyfill 接管——降级是默认行为，
 * 不抛异常；仅 result 整体非对象才算协议违规。
 */

/** 宿主发起 initialize 所用的协议版本（MCP 2025-06-18）。 */
const val MCP_PROTOCOL_VERSION = "2025-06-18"

/** Tier 2 静态摘要字符预算硬封顶（architecture §14 C-4）。 */
const val STATIC_SUMMARY_BUDGET = 500

/** initialize 握手结果（MCP 2025-06-18）：capabilities + serverInfo + instructions。 */
data class ServerCapabilities(
    val protocolVersion: String,
    val hasTools: Boolean,
    val hasPrompts: Boolean,
    val hasResources: Boolean,
    val hasSampling: Boolean = false,
    val hasSubscriptions: Boolean = false,
    val serverName: String? = null,
    val serverVersion: String? = null,
    val instructions: String? = null,
) {
    /** Tier 1 = 接缝契约全量（prompts+resources 声明齐全）。progress 不入 capabilities。 */
    val isTier1: Boolean get() = hasPrompts && hasResources

    /** Tier 2 = vanilla MCP（仅 tools）——宿主 Polyfill 接管。 */
    val isTier2: Boolean get() = !isTier1

    companion object {
        fun parse(result: JsonElement?): ServerCapabilities {
            if (result == null || !result.isJsonObject) {
                throw McpProtocolException("initialize result is not an object")
            }
            val o = result.asJsonObject
            val caps = o.get("capabilities")
            fun has(key: String): Boolean = caps != null && caps.isJsonObject && caps.asJsonObject.get(key) != null
            val resources = if (caps != null && caps.isJsonObject) caps.asJsonObject.get("resources") else null
            val serverInfo = o.get("serverInfo")

            fun str(el: JsonElement?, key: String): String? =
                if (el != null && el.isJsonObject) {
                    val v = el.asJsonObject.get(key)
                    if (v != null && v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
                } else null

            val protocolVersion = o.get("protocolVersion")?.takeIf {
                it.isJsonPrimitive && it.asJsonPrimitive.isString
            }?.asString ?: MCP_PROTOCOL_VERSION

            return ServerCapabilities(
                protocolVersion = protocolVersion,
                hasTools = has("tools"),
                hasPrompts = has("prompts"),
                hasResources = has("resources"),
                hasSampling = has("sampling"),
                hasSubscriptions = resources != null && resources.isJsonObject &&
                    resources.asJsonObject.get("subscribe")?.isJsonPrimitive == true &&
                    resources.asJsonObject.get("subscribe").asJsonPrimitive.isBoolean &&
                    resources.asJsonObject.get("subscribe").asJsonPrimitive.asBoolean,
                serverName = str(serverInfo, "name"),
                serverVersion = str(serverInfo, "version"),
                instructions = if (o.get("instructions") != null &&
                    o.get("instructions").isJsonPrimitive &&
                    o.get("instructions").asJsonPrimitive.isString
                ) o.get("instructions").asString else null,
            )
        }
    }
}

/**
 * Tier 2 首次挂载的静态摘要：读 tools/list 前 3 个工具 name+description 拼接；
 * 超预算机械截断 + 省略号；产出恒带「自动生成」标注。
 */
fun buildStaticSummary(tools: List<Pair<String, String>>): String {
    val joined = tools.take(3).joinToString("；") { (name, description) ->
        "$name: ${description.ifEmpty { "（无描述）" }}"
    }
    val body = if (joined.length <= STATIC_SUMMARY_BUDGET) joined else joined.substring(0, STATIC_SUMMARY_BUDGET) + "…"
    return "（自动生成）$body"
}
