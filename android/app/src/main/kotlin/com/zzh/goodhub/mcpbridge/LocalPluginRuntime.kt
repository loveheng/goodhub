package com.zzh.goodhub.mcpbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import goodhub.core.mcp.McpClientCore
import goodhub.core.mcp.ServerCapabilities
import goodhub.core.plugin.LocalPluginInfo
import goodhub.core.tool.McpToolFaceMirror
import goodhub.core.tool.ToolExecutionResult

/**
 * 本地插件运行时挂载枢纽（native-migration 插件挂载批；语义源 pre-p5-dart-archive
 * `mcp_runtime.dart _assembleInner` 本地插件段，契约逐位镜像）。
 *
 * 形态判据（window-kernel-split §1.1）：**单一 owner 禁就地构造**——插件连接池
 * 由本件持有（应用级），装配消费点（聊天 Run / PC 网关）只读 [snapshot] 快照；
 * 挂载/摘除走 [remountAll]/[refresh]，消费点禁触碰连接池。
 *
 * 镜像契约：
 * - 信任闸门 = `localPluginMountAllowed`（信任 ∧ 开关单一入口；W1-S03 红线），
 *   headless 同口径——未信任第三方跳过 + [Notifier] 留痕（禁静默）；
 * - 挂载序（每插件）：保留命名空间断言（`host` 拒装，宁缺勿炸）→ createClient →
 *   `samplingEnabled = true`（托管 server 声明 sampling，§3.11 消费面）→ negotiate →
 *   face.listTools → 入池；失败 close + 通告 + 继续挂其余（F3 宁缺勿炸）；
 * - **私有单槽门控（私有≠免隔离）**：本地插件全部进 `privateServerIds`，不进
 *   activatedServers 默认激活，须被 `use_server` 单槽门控（旧装配段裁决原文）；
 *   会话绑定 = 钉选默认私有服务（`default.private.server` 键单源），未绑定 = null；
 * - 热刷新：包变更（ADDED/REMOVED/REPLACED 广播）与治理写（信任/开关）→
 *   [refresh] 差分重挂 + [changesFlow] 递增（UI 重扫与装配消费共用时钟）；
 * - 摘除即断连：消失插件的 client.close()（传输 unbind）；重装同包自动重挂。
 */
