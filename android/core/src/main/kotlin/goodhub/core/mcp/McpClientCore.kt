package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * MCP Client 协议层纯语义面（语义源 lib/mcp/mcp_client.dart，契约逐位镜像）。
 *
 * 原始 I/O 委托 [TransportMirror]（HTTP/Binder 执行面留平台侧 :app 桥）；
 * 本件承载：negotiate 握手与 fail-closed 版本协商、call/notify 状态码与信封
 * 语义、SSE 分帧解析、反向请求回程帧构造、订阅状态机与通知分发。
 */

/** 同步传输响应（send 口径）。 */
data class SyncTransportResponse(
    val statusCode: Int,
    val contentType: String,
    val body: String,
)

/** 流式传输响应（sendStream 口径；lines = 全量 SSE 行，供纯解析）。 */
data class StreamTransportResponse(
    val statusCode: Int,
    val contentType: String,
    val lines: List<String>,
)

/** 传输最小镜像面（生产实现由 :app 装配 HttpTransport/BinderTransport 对位）。 */
interface TransportMirror {
    fun send(body: String): SyncTransportResponse
    fun sendStream(body: String): StreamTransportResponse

    /** 释放底层连接（幂等语义由实现或 client 层统一承诺）。 */
    fun close() {}
}

/** 反向请求处理器返回 null = 未处理（按 -32601 拒绝）。 */
fun interface ServerRequestHandler {
    fun answer(method: String, params: JsonElement?): JsonElement?
}

/** SSE 帧解析回调集（callWithProgress / 通知下行共用口径）。 */
class SseFrameHandlers(
    val onProgress: (JsonElement?) -> Unit = {},
    val onServerRequest: ServerRequestHandler? = null,
    val onNotification: (method: String, params: JsonElement?) -> Unit = { _, _ -> },
    /** 请求 id 分配即回调（M3-T2）：Abort 级联下发 notifications/cancelled 需要知道在途请求 id。 */
    val onRequestId: ((Int) -> Unit)? = null,
)

class McpClientCore(private val transport: TransportMirror) {

    /** 能力协商缓存（negotiate 幂等的载体）。失败后允许重试（缓存置空）。 */
    private var negotiating: ServerCapabilities? = null

    /** 最近一次协商出的能力；未协商时为 null。 */
    private var caps: ServerCapabilities? = null

    /** 客户端能力声明（须在 negotiate 前由装配层置位）。 */
    var samplingEnabled = false
    var elicitationEnabled = false

    /** server→client 主动通知分发：仅消费 resources/updated（D19 失效感知）。 */
    var onResourceUpdated: ((String) -> Unit)? = null

    /** 已订阅的 resource URI 集合（server 重启后订阅失效，由连接层重连时重放）。 */
    private val subscribedUris = mutableSetOf<String>()

    /** 已订阅 uri 只读快照。 */
    val subscribedUriSet: Set<String> get() = subscribedUris.toSet()

    /** server 是否声明 resources.subscribe 能力（订阅门控）。 */
    val canSubscribe: Boolean get() = caps?.hasSubscriptions ?: false

    /** 清除握手缓存，强制下次 negotiate 重新握手（重连语义：旧 session 失效）。 */
    fun resetNegotiation() {
        negotiating = null
    }

    /**
     * 探活（MCP 标准 ping request；result 为空 object 即活）——健康调度心跳
     * 消费（McpHealthScheduler）；抛 McpException/McpNetworkException = 探活失败。
     */
    fun ping() {
        call("ping")
    }

