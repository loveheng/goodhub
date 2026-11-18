package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * MCP 服务端点目录的纯数据面（语义源 lib/mcp/server_endpoints.dart，契约逐位
 * 镜像）。文件 I/O 与安全存储执行面留平台侧 :app 桥——本件只承载模型与 JSON
 * 形状语义。
 *
 * 密钥纪律（F1.12）：apiKey 严禁明文落盘——文件里只存 hasKey 布尔。
 */
enum class ServerPrivacyTier { PRIVATE, PUBLIC }

data class ServerEndpoint(
    /** 稳定标识（安全存储键锚点；不含 `__`——ToolRouter 前缀语义约束）。 */
    val id: String,
    /** 展示名（侧边栏/大厅/摘要）。 */
    val name: String,
    /** MCP Endpoint（须含 /mcp 路径）。 */
    val endpoint: String,
    /** 安全存储中是否已有令牌。 */
    val hasKey: Boolean = false,
    /** 挂载位：false = 卸载态。旧 JSON 缺省 true。 */
    val enabled: Boolean = true,
    /** 隐私分层（固有属性）：缺省兜底 private（沉默即安全）。host 不在本模型。 */
    val tier: ServerPrivacyTier = ServerPrivacyTier.PRIVATE,
    /** 全局默认钉选（单选语义）。 */
    val isDefault: Boolean = false,
    /**
     * ephemeral 任务侧端点的明文键：**只入内存，不序列化**——[toJson] 不含
     * 此字段，[fromJson] 不还原（凭证隔离，§8.1-9）。
     */
    val ephemeralKey: String? = null,
) {
    /** 任务侧一次性端点：凭证只入内存，与用户服务目录完全隔离。 */
    companion object {
        fun ephemeral(endpoint: String, ephemeralKey: String? = null) = ServerEndpoint(
            id = "ephemeral",
            name = "ephemeral",
            endpoint = endpoint,
            ephemeralKey = ephemeralKey,
        )

        fun fromJson(j: JsonElement): ServerEndpoint {
            val o = j.asJsonObject
            return ServerEndpoint(
                id = o.strOr("id") ?: "",
                name = o.strOr("name") ?: "",
                endpoint = o.strOr("endpoint") ?: "",
                hasKey = o.boolOr("hasKey") ?: false,
                enabled = o.boolOr("enabled") ?: true,
                // 缺字段 / 非法值一律兜底 private（沉默即安全，不抛）。
                tier = when (o.strOr("tier")) {
                    "public" -> ServerPrivacyTier.PUBLIC
                    else -> ServerPrivacyTier.PRIVATE
                },
                isDefault = o.boolOr("isDefault") ?: false,
            )
        }

        private fun JsonObject.strOr(key: String): String? {
            val v = get(key) ?: return null
            return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
        }

        private fun JsonObject.boolOr(key: String): Boolean? {
            val v = get(key) ?: return null
            return if (v.isJsonPrimitive && v.asJsonPrimitive.isBoolean) v.asBoolean else null
        }
    }

    fun copy(
        name: String? = null,
        endpoint: String? = null,
        hasKey: Boolean? = null,
        enabled: Boolean? = null,
        tier: ServerPrivacyTier? = null,
        isDefault: Boolean? = null,
        ephemeralKey: String? = null,
    ): ServerEndpoint = ServerEndpoint(
        id = id,
        name = name ?: this.name,
        endpoint = endpoint ?: this.endpoint,
        hasKey = hasKey ?: this.hasKey,
        enabled = enabled ?: this.enabled,
        tier = tier ?: this.tier,
        isDefault = isDefault ?: this.isDefault,
        ephemeralKey = ephemeralKey ?: this.ephemeralKey,
    )

    fun toJson(): JsonObject = JsonObject().apply {
        // ephemeralKey 有意排除：明文凭证不落盘（§8.1-9）。
        addProperty("id", id)
        addProperty("name", name)
        addProperty("endpoint", endpoint)
        addProperty("hasKey", hasKey)
        addProperty("enabled", enabled)
        addProperty("tier", tier.name.lowercase())
        addProperty("isDefault", isDefault)
    }
}
