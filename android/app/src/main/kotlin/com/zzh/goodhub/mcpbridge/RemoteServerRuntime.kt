package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.McpConnectionCore
import goodhub.core.mcp.ServerEndpoint
import goodhub.core.mcp.ServerPrivacyTier
import goodhub.core.tool.McpToolFaceMirror

/**
 * 远程 MCP 端点运行时挂载枢纽（会话接线批③ R2；形态裁决 = 常驻池同构
 * [LocalPluginRuntime]——消费点统一「快照合并」替代 per-Run assemble 旧形态）。
 *
 * 语义源 pre-p5-dart-archive `mcp_runtime.dart _assembleInner` 远程端点段 +
 * `server_endpoints.dart` 挂载位语义，契约镜像：
 * - enabled 闸门（M4-T5 节点卡开关）：false = 卸载态——配置与令牌保留，重开即恢复；
 * - **无信任闸门**（远程端点是用户显式添加，不同于本地插件第三方发现面）；
 * - 隐私分层（Provider×Tier）：tier=PRIVATE 进 privateServerIds 单槽门控
 *   （私有≠免隔离），PUBLIC 默认激活（缺省兜底 private 沉默即安全）；
 * - F3 宁缺勿炸：单端点协商失败 close + 通告 + 继续挂其余；
 * - 保留命名空间断言（#15）：`host` 拒装；
 * - 差分刷新（目录变更/开关写热刷新）：新增挂载、消失/禁用摘除、在池且
 *   enabled 不动（连接保持，避免每次刷重连抖动）+ [changesFlow] 变更时钟；
 * - 钉选默认私有服务：defaultPrivateIdProvider 注入（default.private.server
 *   键单源与本地插件段共用；不在池 = null 诚实回退）。
 *
 * **命名债声明**：[LocalPluginFace] 实为「单 Server 工具面」通用件（对位
 * mcp_tool_face.dart：tools/list 分页拉全 + visibility/annotations 解析 +
 * content 信封 + 进度 + cancel——MCP 协议标准面，传输无关），本运行时直接
 * 复用；改名收敛随面重命名批。
 */
