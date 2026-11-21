package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpClientFactory
import goodhub.core.mcp.NodeProbeResult
import goodhub.core.mcp.ServerEndpoint
import goodhub.core.mcp.ServerPrivacyTier
import goodhub.core.mcp.ServerProber

/**
 * 节点段真数据源桥（会话接线批③ R4；对位 Dart nodes_section 注入位装配段）：
 * 端点目录读写（[ServerEndpointStoreBridge] 单源）+ 目录写联动运行时差分刷新
 * （挂载/卸载即时生效）+ 探活（[ServerProber] 只读探活：握手 + 清单，不触工具）。
 *
 * hasKey 实时读安全存储（JSON hasKey 布尔仅存档——展示位以真值为锚）；
 * save 时 UI 投影不含 hasKey 写权（密钥写只走 setApiKey 安全存储通道）。
 */
class NodesSourceBridge(
    private val store: ServerEndpointStoreBridge,
    private val runtime: RemoteServerRuntime,
    /** 探活器（生产 = HTTP 工厂装配；测试注入假件）。 */
    private val prober: ServerProber,
) : com.zzh.goodhub.ui.sections.NodesUiSource {

    override suspend fun load(): List<com.zzh.goodhub.ui.sections.ServerEndpointUi> =
        store.load().map { ep ->
            com.zzh.goodhub.ui.sections.ServerEndpointUi(
                id = ep.id,
                name = ep.name,
                endpoint = ep.endpoint,
                enabled = ep.enabled,
                hasKey = store.apiKey(ep.id) != null,
                tierPrivate = ep.tier == ServerPrivacyTier.PRIVATE,
            )
        }

    override suspend fun save(endpoints: List<com.zzh.goodhub.ui.sections.ServerEndpointUi>) {
        // hasKey 现值锚（UI 投影不写密钥位——禁把展示值回写存档）。
        val existing = store.load().associateBy { it.id }
        store.save(
            endpoints.map { ui ->
                val prev = existing[ui.id]
                ServerEndpoint(
                    id = ui.id,
                    name = ui.name,
                    endpoint = ui.endpoint,
                    hasKey = prev?.hasKey ?: (store.apiKey(ui.id) != null),
                    enabled = ui.enabled,
                    tier = if (ui.tierPrivate) ServerPrivacyTier.PRIVATE else ServerPrivacyTier.PUBLIC,
                    isDefault = prev?.isDefault ?: false,
                )
            },
        )
        // 目录变更热刷新（挂载/卸载即时生效 + 变更时钟驱动消费换代）。
        runtime.refresh()
    }

    override suspend fun apiKey(endpointId: String): String? = store.apiKey(endpointId)

    override suspend fun setApiKey(endpointId: String, token: String?) {
        store.setApiKey(endpointId, token)
        runtime.refresh()
    }

    override suspend fun probe(
        endpoint: String,
        apiKey: String?,
    ): com.zzh.goodhub.ui.sections.NodeProbeUiResult =
        // 阻塞 HTTP（30s 超时）——NetworkOnMainThread 防线（云路 Run 同款 IO 切换）。
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val r: NodeProbeResult = prober.probe(endpoint, apiKey)
            com.zzh.goodhub.ui.sections.NodeProbeUiResult(
                online = r.online,
                authDenied = r.authDenied,
                latencyMs = r.latencyMs?.toInt() ?: 0,
                toolCount = r.toolCount,
            )
        }

    companion object {
        /** HTTP 探活器（一次性建连用完即弃；[ServerProber] 超时执行面留传输层）。 */
        fun prober(timeoutMs: Int = 30_000): ServerProber =
            ServerProber(McpClientFactory { endpoint, apiKey ->
                HttpMcpClientFace(McpClientCore(HttpTransportMirror(endpoint, apiKey, timeoutMs)))
            })
    }
}

/**
 * McpClientFace 薄适配（探活消费面）：信封组装/解析复用 [McpClientCore] 单源。
 * negotiate 返回值在 Face 契约 = initialize 原始 result——本适配经 Core 封装面
 * 已解析为 ServerCapabilities，探活只消费握手副作用（失败抛 McpNetworkException），
 * 返回 null（Face 契约可空；ToolRouter 探针假件同口径）。
 */
class HttpMcpClientFace(private val core: McpClientCore) : goodhub.core.mcp.McpClientFace {

    override fun negotiate(): com.google.gson.JsonElement? {
        core.negotiate()
        return null
    }

    override fun call(
        method: String,
        params: com.google.gson.JsonObject?,
    ): com.google.gson.JsonElement? = core.call(method, params)

    override fun close() = core.close()
}
