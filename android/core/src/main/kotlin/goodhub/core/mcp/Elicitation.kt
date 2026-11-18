package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * elicitation 反向请求消费面（语义源 lib/mcp/elicitation.dart，MCP
 * 2025-06-18 `elicitation/create`，契约逐位镜像）。
 *
 * server 经反向请求向宿主收集结构化输入（如确认参数、补充信息），宿主以
 * 交互卡呈现 requestedSchema 表单，用户填写后回 accept + content，或
 * decline。未声明能力时 server 不应发起，发起则 client 优雅 decline（不悬挂）。
 */

/** elicitation 单字段描述（由 `requestedSchema.properties` 解析）。 */
data class ElicitationField(
    val name: String,
    /** JSON Schema 类型：string / number / integer / boolean（其余按 string 兜底）。 */
    val type: String,
    val title: String? = null,
    val description: String? = null,
    /** 枚举约束（string + `enum` 列表）→ 下拉选择。 */
    val enumValues: List<String>? = null,
) {
    /** 是否数值型（number / integer）。 */
    val isNumeric: Boolean get() = type == "number" || type == "integer"

    /** 是否布尔型。 */
    val isBoolean: Boolean get() = type == "boolean"
}

/** server 发起的 elicitation 请求。 */
class ElicitationRequest(val message: String, val schema: JsonObject) {

    /** 解析出的可填字段（仅支持 string/number/integer/boolean + enum）。 */
    val fields: List<ElicitationField> = parseFields(schema)

    /** 必填字段名集合（schema.required）。 */
    val required: Set<String>
        get() {
            val req = schema.get("required") ?: return emptySet()
            if (!req.isJsonArray) return emptySet()
            return req.asJsonArray.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                .map { it.asString }.toSet()
        }

    private fun parseFields(schema: JsonObject): List<ElicitationField> {
        val props = schema.get("properties") ?: return emptyList()
        if (!props.isJsonObject) return emptyList()
        val out = mutableListOf<ElicitationField>()
        for ((key, defEl) in props.asJsonObject.entrySet()) {
            if (!defEl.isJsonObject) continue
            val def = defEl.asJsonObject
            val typeEl = def.get("type")
            val enumEl = def.get("enum")
            out.add(
                ElicitationField(
                    name = key,
                    type = if (typeEl != null && typeEl.isJsonPrimitive && typeEl.asJsonPrimitive.isString) typeEl.asString else "string",
                    title = def.strOrNull("title"),
                    description = def.strOrNull("description"),
                    enumValues = if (enumEl != null && enumEl.isJsonArray)
                        enumEl.asJsonArray.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }.map { it.asString }
                    else null,
                )
            )
        }
        return out
    }

    companion object {
        /** 从反向请求 params 构造（MCP `elicitation/create`）。 */
        fun fromParams(params: JsonElement?): ElicitationRequest {
            val p = if (params != null && params.isJsonObject) params.asJsonObject else JsonObject()
            val message = p.get("message")
            val schema = p.get("requestedSchema")
            if (message == null || !message.isJsonPrimitive || !message.asJsonPrimitive.isString ||
                schema == null || !schema.isJsonObject
            ) {
                throw McpRpcException(-32602, "elicitation/create 缺少 message/requestedSchema")
            }
            return ElicitationRequest(message = message.asString, schema = schema.asJsonObject)
        }
    }
}

/** 宿主对 elicitation 的应答。 */
data class ElicitationAnswer(
    val accepted: Boolean,
    /** accepted 时匹配 schema 的输入内容（键 = 字段名）。 */
    val content: JsonObject? = null,
    /** declined 时的可选理由。 */
    val reason: String? = null,
) {
    /** 序列化为 MCP `elicitation/create` result 形状。 */
    fun toResult(): JsonObject = JsonObject().apply {
        addProperty("action", if (accepted) "accept" else "decline")
        if (accepted) add("content", content ?: JsonObject())
        reason?.let { addProperty("reason", it) }
    }

    companion object {
        fun decline(reason: String? = null) = ElicitationAnswer(accepted = false, reason = reason)
        fun accept(content: JsonObject) = ElicitationAnswer(accepted = true, content = content)
    }
}

/** elicitation 委托（UI 实现；测试注入假件）。null = 无人值守，按 decline 处理。 */
fun interface ElicitationDelegate {
    /** 呈现表单并收集用户输入；返回 accept + content 或 decline。 */
    fun request(req: ElicitationRequest): ElicitationAnswer
}

/**
 * McpClient.onElicitation 适配器工厂：把 delegate 适配为 client 反向请求回调。
 * 入参为 server 反向请求的原始 params（由 [ElicitationRequest.fromParams] 解析）。
 */
fun elicitationRequestHandler(delegate: ElicitationDelegate): (JsonElement?) -> JsonObject? {
    return { params ->
        val req = ElicitationRequest.fromParams(params)
        delegate.request(req).toResult()
    }
}

internal fun JsonObject.strOrNull(key: String): String? {
    val v = this@strOrNull.get(key) ?: return null
    return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
}
