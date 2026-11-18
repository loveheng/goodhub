package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * MCP client 最小协议镜像面（语义源 lib/mcp/mcp_client.dart 的消费子集，
 * P1 同款「最小类型镜像」形态）。
 *
 * 本域抽纯件（server_probe / mcp_task_queue / tool_router）对 McpClient 的
 * 实际调用面只有 negotiate / call / close 三方法（摸底实测）；HTTP/Binder
 * 传输与超时执行面留平台侧 :app 桥（同 cloud 批「HTTP 传输面留平台侧」口径）。
 * 生产实现由 :app 装配 `implements` 本接口。
 */
interface McpClientFace {
    /** initialize 握手（ServerCapabilities.parse 的输入由本方法产出）。 */
    fun negotiate(): JsonElement?

    /**
     * MCP 工具/方法调用（method 固定信封语义见各消费件）。
     * 返回 JSON 结果树；协议违规由实现层抛 [McpRpcException]/[McpNetworkException]。
     */
    fun call(method: String, params: JsonObject? = null): JsonElement?

    /** 释放底层连接（生命周期 Owner = 装配方）。 */
    fun close()
}
