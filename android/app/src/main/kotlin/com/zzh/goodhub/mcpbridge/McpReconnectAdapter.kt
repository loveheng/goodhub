package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpConnectionCore
import goodhub.core.mcp.ConnectionFaceMirror
import goodhub.core.mcp.ReconnectClientMirror

/**
 * McpConnectionCore 重连镜像适配（健康调度批；语义源 Dart connection_manager
 * 对 client 能力面的消费形状，契约镜像）：
 *
 * - [ReconnectClientMirror]：McpClientCore 已有 resetNegotiation/negotiate/
 *   subscribedUriSet/subscribeResource(force) 直通；listToolNames = face 重拉
 *   （刷新缓存）；listResourceUris 走 resources/list（失败=空集，resync 双步
 *   本就 best-effort 单条失败不阻断）；stopNotificationListener 在 HTTP 轮询
 *   传输下为 no-op（无常驻监听线程——Binder 路健康感知走 DeathRecipient，
 *   D16 作用域隔离，不走本适配器）；
 * - [ConnectionFaceMirror]：LocalPluginFace 的在途计数与取消直通。
 */
class McpReconnectAdapter(
    private val client: McpClientCore,
    private val face: LocalPluginFace,
) : ReconnectClientMirror, ConnectionFaceMirror {

    override fun resetNegotiation() = client.resetNegotiation()

    override fun negotiate() = client.negotiate()

    override fun listToolNames(): List<String> {
        face.listTools() // 重 listTools（刷新 face 缓存——差分清洗的清单真相源）
        return face.cachedSchemas.map { it.name }
    }

    override fun subscribedUriSet(): Set<String> = client.subscribedUriSet

    override fun subscribeResourceForce(uri: String) {
        client.subscribeResource(uri, force = true)
    }

    override fun listResourceUris(): List<String> = runCatching { client.listResources() }
        .getOrDefault(emptyList())

    override fun stopNotificationListener() {
        // HTTP 轮询传输无常驻通知监听线程——no-op（语义见类头注）。
    }

    override fun inFlightCount(): Int = face.inFlightCount

    override fun cancelActiveRequest() = face.cancelActiveRequest(null)
}
