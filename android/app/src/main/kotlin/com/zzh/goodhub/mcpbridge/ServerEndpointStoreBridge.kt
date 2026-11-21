package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonParser
import goodhub.core.mcp.ServerEndpoint
import java.io.File

/**
 * 远程 MCP 端点目录存储桥（会话接线批③ R1；语义源 pre-p5-dart-archive
 * `lib/mcp/server_endpoints.dart` ServerEndpointStore，契约逐位镜像）。
 *
 * 密钥纪律（F1.12）：apiKey 严禁明文落盘——mcp_servers.json 只存 hasKey 布尔，
 * 明文走 [SecureKeyValue]（键域 `mcpserver.key.<id>` 单源，Dart 同构）。
 * 损坏文件 = 空目录 + DEGRADE 留痕（配置面宁空勿炸，用户可重新添加）。
 * id 稳定性：创建时生成（UI 层），改名/改端点不换 id——安全存储键以其为锚。
 */
class ServerEndpointStoreBridge(
    /** 非敏感配置文件（生产 = filesDir/mcp_servers.json）。 */
    private val file: File,
    private val secure: SecureKeyValue,
) {

    /** 全量读取（损坏/缺失 = 空目录；坏条目跳过不拖垮整表；id/endpoint 空跳过）。 */
    fun load(): List<ServerEndpoint> {
        if (!file.exists()) return emptyList()
        return try {
            val decoded = JsonParser.parseString(file.readText())
            if (!decoded.isJsonArray) return emptyList()
            decoded.asJsonArray.mapNotNull { e ->
                runCatching {
                    val ep = ServerEndpoint.fromJson(e)
                    if (ep.id.isNotEmpty() && ep.endpoint.isNotEmpty()) ep else null
                }.getOrNull()
            }
        } catch (e: Exception) {
            // DEGRADE: 配置文件损坏按空目录（不抛穿，用户可重新添加）。
            System.err.println("[DEGRADE] server-endpoints: 配置文件损坏按空目录: $e")
            emptyList()
        }
    }

    /** 全量重写（原子写 tmp+rename；rename 失败兜底直写——ConversationStore 同口径）。 */
    fun save(endpoints: List<ServerEndpoint>) {
        file.parentFile?.mkdirs()
        val payload = buildString {
            append("[")
            endpoints.forEachIndexed { i, ep ->
                append(ep.toJson().toString())
                if (i < endpoints.size - 1) append(",")
            }
            append("]")
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(file)) {
            file.writeText(payload)
            tmp.delete()
        }
    }

    /** 明文令牌读（安全存储；null = 未存）。 */
    fun apiKey(id: String): String? = secure.read(keyFor(id))

    /** 明文令牌写（null/空 = 删除——Dart setApiKey 语义镜像）。 */
    fun setApiKey(id: String, key: String?) {
        if (key.isNullOrEmpty()) {
            secure.delete(keyFor(id))
        } else {
            secure.write(keyFor(id), key)
        }
    }

    companion object {
        /** 安全存储键前缀（Dart ServerEndpointStore._keyPrefix 同值单源）。 */
        const val KEY_PREFIX = "mcpserver.key."

        fun keyFor(id: String) = "$KEY_PREFIX$id"
    }
}
