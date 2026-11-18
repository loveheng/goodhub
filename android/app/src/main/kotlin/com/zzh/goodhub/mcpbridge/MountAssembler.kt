package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.plugin.LocalPluginInfo

/**
 * 装配挂载循环 Kotlin 对位（语义源 lib/coordinator/mcp_runtime.dart
 * _assembleInner 的端点/本地插件挂载段，契约逐位镜像；native-migration §4.2
 * 合流三步之「装配枢纽重写」增量件）。
 *
 * 已镜像契约：
 * - 保留命名空间断言（#15）：serverId 声明 `host` → 拒装（宁缺勿炸，不炸整轮）；
 * - F3（review-fix-2026-10）：negotiate/listTools 抛错 → client.close() + 通告
 *   + 继续挂其余（宁缺勿炸，单端点失败不炸整轮）；
 * - 借用面（Contract 件）：共享能力源命中 → 跳过新建/协商/连接；入 faces/
 *   summaries（参与路由与目录），**不入**部分装配回收表、**不入** assembly faces
 *   （close 不关、abort 不取消——跨消费者操作是踩踏）。
 */

/** 共享能力源镜像（生产实现 = GatewayController 持有面对位）。 */
interface SharedFaceMirror {
    /** face 是否已缓存工具目录（空则借用时先刷新）。 */
    fun hasCachedTools(): Boolean

    /** 刷新工具目录（借用期 listTools）。 */
    fun refreshTools()

    /** 注册本会话进度监听器。 */
    fun addProgressListener(listener: ProgressCallback)

    fun removeProgressListener(listener: ProgressCallback)
}

/**
 * 挂载 face 镜像（McpToolFace 对位的最小能力集）。
 *
 * Extend-Contract（native-migration P3 装配终接线）：cancel/摘监听两端口对齐
 * [FaceMirror]（abort 遍历全部 face 契约的结构前提）——挂载层尚未持有连接级
 * 取消能力（住 McpConnectionCore），默认闭合；平台生产 face 落位时覆写。
 */
interface MountedFaceMirror : FaceMirror {
    override fun closeClient()

    override fun cancelActiveRequest(reason: String) {
        // 挂载层无连接级取消能力——生产 face 落位时覆写（扩面不缩语义）。
    }

    override fun removeProgressListener(listener: ProgressCallback) {
        // 借用面摘监听由 [MountAssembler.borrowedListeners] 统一承载。
    }
}

/** 通告口（TrackNote 对位；danger=true = 错误卡）。 */
fun interface Notifier {
    fun note(message: String, danger: Boolean)
}

/** 挂载循环装配器（完整 assemble 编排的消费件；wire 面 = sampling/elicitation/CoW 后续件）。 */
class MountAssembler(
    private val clientFactory: (endpoint: String, apiKey: String?) -> McpClientCore,
    private val apiKeyReader: (serverId: String) -> String?,
    private val notifier: Notifier,
    /** 保留命名空间判定（架构债 #15：`host` 系统保留 serverId 拒装）。 */
    private val reserved: (serverId: String) -> Boolean = { it == "host" },
) {
    /** 部分装配回收表（异常路径统一回收；借用面不入表）。 */
    val partialClients = mutableListOf<McpClientCore>()
    val borrowedListeners = mutableMapOf<SharedFaceMirror, ProgressCallback>()

    /** faces / summaries（key = serverId；借用面入 faces 参与路由与目录）。 */
    val faces = linkedMapOf<String, MountedFaceMirror>()
    val summaries = linkedMapOf<String, String>()

    /**
     * 挂载一个端点/本地插件（两来源同口径）。返回 true = 挂载成功；失败路径
     * （保留字拒装 / negotiate 异常）close + 通告后返回 false，不炸整轮。
     */
    fun mount(
        serverId: String,
        displayName: String,
        endpoint: String,
        shared: SharedFaceMirror?,
        apiKey: String? = null,
    ): Boolean {
        // 共享能力源命中 → 借用（Contract 件）：跳过新建/协商/连接。
        if (shared != null) {
            return borrowShared(serverId, displayName, shared)
        }
        // 保留命名空间断言（#15）：宁缺勿炸，不因一条误配端点炸掉整轮。
        if (reserved(serverId)) {
            notifier.note("⚠ 端点 $serverId 挂载被拒: 保留命名空间", danger = true)
            return false
        }
        val client = clientFactory(endpoint, apiKeyReader(serverId))
        // F3：装配失败路径必须 close client——negotiate/listTools 抛错时 client
        // 先入回收表（外层兜底清已登记句柄）。
        partialClients.add(client)
        return try {
            val caps = client.negotiate()
            val capsVersion = caps.serverVersion?.let { " v$it" } ?: ""
            notifier.note("✓ 已连接 $displayName$capsVersion", danger = false)
            faces[serverId] = LiveMountedFace(client)
            summaries[serverId] =
                "${caps.serverName ?: displayName} ${if (caps.isTier1) "Tier 1" else "Tier 2"}"
            true
        } catch (e: Exception) {
            // F3：失败即关 + 可见通告 + 继续挂其余（宁缺勿炸）。
            runCatching { client.close() }
            notifier.note("⚠ 端点 $displayName 挂载失败: $e", danger = true)
            false
        }
    }

    /** 挂载本地插件（T-trans-4 自动挂载；摘要标注 (本地)，同口径契约）。 */
    fun mountLocal(
        info: LocalPluginInfo,
        createClient: (LocalPluginInfo) -> McpClientCore,
        shared: SharedFaceMirror?,
    ): Boolean {
        if (info.serverId.isEmpty() || faces.containsKey(info.serverId)) return false
        if (shared != null) return borrowShared(info.serverId, "${info.serverTitle} (本地)", shared)
        val client = createClient(info)
        partialClients.add(client)
        return try {
            val caps = client.negotiate()
            faces[info.serverId] = LiveMountedFace(client)
            summaries[info.serverId] =
                "${caps.serverName ?: info.serverTitle} (本地) ${if (caps.isTier1) "Tier 1" else "Tier 2"}"
            notifier.note("✓ 本地插件 ${info.serverTitle} 自动挂载", danger = false)
            true
        } catch (e: Exception) {
            // F3：失败即关（此前仅通告不关 = 每轮装配泄一个 client）。
            runCatching { client.close() }
            notifier.note("⚠ 本地插件 ${info.serverTitle} 挂载失败: $e", danger = true)
            false
        }
    }

    /** 借用面 serverId（Contract 件：不入 assembly faces——close 不关、abort 不取消）。 */
    val borrowedServerIds = mutableSetOf<String>()

    private fun borrowShared(serverId: String, summary: String, shared: SharedFaceMirror): Boolean {
        if (!shared.hasCachedTools()) shared.refreshTools()
        val listener = ProgressCallback { _, _, _, _ -> }
        shared.addProgressListener(listener)
        borrowedListeners[shared] = listener
        borrowedServerIds.add(serverId)
        faces[serverId] = object : MountedFaceMirror {
            override fun closeClient() {
                // 借用面不关：client 归共享能力源所有，源侧统一管理释放
            }
        }
        summaries[serverId] = "$summary (共享能力源)"
        return true
    }

    /** 实挂 face（negotiate 已通；close 透传底层 client）。 */
    private class LiveMountedFace(private val client: McpClientCore) : MountedFaceMirror {
        override fun closeClient() = client.close()
    }
}