class LocalPluginRuntime(
    private val scanner: PluginScanFace,
    private val trust: PluginTrustStore,
    private val switches: PluginSwitchStore,
    /** 客户端工厂注入位（生产 = LocalPluginClientFactory.binder；测试 = fake 面）。 */
    private val clientFactory: (info: LocalPluginInfo) -> McpClientCore,
    /** 钉选默认私有服务 id 读取（`default.private.server` 键单源；null = 未钉选）。 */
    private val defaultPrivateIdProvider: () -> String? = { null },
    /** face 级 ops 审计汇（N4 全链路；null = 不审计）。 */
    private val faceAudit: ((tool: String, ok: Boolean, error: String?) -> Unit)? = null,
    /** sampling 反向处理器供给（反向 sampling 接线批：per-serverKey 配额分池；null = 反向帧 -32601 拒绝）。 */
    private val samplingHandlerOf: ((serverId: String) -> goodhub.core.mcp.SamplingRequestHandler?)? = null,
    /** M1 认领消费钩子（ai-app-split §3 Notify-then-Pull 的 Pull 面）：挂载后宿主自主
     *  claim_ai_task 认领远端 AI 任务并 apply_ai_result 回写；null = 不消费（任务留池）。
     *  周期排空由 Runtime 侧驱动（30s 轮询 + 挂载即排），实现方只做单轮认领-推理-回写。 */
    private val taskDrainHook: ((serverId: String, face: LocalPluginFace) -> Unit)? = null,
    private val notifier: Notifier? = null,
    /** 变更时钟（UI 重扫 + 装配消费共用；差分刷新/治理写递增）。 */
    val changesFlow: kotlinx.coroutines.flow.MutableStateFlow<Int> = kotlinx.coroutines.flow.MutableStateFlow(0),
) {

    /** 单插件连接（挂载期在池物；镜像 McpConnection 的 Guarded 面最小形态）。 */
    private class Mount(
        val info: LocalPluginInfo,
        val client: McpClientCore,
        val face: LocalPluginFace,
        val connection: GuardedConnectionMirror,
        val summary: String,
    )

    /**
     * 挂载快照（装配消费点一次读取；Run/请求内稳定——消费方禁持引用跨刷新）。
     * [pluginSchemaSchemas] 语义由消费方经 faces 缓存推导（禁在快照里二次缓存）。
     */
    data class Snapshot(
        val faces: Map<String, McpToolFaceMirror>,
        val connections: Map<String, GuardedConnectionMirror>,
        val summaries: Map<String, String>,
        /** 展示名投影（serverId → serverTitle；会话绑定弹层/发现面 UI 用）。 */
        val titles: Map<String, String> = emptyMap(),
        /** 私有服务 id 集（本地插件全部私有：单槽互斥门控，§MO 私有≠免隔离）。 */
        val privateServerIds: Set<String>,
        /** 会话绑定（钉选默认私有服务；不在池 = null）。 */
        val defaultPrivateId: String?,
    )

    private val lock = Any()
    private val mounts = linkedMapOf<String, Mount>()
    private var watcherRegistered = false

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
            titles = mounts.mapValues { it.value.info.serverTitle },
            privateServerIds = mounts.keys.toSet(),
            defaultPrivateId = defaultPrivateIdProvider()?.takeIf { it.isNotEmpty() && it in mounts },
        )
    }

    /**
     * 全量重挂（先卸后挂；F3 宁缺勿炸逐插件继续）。应用启动/显式重扫入口。
     * 阻塞语义（binder 冷启动 + 协商）——调用方须在后台线程执行。
     */
    fun remountAll() {
        val infos = scanner.scan()
        synchronized(lock) {
            for (m in mounts.values) runCatching { m.client.close() }
            mounts.clear()
        }
        for (info in infos) mountOne(info)
        bumpChanges()
    }

    /**
     * 差分刷新（包变更/治理写）：新增挂载、消失摘除、在池且仍合规的不动
     * （连接保持，避免每次刷重连抖动）；开关关闭 = 摘除（下次开启重挂）。
     */
    fun refresh() {
        val infos = scanner.scan().associateBy { it.packageName }
        var changed = false
        // 摘除：包消失 / 开关关闭 / 信任撤销（第三方换签名同口径——指纹在闸门复核）。
        val stale = synchronized(lock) {
            mounts.values.filter { m ->
                val info = infos[m.info.packageName]
                info == null || !localPluginMountAllowed(info, trust, switches)
            }.map { it.info.serverId }
        }
        for (id in stale) {
            unmount(id)
            changed = true
        }
        // 新增：扫描到且未在池且过闸门。
        for (info in infos.values) {
            val mounted = synchronized(lock) { mounts.containsKey(info.serverId) }
            if (!mounted && mountOne(info)) changed = true
        }
        if (changed) bumpChanges()
    }

    /** 摘除单插件（close 即断连 + unbind；幂等）。 */
    fun unmount(serverId: String) {
        val m = synchronized(lock) { mounts.remove(serverId) } ?: return
        runCatching { m.client.close() }
        notifier?.note("✓ 已摘除本地插件 ${m.info.serverTitle}", danger = false)
    }

    /** 释放全部（Activity 销毁/运行时退役；包监听不注销——进程级生命周期）。 */
    fun close() {
        synchronized(lock) {
            for (m in mounts.values) runCatching { m.client.close() }
            mounts.clear()
        }
        bumpChanges()
    }

    /**
     * 挂载单插件（信任 ∧ 开关闸门前置；镜像 mcp_runtime 本地插件段挂载序）。
     * 阻塞语义（negotiate + listTools 走 binder）——调用方须在后台线程。
     */
    fun mountOne(info: LocalPluginInfo): Boolean {
        if (info.serverId.isEmpty()) return false
        val allowed = localPluginMountAllowed(info, trust, switches)
        if (!allowed) {
            // 网关 headless 同口径：未信任第三方跳过留痕，不阻塞其余插件。
            notifier?.note("⚠ 本地插件 ${info.serverTitle} 未过信任闸门，跳过挂载", danger = true)
            return false
        }
        val mounted = synchronized(lock) { mounts.containsKey(info.serverId) }
        if (mounted) return false
        // 保留命名空间断言（#15）：宁缺勿炸，不因一条误声明炸掉整轮。
        if (info.serverId == "host") {
            notifier?.note("⚠ 本地插件 ${info.serverTitle} serverId 保留字拒装", danger = true)
            return false
        }
        val client = clientFactory(info)
        return try {
            client.samplingEnabled = true // 托管 server：声明 sampling（§3.11 消费面）
            val caps: ServerCapabilities = client.negotiate()
            val face = LocalPluginFace(
                serverId = info.serverId,
                client = client,
                opsAudit = faceAudit,
                serverRequestHandler = samplingHandlerOf?.invoke(info.serverId)?.let { h ->
                    goodhub.core.mcp.ServerRequestHandler { m, p -> h.handle(m, p, null) }
                },
            )
            face.listTools()
            val capsVersion = caps.serverVersion?.let { " v$it" } ?: ""
            val summary = "${caps.serverName ?: info.serverTitle} (本地) ${if (caps.isTier1) "Tier 1" else "Tier 2"}"
            synchronized(lock) {
                mounts[info.serverId] = Mount(
                    info = info,
                    client = client,
                    face = face,
                    connection = LocalPluginConnection(),
                    summary = summary,
                )
            }
            notifier?.note("✓ 本地插件 ${info.serverTitle} ${caps.serverName ?: "?"}｜ 自动挂载", danger = false)
            taskDrainHook?.let { hook ->
                Thread({
                    while (synchronized(lock) { mounts.containsKey(info.serverId) }) {
                        runCatching { hook(info.serverId, face) }
                            .onFailure {
                                notifier?.note("⚠ 本地插件 ${info.serverTitle} 任务认领失败: $it", danger = true)
                            }
                        runCatching { Thread.sleep(30_000) }
                    }
                }, "mcp-task-drain-${info.serverId}").apply { isDaemon = true }.start()
            }
            true
        } catch (e: Exception) {
            // F3：失败路径必须 close（泄连接防回归）+ 通告 + 继续挂其余。
            runCatching { client.close() }
            notifier?.note("⚠ 本地插件 ${info.serverTitle} 挂载失败: $e", danger = true)
            false
        }
    }

    /**
     * 包变更广播监听（生产接线专用；测试面不注册）。ADDED/REMOVED/REPLACED →
     * 后台差分刷新（装完不用重启的机制底座，local-plugin-access-trust §6）。
     */
    fun registerPackageWatcher(context: Context) {
        synchronized(lock) {
            if (watcherRegistered) return
            watcherRegistered = true
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    Thread {
                        runCatching { refresh() }
                            .onFailure { System.err.println("[DEGRADE] plugin package refresh: $it") }
                    }.start()
                }
            },
            filter,
            Context.RECEIVER_NOT_EXPORTED,
        )
    }
}

/**
 * 本地插件连接守卫（GuardedConnectionMirror 最小形态）。
 *
 * Binder 传输自愈语义（DEAD→下次 send 自动 rebind + 冷启动超时抛错 + 死亡
 * 秒级收敛）已覆盖旧 McpConnection 离线窗口的主要风险面；本守卫留离线判定
 * 注入位（[dropWhen] 命中 → 积压整体丢弃不重放，T4-4 口径），缺省直通 =
 * 「恒可用」诚实语义（自愈传输下无显式离线态）。完整健康调度（McpConnectionCore
 * 接线：退避重连/差分清洗/积压回告）归健康调度批登记。
 */
class LocalPluginConnection(
    private val dropWhen: () -> Boolean = { false },
) : GuardedConnectionMirror {

    override fun guardExecute(run: () -> ToolExecutionResult): ToolExecutionResult =
        if (dropWhen()) {
            ToolExecutionResult(
                content = "⚠ 连接中断，积压请求已丢弃，不重放（写操作重放有副作用风险）",
                isError = true,
            )
        } else {
            run()
        }
}
