package goodhub.core.mcp

import java.time.Duration

/**
 * 单 Server 连接韧性管理器纯语义面（语义源 lib/mcp/connection_manager.dart，
 * T4-3/T4-4/T4-5，契约逐位镜像）。定时器/退避等待调度留平台侧 :app 桥——
 * 本件承载健康信号驱动的重连编排状态机，测试以显式 [handleHealthState] 驱动。
 *
 * - 健康 offline → online 触发 reconnect（重 negotiate + D17 差分清洗）；
 * - 健康转 offline 触发 D18 断连处置（取消在途 + 回告不重放）；
 * - 离线窗口内到达的工具调用视为积压、整体丢弃、不重放（T4-4 积压模型）。
 */

/** 重连结果报告（D17 差分清洗产物）。 */
data class ReconnectReport(
    val success: Boolean,
    val droppedTools: List<String> = emptyList(),
    val currentTools: List<String> = emptyList(),
    val error: Any? = null,
)

/** 断连回告（D18）：在途请求已被取消、不重放。 */
data class DisconnectReport(val inFlightCancelled: Int)

/** 积压回告（T4-4）：离线窗口内被整体丢弃、未重放的工具调用总数。 */
data class BacklogReport(val droppedCount: Int)

/** 连接层感知的最小工具面（生产实现 = coordinator 侧 McpToolFace 对位）。 */
interface ConnectionFaceMirror {
    fun listToolNames(): List<String>
    fun inFlightCount(): Int
    fun cancelActiveRequest()
}

/** 连接韧性最小执行镜像面（对位 lib/mcp/connection_manager.dart 消费的 client 能力）。 */
interface ReconnectClientMirror {
    fun resetNegotiation()
    fun negotiate(): ServerCapabilities
    fun listToolNames(): List<String>
    fun subscribedUriSet(): Set<String>
    fun subscribeResourceForce(uri: String)
    fun listResourceUris(): List<String>
    fun stopNotificationListener()
}