    /** 能力协商：initialize 握手 + initialized 通知，结果按实例缓存（幂等）。 */
    fun negotiate(): ServerCapabilities {
        negotiating?.let { return it }
        val params = JsonObject().apply {
            addProperty("protocolVersion", MCP_PROTOCOL_VERSION)
            add("capabilities", JsonObject().apply {
                if (samplingEnabled) add("sampling", JsonObject())
                if (elicitationEnabled) add("elicitation", JsonObject())
            })
            add("clientInfo", JsonObject().apply {
                addProperty("name", "goodhub")
                addProperty("version", "0.1.0")
            })
        }
        val result = call("initialize", params)
        val parsed = ServerCapabilities.parse(result)
        // 架构债 #28 fail-closed：server 回显异版本 = 拒装，禁静默按旧版本硬连。
        if (parsed.protocolVersion != MCP_PROTOCOL_VERSION) {
            throw McpProtocolException(
                "protocol version mismatch: server ${parsed.protocolVersion} != host $MCP_PROTOCOL_VERSION"
            )
        }
        caps = parsed
        // 规范握手第二步：client 必须回 initialized 通知。通知失败仅留痕不阻断
        // （DEGRADE：capabilities 已到手，降级为无通知连接）。
        try {
            notify("notifications/initialized")
        } catch (_: Exception) {
            // DEGRADE: initialized notify failed (ignored)
        }
        negotiating = parsed
        return parsed
    }

    /** 幂等关闭（window-slim P1-D 契约归 client 层统一承诺）：先停监听面再关 transport。 */
    private var closed = false
    fun close() {
        if (closed) return
        closed = true
        runCatching { transport.close() }
    }

