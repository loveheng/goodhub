package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpException
import goodhub.core.mcp.McpProtocolException
import goodhub.core.mcp.SseFrameHandlers
import goodhub.core.mcp.parseToolVisibility
import goodhub.core.mcp.parseToolVisibilityDeclared
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.McpToolFaceMirror
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolSchemaMirror

/**
 * 本地插件单 Server 工具面（native-migration 插件挂载批；语义源 pre-p5-dart-archive
 * `lib/coordinator/mcp_tool_face.dart`，契约逐位镜像）。实现 :core
 * [McpToolFaceMirror]（ToolRouter 前缀隔离的消费面）。
 *
 * 镜像契约：
 * - `tools/list` 分页拉全（nextCursor 循环，Tier 2 单页自然结束）→ 缓存裸名
 *   schemas（name 缺失 = 契约违规立即抛；description/inputSchema 可缺省防御解析）；
 *   **能力全集直达**：逐条全收绝不做剔除，可见性只解析不裁决（`_meta.goodhub.visibility`，
 *   缺失即 private）；annotations 原文保留（L1/L2 网关分类裁决源）；
 * - `tools/call`：入参 JSON 损坏/非 object → isError 回填自纠（不抛）；进度消费方
 *   在场或 server 声明 sampling → 流式（进度/反向帧通道）；结果 = MCP content
 *   信封 text 块拼接，isError 原样；McpException → isError 自纠不抛；
 * - progress 多路复用（构造回调 + 运行期监听器依序发射）+ cancel 通知下发
 *   （Abort 级联 ③：notifications/cancelled 对全部在途流式请求）。
 */
