package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * JSON-RPC 2.0 请求/响应的最小强类型封装（语义源 lib/mcp/json_rpc.dart，
 * 契约逐位镜像；禁 dynamic 穿越总线）。
 */

class JsonRpcRequest(val method: String, val params: JsonObject? = null, val notify: Boolean = false) {
    /** 非 const：id 由静态计数器在构造时分配。 */
    val id: Int? = if (notify) null else nextId()

    fun encode(): JsonObject = JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        addProperty("method", method)
        params?.let { add("params", it) }
        id?.let { addProperty("id", it) }
    }

    companion object {
        private var counter = 0
        private fun nextId(): Int = ++counter
    }
}

class JsonRpcResponse(val result: JsonElement? = null, val error: McpRpcException? = null, val id: Any? = null) {

    companion object {
        /**
         * A02（review-fix-2026-10）：id 宽松解析——JSON-RPC 规范允许 string id
         * （部分 server 回 string）。id 未用于响应关联（调用方单飞语义），
         * int/String 之外一律 null。
         */
        fun parseId(v: JsonElement?): Any? = when {
            v == null || v.isJsonNull -> null
            v.isJsonPrimitive && v.asJsonPrimitive.isNumber -> v.asInt
            v.isJsonPrimitive && v.asJsonPrimitive.isString -> v.asString
            else -> null
        }

        /** 严格解析；形状违规抛 McpProtocolException，不静默兜底。 */
        fun parse(decoded: JsonElement?): JsonRpcResponse {
            if (decoded == null || !decoded.isJsonObject) {
                throw McpProtocolException("response is not a JSON object")
            }
            val obj = decoded.asJsonObject
            val err = obj.get("error")
            if (err != null && err.isJsonObject) {
                val code = err.asJsonObject.get("code")
                val message = err.asJsonObject.get("message")
                if (code == null || !code.isJsonPrimitive || !code.asJsonPrimitive.isNumber ||
                    message == null || !message.isJsonPrimitive || !message.asJsonPrimitive.isString
                ) {
                    throw McpProtocolException("malformed json-rpc error object")
                }
                val data = err.asJsonObject.get("data")
                return JsonRpcResponse(
                    error = McpRpcException(code.asInt, message.asString, data),
                    id = parseId(obj.get("id")),
                )
            }
            return JsonRpcResponse(result = obj.get("result"), id = parseId(obj.get("id")))
        }
    }
}

/** Gson JsonElement 快捷构造（请求 params 用）。 */
fun jsonPrimitive(v: Any?): JsonElement = when (v) {
    null -> com.google.gson.JsonNull.INSTANCE
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    else -> JsonPrimitive(v.toString())
}