    fun call(method: String, params: JsonObject? = null): JsonElement? {
        val req = JsonRpcRequest(method, params = params)
        val resp = transport.send(req.encode().toString())
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
            throw McpNetworkException("HTTP ${resp.statusCode}", statusCode = resp.statusCode)
        }
        val body = resp.body.trim()
        if (body.isEmpty()) return null // 202 Accepted（notification）
        val decoded = decodePayload(body, resp.contentType)
        val response = JsonRpcResponse.parse(decoded)
        response.error?.let { throw it }
        return response.result
    }

    fun notify(method: String, params: JsonObject? = null): JsonElement? {
        val req = JsonRpcRequest(method, params = params, notify = true)
        // 鉴权头必须带上：notify 走同一端点，带 token 的 server 对无鉴权通知回 401。
        val resp = transport.send(req.encode().toString())
        if (resp.statusCode >= 400) {
            throw McpNetworkException("HTTP ${resp.statusCode}", statusCode = resp.statusCode)
        }
        return null
    }

    /**
     * 带进度通告的调用：注入 `_meta.progressToken`，SSE 帧流**流式分帧解析**——
     * progress 通知帧即达即回调，server 反向请求回程，终帧返回 result；
     * 非 SSE 回单 JSON 原路解析（Tier 2 兼容）。
     */
    fun callWithProgress(
        method: String,
        params: JsonObject? = null,
        handlers: SseFrameHandlers,
    ): JsonElement? {
        val token = ++progressTokenCounter
        val p = (params ?: JsonObject()).deepCopy().asJsonObject
        val meta = (p.get("_meta")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject())
        meta.addProperty("progressToken", token)
        p.add("_meta", meta)
        val req = JsonRpcRequest(method, params = p)
        if (req.id != null) handlers.onRequestId?.invoke(req.id)
        val resp = transport.sendStream(req.encode().toString())
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
            throw McpNetworkException("HTTP ${resp.statusCode}", statusCode = resp.statusCode)
        }
        return if (!resp.contentType.contains("text/event-stream")) {
            // 单 JSON 回退：server 无 progress 感知（Polyfill 语义的收侧）
            val body = resp.lines.joinToString("\n").trim()
            if (body.isEmpty()) return null
            val response = JsonRpcResponse.parse(decodePayload(body, resp.contentType))
            response.error?.let { throw it }
            response.result
        } else {
            ingestSseLines(resp.lines, handlers)
        }
    }

    /** SSE 分帧解析核心：心跳忽略；data: 累积；空行断帧分发；带 id 无 method 的帧为终帧。 */
    private fun ingestSseLines(lines: List<String>, handlers: SseFrameHandlers): JsonElement? {
        val frame = StringBuilder()
        for (line in lines) {
            if (line.startsWith(":")) continue
            if (line.startsWith("data:")) {
                frame.append(line.substring(5).trim()).append('\n')
                continue
            }
            if (line.isNotEmpty() || frame.length == 0) continue
            val payload = frame.toString().trim()
            frame.clear()
            val msg = JsonParser.parseString(payload)
            if (msg.isJsonObject) {
                val o = msg.asJsonObject
                val methodEl = o.get("method")
                val method = if (methodEl != null && methodEl.isJsonPrimitive && methodEl.asJsonPrimitive.isString) methodEl.asString else null
                if (method == "notifications/progress") {
                    handlers.onProgress(o.get("params"))
                    continue
                }
                if (method != null && method.isNotEmpty() && o.get("id") != null) {
                    answerServerRequest(method, o.get("id"), o.get("params"), handlers)
                    continue
                }
                if (method != null) {
                    handleServerNotification(method, o.get("params"))
                    continue
                }
            }
            val response = JsonRpcResponse.parse(msg)
            response.error?.let { throw it }
            return response.result
        }
        throw McpProtocolException("SSE stream ended without result frame")
    }

    /** 兼容 JSON 与 SSE 两种响应体（Streamable HTTP 允许服务端回 SSE 帧）。 */
    private fun decodePayload(body: String, contentType: String): JsonElement {
        if (contentType.contains("text/event-stream")) {
            for (line in body.split('\n')) {
                if (line.startsWith("data:")) {
                    val data = line.substring(5).trim()
                    if (data.isNotEmpty()) return JsonParser.parseString(data)
                }
            }
            throw McpProtocolException("SSE response without data frame")
        }
        return JsonParser.parseString(body)
    }

    // ---- T4-5 订阅消费（resources/subscribe + notifications/resources/updated）----

    /** 订阅资源：声明能力方可；[force]=true 跳过幂等去重（重连重放场景）。 */
    fun subscribeResource(uri: String, force: Boolean = false): String {
        if (!(caps?.hasSubscriptions ?: false)) {
            throw McpProtocolException("server 未声明 resources.subscribe 能力")
        }
        if (!force && uri in subscribedUris) return ""
        val result = call("resources/subscribe", JsonObject().apply { addProperty("uri", uri) })
        subscribedUris.add(uri)
        return asSubscriptionId(result)
    }

    /** 取消订阅（resources/unsubscribe）。 */
    fun unsubscribeResource(uri: String) {
        if (!(caps?.hasSubscriptions ?: false)) {
            throw McpProtocolException("server 未声明 resources.subscribe 能力")
        }
        call("resources/unsubscribe", JsonObject().apply { addProperty("uri", uri) })
        subscribedUris.remove(uri)
    }

    /** 资源清单（resources/list；重连重放补订的「新增 uri」来源）。 */
    fun listResources(): List<String> {
        val result = call("resources/list") ?: return emptyList()
        if (!result.isJsonObject) return emptyList()
        val arr = result.asJsonObject.get("resources")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return emptyList()
        return arr.mapNotNull { e ->
            e.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("uri")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        }
    }

    /** prompts/list 清单（CoW 模板源，含版本元数据；支持 nextCursor 分页拉全）。
     *  Tier 2 无此能力——调用方按 capabilities（hasPrompts）先判再调。 */
    fun listPrompts(): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        var cursor: String? = null
        do {
            val params = cursor?.let { JsonObject().apply { addProperty("cursor", it) } }
            val result = call("prompts/list", params) ?: return emptyList()
            if (!result.isJsonObject) return emptyList()
            val obj = result.asJsonObject
            obj.get("prompts")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.forEach { e -> if (e.isJsonObject) out.add(e.asJsonObject) }
            cursor = obj.get("nextCursor")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        } while (cursor != null)
        return out
    }

    /** prompts/get 原文通道（不传 arguments → server 回未渲染模板，CoW 同步用）。 */
    fun getPromptRaw(name: String): String {
        val result = call(
            "prompts/get",
            JsonObject().apply { addProperty("name", name) },
        ) ?: throw McpProtocolException("prompts/get result is null")
        if (!result.isJsonObject) throw McpProtocolException("prompts/get result is not an object")
        val messages = result.asJsonObject.get("messages")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw McpProtocolException("prompts/get missing messages")
        val first = messages.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw McpProtocolException("prompts/get missing messages")
        val content = first.get("content")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw McpProtocolException("prompts/get message missing content")
        return content.get("text")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: throw McpProtocolException("prompts/get message missing text")
    }

    /**
     * 反向请求回程（语义源 mcp_client.dart _answerServerRequest，逐位镜像）：
     * handler result → result 帧；McpRpcException → error 帧（code/message/data
     * 原样）；其他异常 → -32603。回程失败仅 DEGRADE 留痕——流仍在读终帧，
     * 严禁让帧读取中断（server 侧按超时兜底）。
     */
    private fun answerServerRequest(method: String, id: JsonElement?, params: JsonElement?, handlers: SseFrameHandlers) {
        val frame = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            add("id", id ?: com.google.gson.JsonNull.INSTANCE)
            val handler = handlers.onServerRequest
            if (handler == null) {
                add("error", JsonObject().apply {
                    addProperty("code", -32601)
                    addProperty("message", "宿主未启用反向请求处理: $method")
                })
            } else {
                try {
                    add("result", handler.answer(method, params) ?: JsonObject())
                } catch (e: McpRpcException) {
                    add("error", JsonObject().apply {
                        addProperty("code", e.code)
                        addProperty("message", e.message ?: "")
                        e.data?.let { add("data", it as JsonElement) }
                    })
                } catch (e: Exception) {
                    add("error", JsonObject().apply {
                        addProperty("code", -32603)
                        addProperty("message", "宿主反向请求处理失败: $e")
                    })
                }
            }
        }
        try {
            transport.send(frame.toString())
        } catch (_: Exception) {
            // DEGRADE: mcp-client: server-request answer send failed（不中断帧读取）
        }
    }

    /** server→client 主动通知统一分发：仅消费 notifications/resources/updated。 */
    fun handleServerNotification(method: String?, params: JsonElement?) {
        if (method == "notifications/resources/updated") {
            val uri = if (params != null && params.isJsonObject) params.asJsonObject.get("uri") else null
            if (uri != null && uri.isJsonPrimitive && uri.asJsonPrimitive.isString) {
                onResourceUpdated?.invoke(uri.asString)
            }
        }

    }

    /** GET SSE 下行监听的行解析（纯面）：`: ` 心跳忽略；data: 累积；空行断帧分发。 */
    fun ingestNotificationLine(line: String, frame: StringBuilder) {
        if (line.startsWith(":")) return
        if (line.startsWith("data:")) {
            frame.append(line.substring(5).trim()).append('\n')
            return
        }
        if (line.isNotEmpty() || frame.length == 0) return
        val payload = frame.toString().trim()
        frame.clear()
        if (payload.isEmpty()) return
        try {
            val msg = JsonParser.parseString(payload)
            if (msg.isJsonObject) {
                val o = msg.asJsonObject
                val methodEl = o.get("method")
                val method = if (methodEl != null && methodEl.isJsonPrimitive && methodEl.asJsonPrimitive.isString) methodEl.asString else null
                handleServerNotification(method, o.get("params"))
            }
        } catch (_: Exception) {
            // 畸形帧忽略
        }
    }

    companion object {
        private var progressTokenCounter = 0

        fun asSubscriptionId(result: JsonElement?): String {
            if (result != null && result.isJsonObject) {
                val sid = result.asJsonObject.get("subscriptionId") ?: return ""
                // Dart toString 语义 = 字符串原值；JsonPrimitive.toString 是 JSON 序列化（带引号）
                return if (sid.isJsonPrimitive && sid.asJsonPrimitive.isString) sid.asString else sid.toString()
            }
            return ""
        }
    }
}