class RemoteServerRuntime(
    private val store: ServerEndpointStoreBridge,
    /** 客户端工厂注入位（生产 = HttpTransportMirror 的 McpClientCore；测试 = fake 面）。 */
    private val clientFactory: (endpoint: String, apiKey: String?) -> McpClientCore,
    /** 钉选默认私有服务 id 读取（default.private.server 键单源；null = 未钉选）。 */
    private val defaultPrivateIdProvider: () -> String? = { null },
    /** face 级 ops 审计汇（N4 全链路；null = 不审计）。 */
    private val faceAudit: ((tool: String, ok: Boolean, error: String?) -> Unit)? = null,
    /** sampling 反向处理器供给（反向 sampling 接线批：per-serverKey 配额分池；null = 反向帧 -32601 拒绝）。 */
    private val samplingHandlerOf: ((serverId: String) -> goodhub.core.mcp.SamplingRequestHandler?)? = null,
    private val notifier: Notifier? = null,
    /** Skill 注册表（批六：mountOne 成功后 CoW 同步 prompts → appScoped 注册；null = 不收编）。 */
    private val skillRegistry: goodhub.core.tool.SkillRegistry? = null,
    /** 健康调度开关（健康调度批：HTTP 轮询端点周期心跳 + offline→online 重连；测试注入关闭）。 */
    private val healthEnabled: Boolean = true,
    /** 变更时钟（UI 重扫 + 装配消费共用；差分刷新递增）。 */
    val changesFlow: kotlinx.coroutines.flow.MutableStateFlow<Int> = kotlinx.coroutines.flow.MutableStateFlow(0),
) {

    /**
     * 挂载快照（与 [LocalPluginRuntime.Snapshot] 同形状——装配消费点一次读取，
     * Run/请求内稳定；消费方禁持引用跨刷新）。
     */
    data class Snapshot(
        val faces: Map<String, McpToolFaceMirror>,
        val connections: Map<String, GuardedConnectionMirror>,
        val summaries: Map<String, String>,
        /** 展示名投影（serverId → 端点展示名）。 */
        val titles: Map<String, String>,
        /** 私有服务 id 集（tier=PRIVATE；单槽互斥门控，§MO 私有≠免隔离）。 */
        val privateServerIds: Set<String>,
        /** 会话绑定（钉选默认私有服务；不在池 = null）。 */
        val defaultPrivateId: String?,
    )

    private class Mount(
        val endpoint: ServerEndpoint,
        val client: McpClientCore,
        val face: LocalPluginFace,
        val connection: GuardedConnectionMirror,
        val summary: String,
        /** 健康调度（健康调度批：HTTP 轮询传输可轮询；null = 测试注入关闭）。 */
        val health: HealthHandle?,
    )

    /** 单端点健康调度句柄（状态机信号 → McpConnectionCore 重连编排 → 通告）。 */
    internal class HealthHandle(
        val core: McpConnectionCore,
        val scheduler: McpHealthScheduler,
    )

    /**
     * 健康句柄装配（internal 供同模块向量测试直驱 [McpHealthScheduler.tick]）：
     * 心跳探活 → ConnectionHealthState → McpConnectionCore 重连编排（D17 差分
     * 清洗 + T4-5 订阅重放）→ 通告。
     */
    internal fun buildHealthHandle(
        serverId: String,
        displayName: String,
        client: McpClientCore,
        face: LocalPluginFace,
        /** 单次探活超时（生产默认 5s；测试注入短超时驱动超时路径）。 */
        probeTimeout: java.time.Duration = java.time.Duration.ofSeconds(5),
        /** 忙时免判谓词注入（生产缺省 = face 在途流；测试注入可控谓词）。 */
        isAliveOverride: (() -> Boolean)? = null,
    ): HealthHandle {
        val adapter = McpReconnectAdapter(client, face)
        val core = McpConnectionCore(
            serverId = serverId,
            client = adapter,
            face = adapter,
        )
        core.onActivationChanged = { dropped, kept ->
            notifier?.note(
                if (dropped.isEmpty()) "↻ $displayName 重连完成｜工具 ${kept.size} 项"
                else "⚠ $displayName 重连完成｜下线工具 ${dropped.size} 项: ${dropped.joinToString()}",
                danger = dropped.isNotEmpty(),
            )
        }
        core.onDisconnectReport = { r ->
            notifier?.note("✂ $displayName 断连｜在途 ${r.inFlightCancelled} 个已取消（不重放）", danger = true)
        }
        // D19 失效感知（批六：订阅资源数据变更回告——不自动重读，canonical 文本单源）。
        core.onResourceUpdated = { uri ->
            notifier?.note("⟳ $displayName｜${core.resourceStaleMessage}（$uri）", danger = false)
        }
        // T4-4 积压回告（恢复成功后 backlog 清零前经此通告——canonical 文本单源）。
        core.onBacklogReport = { r ->
            notifier?.note(
                "[$displayName] ${core.backlogDroppedMessage}（丢弃 ${r.droppedCount} 笔）",
                danger = true,
            )
        }
        val state = goodhub.core.mcp.ConnectionHealthState(
            // 忙时免判（健康调度收尾批）：探活超时仅在「无在途流式请求」时计数
            // ——server 忙（在途 >0）= 活着，跳过本次不判 offline。
            isAlive = isAliveOverride ?: { face.inFlightCount > 0 },
        )
        val sched = McpHealthScheduler(
            ping = { client.ping() },
            state = state,
            probeTimeout = probeTimeout,
        )
        state.on { next ->
            val report = core.handleHealthState(next)
            if (report != null && !report.success) {
                notifier?.note("↯ $displayName 重连失败：${report.error?.toString() ?: "未知"}（退避重试）", danger = true)
            }
        }
        sched.start()
        return HealthHandle(core, sched)
    }

    private val lock = Any()
    private val mounts = linkedMapOf<String, Mount>()

    /** 变更通告（UI/装配订阅时钟；快照换代即 +1）。 */
    fun bumpChanges() {
        changesFlow.value = changesFlow.value + 1
    }

    /** 挂载快照（锁内浅拷贝；消费点一次读取）。 */
    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            faces = mounts.mapValues { it.value.face as McpToolFaceMirror },
            connections = mounts.mapValues { it.value.connection },
            summaries = mounts.mapValues { it.value.summary },
            titles = mounts.mapValues { it.value.endpoint.name },
            privateServerIds = mounts.values
                .filter { it.endpoint.tier == ServerPrivacyTier.PRIVATE }
                .map { it.endpoint.id }
                .toSet(),
            defaultPrivateId = defaultPrivateIdProvider()
                ?.takeIf { it.isNotEmpty() && it in mounts },
        )
    }

    /**
     * 差分刷新（目录变更/开关写）：删除/禁用摘除、新增/恢复挂载、在池且
     * enabled 不动（连接保持）；有变更才 bump 时钟。
     */
    fun refresh() {
        val current = store.load().associateBy { it.id }
        var changed = false
        // 摘除：目录消失 / enabled=false 卸载态（配置与令牌保留）。
        val stale = synchronized(lock) {
            mounts.values.filter { m ->
                val ep = current[m.endpoint.id]
                ep == null || !ep.enabled
            }.map { it.endpoint.id }
        }
        for (id in stale) {
            unmount(id)
            changed = true
        }
        // 新增：目录在位、enabled、未在池。
        for (ep in current.values) {
            if (!ep.enabled) continue
            val mounted = synchronized(lock) { mounts.containsKey(ep.id) }
            if (!mounted && mountOne(ep)) changed = true
        }
        if (changed) bumpChanges()
    }

    /** 摘除单端点（close 即断连；幂等——重开开关即恢复挂载）。 */
    fun unmount(id: String) {
        val m = synchronized(lock) { mounts.remove(id) } ?: return
        m.health?.scheduler?.shutdown()
        runCatching { m.client.close() }
        notifier?.note("✓ 已卸载远程服务 ${m.endpoint.name}", danger = false)
    }

    /** 释放全部（进程级生命周期）。 */
    fun close() {
        synchronized(lock) {
            for (m in mounts.values) {
                m.health?.scheduler?.shutdown()
                runCatching { m.client.close() }
            }
            mounts.clear()
        }
        bumpChanges()
    }

    /**
     * 挂载单端点（enabled 判定前置 + 保留字断言 + F3 宁缺勿炸）。阻塞语义
     * （HTTP 协商 + listTools）——调用方须在后台线程执行。
     */
    fun mountOne(endpoint: ServerEndpoint): Boolean {
        if (endpoint.id.isEmpty()) return false
        if (!endpoint.enabled) return false
        // 保留命名空间断言（#15）：宁缺勿炸，不因一条误声明炸掉整轮。
        if (endpoint.id == "host") {
            notifier?.note("⚠ 远程服务 ${endpoint.name} serverId 保留字拒装", danger = true)
            return false
        }
        val mounted = synchronized(lock) { mounts.containsKey(endpoint.id) }
        if (mounted) return false
        val client = clientFactory(endpoint.endpoint, store.apiKey(endpoint.id))
        return try {
            val caps = client.negotiate()
            // face 复用声明见类头（单 Server 工具面 = MCP 协议标准面，传输无关）。
            val face = LocalPluginFace(
                serverId = endpoint.id,
                client = client,
                opsAudit = faceAudit,
                serverRequestHandler = samplingHandlerOf?.invoke(endpoint.id)?.let { h ->
                    goodhub.core.mcp.ServerRequestHandler { m, p -> h.handle(m, p, null) }
                },
            )
            face.listTools()
            val capsVersion = caps.serverVersion?.let { " v$it" } ?: ""
            val summary = "${caps.serverName ?: endpoint.name} $capsVersion".trim() +
                if (caps.isTier1) " Tier 1" else " Tier 2"
            // 健康调度接线（健康调度批）：心跳探活 → 状态机 → McpConnectionCore
            // 重连编排 → 通告。D16 作用域隔离：HTTP 轮询传输可轮询；Binder 路
            // 严禁轮询（不走本运行时）。装配体 = buildHealthHandle（internal，测试直驱）。
            val health = if (healthEnabled) {
                buildHealthHandle(endpoint.id, endpoint.name, client, face)
            } else {
                null
            }
            synchronized(lock) {
                mounts[endpoint.id] = Mount(
                    endpoint = endpoint,
                    client = client,
                    face = face,
                    connection = LocalPluginConnection(),
                    summary = summary,
                    health = health,
                )
            }
            notifier?.note("✓ 已连接 ${endpoint.name}$capsVersion｜ 自动挂载", danger = false)
            // CoW 模板同步（批六：prompts/list → appScoped Skill 注册；hasPrompts
            // 门控 + 撞名跳过通告——skillRegistry 非空才收编）。
            if (caps.hasPrompts && skillRegistry != null) {
                val mirror = object : CowClientMirror {
                    override val capsHasPrompts = true
                    override fun sync(): List<CowSyncItem> =
                        client.listPrompts().mapNotNull { p ->
                            val name = p.get("name")
                                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                                ?: return@mapNotNull null
                            val content = runCatching { client.getPromptRaw(name) }.getOrNull()
                                ?: return@mapNotNull null
                            CowSyncItem(skillName = "cow/$name", content = content)
                        }
                }
                CowSkillSync.syncAll(
                    clients = mapOf(endpoint.id to mirror),
                    skills = { name, content ->
                        skillRegistry.register(
                            goodhub.core.tool.Skill(
                                name = name,
                                scope = goodhub.core.tool.SkillScope.appScoped,
                                description = name,
                                content = content,
                                source = goodhub.core.tool.SkillSource.cow,
                                serverId = endpoint.id,
                            ),
                        )
                    },
                    note = { msg, danger -> notifier?.note(msg, danger = danger) },
                )
            }
            true
        } catch (e: Exception) {
            // F3：失败路径必须 close（泄连接防回归）+ 通告 + 继续挂其余。
            runCatching { client.close() }
            notifier?.note("⚠ 远程服务 ${endpoint.name} 挂载失败: $e", danger = true)
            false
        }
    }

    companion object {

        /**
         * 双运行时快照合并（装配消费单点：本地插件 + 远程端点 → 装配形状）。
         * 钉选合并 = 本地优先（同键单源下两 provider 读同 prefs，远端兜底）。
         */
        fun merge(
            local: LocalPluginRuntime.Snapshot?,
            remote: Snapshot?,
        ): LocalPluginRuntime.Snapshot {
            val empty = LocalPluginRuntime.Snapshot(
                faces = emptyMap(),
                connections = emptyMap(),
                summaries = emptyMap(),
                titles = emptyMap(),
                privateServerIds = emptySet(),
                defaultPrivateId = null,
            )
            if (remote == null) return local ?: empty
            val base = local ?: empty
            return LocalPluginRuntime.Snapshot(
                faces = base.faces + remote.faces,
                connections = base.connections + remote.connections,
                summaries = base.summaries + remote.summaries,
                titles = base.titles + remote.titles,
                privateServerIds = base.privateServerIds + remote.privateServerIds,
                defaultPrivateId = base.defaultPrivateId ?: remote.defaultPrivateId,
            )
        }
    }
}
