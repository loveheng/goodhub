package goodhub.core.mcp

import com.google.gson.JsonElement

/**
 * Server 节点探活（语义源 lib/mcp/server_probe.dart，M4-T5 节点卡数据面，
 * 契约逐位镜像）。
 *
 * - 鉴权态（F1.17 同机零信任）：HTTP 401/403 → [NodeProbeResult.authDenied]
 *   （节点卡 Rose「待授权」），与「离线」（连不上）显式区分，禁混灰阶；
 * - 只读探活：仅握手 + 清单，不触发任何工具执行；
 * - 探测失败不抛穿：结果以 [NodeProbeResult.online]=false 承载（错误文本进
 *   error 字段供节点卡呈现）——探活是展示面取数，失败本身即「离线」观测值。
 */

/** 单节点探活结果（节点卡渲染输入）。 */
data class NodeProbeResult(
    /** 握手 + tools/list 全程成功（在线绿点）。 */
    val online: Boolean,
    /** 全程耗时毫秒；失败时为探测中止前耗时，展示面仅在 online 时使用。 */
    val latencyMs: Long? = null,
    /** tools/list 已暴露工具数；形状异常时为 null（错误文本进 error）。 */
    val toolCount: Int? = null,
    /** 401/403 → 待授权（节点卡 Rose，禁与离线灰阶混淆）。 */
    val authDenied: Boolean = false,
    val error: String? = null,
)

/** MCP client 装配口径（endpoint + 可空 apiKey → client）。 */
fun interface McpClientFactory {
    fun create(endpoint: String, apiKey: String?): McpClientFace
}

/**
 * 探活器：对单端点计时握手 + 工具计数。
 * [clientFactory] 测试注入位；生产探活一次性建 client 用完即弃（close 释放
 * 底层连接，无状态逐请求不留会话）。超时执行面留传输层（:app 装配口径）。
 */
class ServerProber(private val clientFactory: McpClientFactory) {

    fun probe(endpoint: String, apiKey: String? = null): NodeProbeResult {
        val startNanos = System.nanoTime()
        fun elapsed(): Long = (System.nanoTime() - startNanos) / 1_000_000
        var client: McpClientFace? = null
        return try {
            client = clientFactory.create(endpoint, apiKey)
            client.negotiate()
            val toolCount = toolCount(client)
            NodeProbeResult(online = true, latencyMs = elapsed(), toolCount = toolCount)
        } catch (e: McpNetworkException) {
            val sc = e.statusCode
            NodeProbeResult(
                online = false,
                latencyMs = elapsed(),
                authDenied = sc == 401 || sc == 403,
                error = if (sc != null) "HTTP $sc" else e.message,
            )
        } catch (e: McpProtocolException) {
            // 握手已通、tools/list 形状异常 → 在线但工具数不可知（观测留痕不假报）。
            NodeProbeResult(online = true, latencyMs = elapsed(), error = e.message)
        } catch (e: Exception) {
            NodeProbeResult(online = false, latencyMs = elapsed(), error = "$e")
        } finally {
            try {
                client?.close()
            } catch (_: Exception) {
                // close 失败不影响探活结果（连接资源由进程退出兜底）。
            }
        }
    }

    private fun toolCount(client: McpClientFace): Int {
        val result: JsonElement? = client.call("tools/list")
        if (result == null || !result.isJsonObject) {
            throw McpProtocolException("tools/list result is not an object")
        }
        val tools = result.asJsonObject.get("tools") ?: run {
            throw McpProtocolException("tools/list missing tools array")
        }
        if (!tools.isJsonArray) {
            throw McpProtocolException("tools/list missing tools array")
        }
        return tools.asJsonArray.size()
    }
}
