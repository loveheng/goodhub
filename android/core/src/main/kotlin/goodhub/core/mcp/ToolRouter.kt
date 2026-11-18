package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * ToolRouter：多 Server 工具路由（语义源 lib/mcp/tool_router.dart，F1.2
 * 命名空间隔离 + F1.9 海关门控，契约逐位镜像）。
 *
 * 海关规则（SDK 0.2.0 口径，2026-10-21 更正）：tools/list 条目的
 * `_meta.goodhub.visibility == "shared"` 才收集；字段缺失 / 形状异常 /
 * 取值未知一律按 private 兜底（default-deny），私有坚决不收集。旧口径
 * `annotations["x-mcp-export-to-shared"]` 已作废。
 *
 * 声明而非访问控制（责任边界）：本层永不因该标记剔除 tools/list 条目、
 * 永不拦截 tools/call；可见性不是安全边界。
 */

/** tools/list 单个工具条目（强类型解析；Schema 以 JSON 值树保留，禁 dynamic 穿总线）。 */
data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val readOnlyHint: Boolean = false,
    /** 可见性范围（`_meta.goodhub.visibility`；缺失即私有）。 */
    val visibility: ToolVisibility = ToolVisibility.PRIVATE,
) {
    companion object {
        fun parse(raw: JsonObject): McpTool {
            val nameEl = raw.get("name")
            val name = if (nameEl != null && nameEl.isJsonPrimitive && nameEl.asJsonPrimitive.isString) nameEl.asString else null
            if (name.isNullOrEmpty()) {
                throw McpProtocolException("tools/list entry missing name")
            }
            // coding-standards §5.6：双下划线仅作命名空间分隔符，工具名内禁用
            if (name.contains(NAMESPACE_SEPARATOR)) {
                throw McpProtocolException("tool name \"$name\" must not contain \"$NAMESPACE_SEPARATOR\" (namespace separator)")
            }
            val description = raw.strOrNull("description") ?: ""
            val schema = raw.get("inputSchema")
            val annotations = raw.get("annotations")
            var readOnly = false
            if (annotations != null && annotations.isJsonObject) {
                val ro = annotations.asJsonObject.get("readOnlyHint")
                if (ro != null && ro.isJsonPrimitive && ro.asJsonPrimitive.isBoolean) readOnly = ro.asBoolean
            }
            return McpTool(
                name = name,
                description = description,
                inputSchema = if (schema != null && schema.isJsonObject) schema.asJsonObject else JsonObject(),
                readOnlyHint = readOnly,
                // 可见性走 GoodHub 私有子树 `_meta.goodhub.visibility`（缺失即 private）。
                visibility = parseToolVisibility(raw.get("_meta")),
            )
        }

        /** 命名空间分隔符（host 侧 `__` 前缀是路由命名空间，不进线上名）。 */
        const val NAMESPACE_SEPARATOR = "__"
    }
}

private data class Routed(val serverId: String, val tool: McpTool)

class ToolRouter {
    private val clients = mutableMapOf<String, McpClientFace>()
    private val registry = mutableMapOf<String, Routed>()

    /** 挂载一个 Server：tools/list → 海关过滤 → 命名空间注册。 */
    fun mount(client: McpClientFace, serverId: String) {
        if (serverId.isEmpty() || serverId.contains(McpTool.NAMESPACE_SEPARATOR)) {
            throw McpProtocolException("invalid server id \"$serverId\" (non-empty, no \"__\")")
        }
        val result = client.call("tools/list")
        val tools = if (result != null && result.isJsonObject) result.asJsonObject.get("tools") else null
        if (tools == null || !tools.isJsonArray) {
            throw McpProtocolException("tools/list result lacks tools list")
        }
        for (entry in tools.asJsonArray) {
            if (!entry.isJsonObject) {
                throw McpProtocolException("tools/list entry is not an object")
            }
            val tool = McpTool.parse(entry.asJsonObject)
            if (tool.visibility != ToolVisibility.SHARED) continue // 非 shared = 私有，坚决不收集
            val namespaced = serverId + McpTool.NAMESPACE_SEPARATOR + tool.name
            if (registry.containsKey(namespaced)) {
                throw McpProtocolException("namespace collision: $namespaced")
            }
            registry[namespaced] = Routed(serverId, tool)
        }
        clients[serverId] = client
    }

    /** 共享目录（海关过滤后、命名空间化，字典序）。 */
    val catalog: List<String> get() = registry.keys.sorted()

    fun lookup(namespaced: String): McpTool? = registry[namespaced]?.tool

    fun call(namespaced: String, args: JsonObject = JsonObject()): JsonElement? {
        val routed = registry[namespaced]
            ?: throw McpProtocolException("unregistered tool: $namespaced")
        val client = clients[routed.serverId]
            ?: throw McpProtocolException("client missing for server: ${routed.serverId}")
        return client.call(routed.tool.name, args)
    }

    fun unmount(serverId: String) {
        clients.remove(serverId)
        registry.keys.removeAll { it.startsWith(serverId + McpTool.NAMESPACE_SEPARATOR) }
    }
}