class LocalPluginFace(
    /** 来源 Server 标识（ToolRouter 前缀路由 / $ref 跨源判定锚点）。 */
    val serverId: String,
    private val client: McpClientCore,
    /** ops 审计汇（N4 全链路；null = 不审计。审计失败 DEGRADE 留痕不阻断工具）。 */
    private val opsAudit: ((tool: String, ok: Boolean, error: String?) -> Unit)? = null,
    /**
     * HTTP/SSE 路反向请求处理器（反向 sampling 接线批：sampling/createMessage
     * 等带 id 带 method 帧 → 宿主应答；null = -32601 拒绝——McpClientCore
     * answerServerRequest 统一回程）。Binder 路归 [LocalPluginTransport.reverseHandler]。
     */
    val serverRequestHandler: goodhub.core.mcp.ServerRequestHandler? = null,
) : McpToolFaceMirror {

    @Volatile private var schemasRef: List<ToolSchemaMirror> = emptyList()

    /** 最近一次 listTools 结果（裸名；同步只读视图）。 */
    override val cachedSchemas: List<ToolSchemaMirror> get() = schemasRef

    /** 进度监听器（运行期多路复用；发射序 = 注册序，仅观测用）。 */
    private val progressListeners = mutableListOf<ProgressCallback>()

    /** 在途计数（execute 进入 +1 结束 -1，含非流式 POST 在途）。 */
    private var activeCalls = 0

    /** 在途流式请求 id 集（cancelActiveRequest 的取消目标）。 */
    private val streamingIds = mutableSetOf<Int>()

    val inFlightCount: Int get() = synchronized(this) { activeCalls }

    fun addProgressListener(listener: ProgressCallback) {
        synchronized(progressListeners) { progressListeners.add(listener) }
    }

    fun removeProgressListener(listener: ProgressCallback) {
        synchronized(progressListeners) { progressListeners.remove(listener) }
    }

    /** 进度扇出单点：监听器依序发射（构造期回调由运行时注册进监听器集）。 */
    private fun emitProgress(tool: String, progress: Double, total: Double?, message: String?) {
        val snapshot = synchronized(progressListeners) { progressListeners.toList() }
        for (l in snapshot) {
            runCatching { l.onProgress(tool, progress, total, message) }
        }
    }

    private fun hasProgressConsumer(): Boolean =
        synchronized(progressListeners) { progressListeners.isNotEmpty() }

    /**
     * tools/list 分页拉全（nextCursor 循环）→ 缓存裸名 schemas。
     * 契约违规（缺 name / 缺 tools 数组）立即抛（挂载路径 close + 通告）。
     */
    fun listTools() {
        val out = mutableListOf<ToolSchemaMirror>()
        var cursor: String? = null
        do {
            val params = cursor?.let { JsonObject().apply { addProperty("cursor", it) } }
            val result = client.call("tools/list", params)
                ?: throw McpProtocolException("tools/list result is null")
            if (!result.isJsonObject) throw McpProtocolException("list result is not an object")
            val obj = result.asJsonObject
            val tools = obj.get("tools")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw McpProtocolException("tools/list missing tools array")
            for (t in tools) {
                if (!t.isJsonObject) continue
                val name = t.asJsonObject.strOrNull("name")
                    ?: throw McpProtocolException("tool entry missing name")
                out += ToolSchemaMirror(
                    name = name,
                    description = t.asJsonObject.strOrNull("description") ?: "",
                    parametersSchema = t.asJsonObject.get("inputSchema")
                        ?.takeIf { it.isJsonObject }?.toString(),
                    visibility = parseToolVisibility(t.asJsonObject.get("_meta")).name.lowercase(),
                    visibilityDeclared = parseToolVisibilityDeclared(t.asJsonObject.get("_meta")),
                    annotations = flatAnnotationMap(t.asJsonObject.get("annotations")),
                )
            }
            val next = obj.get("nextCursor")
            cursor = next?.takeIf {
                it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.isNotEmpty()
            }?.asString
        } while (cursor != null)
        schemasRef = out.toList()
    }

    /**
     * resources/read 桥（模板任务消费通道）：goodshare://templates/{id} 的派生 skill
     * 只读视图（ai-template.md §6 契约——claim 显式回 template_id、宿主经此取 skill）。
     * tools 面正交的资源通道：Face 既有 execute 仅 tools/call，模板 skill 无工具可取。
     * 模板不存在/URI 非法按 MCP 错误抛出，调用方 runCatching 兜。 */
    fun readResource(uri: String): String {
        val result = client.call("resources/read", JsonObject().apply { addProperty("uri", uri) })
        val obj = result?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw McpProtocolException("resources/read result is null")
        val texts = mutableListOf<String>()
        val contents = obj.get("contents")
        if (contents != null && contents.isJsonArray) {
            for (c in contents.asJsonArray) {
                if (c.isJsonObject) {
                    c.asJsonObject.strOrNull("text")?.let { texts.add(it) }
                }
            }
        }
        return texts.joinToString("\n")
    }

    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        val result = executeInner(call)
        val audit = opsAudit
        if (audit != null) {
            runCatching { audit(call.name, !result.isError, if (result.isError) result.content.take(200) else null) }
                .onFailure { System.err.println("[DEGRADE] local-plugin-face: ops audit failed: $it") }
        }
        return result
    }

    private fun executeInner(call: AssembledToolCall): ToolExecutionResult {
        synchronized(this) { activeCalls++ }
        var streamId: Int? = null
        try {
            val args: JsonElement = try {
                if (call.argumentsJson.trim().isEmpty()) JsonObject()
                else JsonParser.parseString(call.argumentsJson)
            } catch (e: Exception) {
                // 入参 JSON 损坏回填 isError 让模型自纠（不抛——抛错由执行环统一兜）。
                return ToolExecutionResult(
                    content = "工具入参 JSON 损坏: ${e.message}（请修正 JSON 后重试）",
                    isError = true,
                )
            }
            if (!args.isJsonObject) {
                return ToolExecutionResult(content = "工具入参必须是 JSON object", isError = true)
            }
            val params = JsonObject().apply {
                addProperty("name", call.name)
                add("arguments", args.asJsonObject)
            }
            // server 声明 sampling 时强制流式（反向请求帧需要帧间夹带通道）；
            // onProgress 维持既有 opt-in；两者皆无 = 普通 call（Tier 2 零破坏）。
            val samplingDeclared = runCatching { client.negotiate().hasSampling }.getOrDefault(false)
            val result = if (hasProgressConsumer() || samplingDeclared) {
                client.callWithProgress(
                    "tools/call",
                    params,
                    SseFrameHandlers(
                        onProgress = { p ->
                            val obj = p?.takeIf { it.isJsonObject }?.asJsonObject ?: return@SseFrameHandlers
                            val progress = obj.get("progress")?.takeIf {
                                it.isJsonPrimitive && it.asJsonPrimitive.isNumber
                            }?.asJsonPrimitive?.asNumber?.toDouble() ?: return@SseFrameHandlers
                            val total = obj.get("total")?.takeIf {
                                it.isJsonPrimitive && it.asJsonPrimitive.isNumber
                            }?.asJsonPrimitive?.asNumber?.toDouble()
                            val message = obj.strOrNull("message")
                            emitProgress(call.name, progress, total, message)
                        },
                        onServerRequest = serverRequestHandler,
                        onRequestId = { id ->
                            streamId = id
                            synchronized(streamingIds) { streamingIds.add(id) }
                        },
                    ),
                )
            } else {
                client.call("tools/call", params)
            }
            return parseToolResult(result)
        } catch (e: McpException) {
            return ToolExecutionResult(content = "工具执行失败: ${e.message}", isError = true)
        } finally {
            val sid = streamId
            if (sid != null) synchronized(streamingIds) { streamingIds.remove(sid) }
            synchronized(this) { activeCalls-- }
        }
    }

    /** Abort 级联 ③：对全部在途流式 tools/call 下发 notifications/cancelled（无在途 no-op）。 */
    fun cancelActiveRequest(reason: String?) {
        val ids = synchronized(streamingIds) { streamingIds.toList() }
        if (ids.isEmpty()) return
        for (id in ids) {
            runCatching {
                client.notify(
                    "notifications/cancelled",
                    JsonObject().apply {
                        addProperty("requestId", id)
                        if (reason != null) addProperty("reason", reason)
                    },
                )
            }.onFailure { System.err.println("[DEGRADE] local-plugin-face: cancel notify failed: $it") }
        }
    }

    /** MCP tool result（{content:[{type:'text',text}...], isError}）→ 扁平结果。 */
    private fun parseToolResult(result: JsonElement?): ToolExecutionResult {
        if (result == null || !result.isJsonObject) {
            return ToolExecutionResult(content = "工具返回形状异常（非 object）", isError = true)
        }
        val obj = result.asJsonObject
        val texts = mutableListOf<String>()
        val content = obj.get("content")
        if (content != null && content.isJsonArray) {
            for (c in content.asJsonArray) {
                if (c.isJsonObject && c.asJsonObject.strOrNull("type") == "text") {
                    c.asJsonObject.strOrNull("text")?.let { texts.add(it) }
                }
            }
        }
        val isError = obj.get("isError")?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
        }?.asBoolean == true
        return ToolExecutionResult(
            content = if (texts.isEmpty()) "(工具无文本内容返回)" else texts.joinToString("\n"),
            isError = isError,
        )
    }

    private fun JsonObject.strOrNull(key: String): String? {
        val v = get(key) ?: return null
        return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
    }

    companion object {
        /** annotations 浅映射（布尔/数值/字符串原样；字符串数组原样透传（如 readOnlyActions
         *  子动作清单——PermissionGateway refineByAction 消费）；网关 classify 裁决源形状）。 */
        fun flatAnnotationMap(el: JsonElement?): Map<String, Any?>? {
            if (el == null || !el.isJsonObject) return null
            val out = linkedMapOf<String, Any?>()
            for ((k, v) in el.asJsonObject.entrySet()) {
                if (v.isJsonArray) {
                    out[k] = v.asJsonArray.mapNotNull { e ->
                        if (e.isJsonPrimitive && e.asJsonPrimitive.isString) e.asString else null
                    }
                    continue
                }
                if (!v.isJsonPrimitive) continue
                val p = v.asJsonPrimitive
                out[k] = when {
                    p.isBoolean -> p.asBoolean
                    p.isNumber -> p.asNumber
                    else -> p.asString
                }
            }
            return out
        }
    }
}
