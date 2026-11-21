package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * 工具可见性范围（语义源 lib/core/tool_visibility.dart，SDK 0.2.0 线级形态）。
 *
 * 线级形态（唯一权威口径）：`tools/list` 每个工具条目可携带
 * `_meta.goodhub.visibility`，取值 `"shared"` / `"private"`（小写短名）。
 *
 * 声明 ≠ 访问控制（责任边界，勿越界）：SDK 永不因本标记剔除 tools/list 条目、
 * 永不拦截 tools/call；过滤是客户端组织行为。真正的调用方可信性是另一条
 * 独立维度，不得与本标记合成一套安全边界。
 */
enum class ToolVisibility {
    /** 缺省值（default-deny）：标记字段缺失、形状异常或取值未知一律按此兜底。 */
    PRIVATE,

    /** 可进共享目录 / 可向外部 Agent（如经网关接入的 PC 客户端）暴露。 */
    SHARED,
}

const val TOOL_META_GOODHUB_NAMESPACE = "goodhub"
const val TOOL_VISIBILITY_KEY = "visibility"

/**
 * 解析工具条目的 `_meta` → [ToolVisibility]。
 * 缺失子树、goodhub 非对象、visibility 非字符串或取值未知 → PRIVATE
 * （保守缺省；未知取值不为 shared 即不放大暴露面）。
 */
fun parseToolVisibility(meta: JsonElement?): ToolVisibility {
    if (meta == null || !meta.isJsonObject) return ToolVisibility.PRIVATE
    val goodhub = meta.asJsonObject.get(TOOL_META_GOODHUB_NAMESPACE) ?: return ToolVisibility.PRIVATE
    if (!goodhub.isJsonObject) return ToolVisibility.PRIVATE
    val raw = goodhub.asJsonObject.get(TOOL_VISIBILITY_KEY) ?: return ToolVisibility.PRIVATE
    if (!raw.isJsonPrimitive || !raw.asJsonPrimitive.isString) return ToolVisibility.PRIVATE
    return if (raw.asString.trim().lowercase() == "shared") ToolVisibility.SHARED else ToolVisibility.PRIVATE
}

/**
 * 是否显式声明了 `_meta.goodhub.visibility`（字符串即算，取值合法性归
 * [parseToolVisibility] 裁决）——UI 三态 pill 的「显式 shared / 显式 private /
 * 未声明兜底」判据（语义源 Dart McpCatalogTool.fromSchema declared 投影）。
 */
fun parseToolVisibilityDeclared(meta: JsonElement?): Boolean {
    if (meta == null || !meta.isJsonObject) return false
    val goodhub = meta.asJsonObject.get(TOOL_META_GOODHUB_NAMESPACE) ?: return false
    if (!goodhub.isJsonObject) return false
    val raw = goodhub.asJsonObject.get(TOOL_VISIBILITY_KEY) ?: return false
    return raw.isJsonPrimitive && raw.asJsonPrimitive.isString
}