class McpConnectionCore(
    val serverId: String,
    private val client: ReconnectClientMirror,
    private val face: ConnectionFaceMirror,
    private val backoff: ExponentialBackoff = ExponentialBackoff(),
) {
    /** D17 JIT 激活集（当前被激活的工具名集合；重连后与最新清单差分清洗）。 */
    private val activatedToolNames = mutableSetOf<String>()

    val activatedToolNamesSnapshot: Set<String> get() = activatedToolNames.toSet()

    /** 记录 JIT 激活集（覆盖写，调用方负责集合正确性）。 */
    fun markActivated(names: Set<String>) {
        activatedToolNames.clear()
        activatedToolNames.addAll(names)
    }

    /** D17 差分清洗后的激活集变化回调（dropped = 被剔除的下线工具，kept = 保留集）。 */
    var onActivationChanged: ((List<String>, List<String>) -> Unit)? = null

    /** D18 断连回告回调（在途 N 个已取消、不重放）。 */
    var onDisconnectReport: ((DisconnectReport) -> Unit)? = null

    /** T4-4 积压回告回调（离线窗口内丢弃的工具调用总数，不重放）。 */
    var onBacklogReport: ((BacklogReport) -> Unit)? = null

    /** D19 失效感知回调：订阅资源数据变更（不自动重读，仅回告）。 */
    var onResourceUpdated: ((String) -> Unit)? = null

    private var wasOffline = false
    private var reconnectAttempts = 0
    private var state = ConnectionState.UNKNOWN
    private var droppedBacklog = 0

    /** 是否处于离线（断连）窗口——执行环据此将到达的工具调用判为积压丢弃。 */
    val isOffline: Boolean get() = state == ConnectionState.OFFLINE

    /** 离线窗口内累计丢弃的积压工具调用数（恢复回告后清零）。 */
    val droppedBacklogCount: Int get() = droppedBacklog

    /** canonical 积压丢弃结果文本（isError，供 LLM 自纠，不重放）。 */
    val backlogDroppedMessage: String
        get() = "⚠ 连接中断，积压请求已丢弃，不重放（写操作重放有副作用风险）"

    /** D19 失效感知 canonical TrackNote（订阅资源数据变更，不自动重读）。 */
    val resourceStaleMessage: String
        get() = "⚠ 数据已变更，如需最新请重新读取（不自动重读）"

    /**
     * 健康状态处理器（健康信号唯一入口，供平台侧心跳/DeathRecipient 显式驱动）。
     * 等待退避时长由 [lastBackoffWait] 透出，实际 sleep 留平台侧。
     */
    fun handleHealthState(next: ConnectionState): ReconnectReport? {
        state = next
        if (next == ConnectionState.OFFLINE) {
            wasOffline = true
            onDisconnected()
            return null
        }
        if (next == ConnectionState.ONLINE) {
            // 首探成功（unknown→online）无需重连；仅「曾离线后恢复」才重连。
            if (!wasOffline) return null
            wasOffline = false
            val report = reconnectWithBackoff()
            if (report.success) reportBacklog()
            return report
        }
        return null // degraded / unknown：保持现状，不动作
    }

    /** 本次重连前建议的退避等待（调度执行面留平台侧；null = 立即重连）。 */
    var lastBackoffWait: Duration? = null
        private set

    private fun reconnectWithBackoff(): ReconnectReport {
        if (reconnectAttempts > 0) {
            lastBackoffWait = backoff.delayFor(reconnectAttempts - 1)
        } else {
            lastBackoffWait = null
        }
        val report = reconnect()
        if (report.success) reconnectAttempts = 0 else reconnectAttempts++
        return report
    }

    /** D18 断连处置：取消在途请求 + 回告在途数量（不重放）。 */
    private fun onDisconnected() {
        val n = face.inFlightCount()
        face.cancelActiveRequest()
        client.stopNotificationListener() // server 不可达：停推通道（避免无谓重连）
        onDisconnectReport?.invoke(DisconnectReport(inFlightCancelled = n))
    }

    /**
     * 重连核心（D17）：重 negotiate + 重 listTools + 激活集差分清洗。失败返回
     * success=false 且不动激活集（下次 offline→online 或外部重试再次触发）。
     */
    fun reconnect(): ReconnectReport {
        return try {
            client.resetNegotiation() // 旧 session 失效，强制重握手
            client.negotiate()
            val newNames = client.listToolNames().toSet() // 重 listTools（刷新 face 缓存）
            val dropped = activatedToolNames.filter { it !in newNames }
            if (dropped.isNotEmpty()) {
                activatedToolNames.removeAll(dropped.toSet())
                onActivationChanged?.invoke(dropped, activatedToolNames.toList())
            }
            resyncSubscriptions() // T4-5：重放订阅（server 重启清空订阅）
            ReconnectReport(success = true, droppedTools = dropped, currentTools = newNames.toList())
        } catch (e: Exception) {
            ReconnectReport(success = false, error = e)
        }
    }

    /**
     * 离线窗口内到达的工具调用，整体丢弃（不重放）。执行环调用本方法计数。
     */
    fun noteBacklogDropped(n: Int = 1) {
        droppedBacklog += n
    }

    /** 恢复成功后回报离线窗口积压并清零（无积压则不发）。 */
    private fun reportBacklog() {
        if (droppedBacklog <= 0) return
        val n = droppedBacklog
        droppedBacklog = 0
        onBacklogReport?.invoke(BacklogReport(droppedCount = n))
    }

    /** 重连后重放订阅（T4-5）：先按本地已记录 uri 重发（force 跳过去重），再
     * best-effort 重列补订新增 uri；两步均单条失败不阻断（DEGRADE 留痕语义）。 */
    private fun resyncSubscriptions() {
        try {
            val known = client.subscribedUriSet()
            for (uri in known) {
                runCatching { client.subscribeResourceForce(uri) }
            }
            runCatching {
                for (uri in client.listResourceUris()) {
                    if (uri !in known) {
                        runCatching { client.subscribeResourceForce(uri) }
                    }
                }
            }
        } catch (_: Exception) {
            // resync 失败不阻断连接（DEGRADE 留痕语义）
        }
    }
}
