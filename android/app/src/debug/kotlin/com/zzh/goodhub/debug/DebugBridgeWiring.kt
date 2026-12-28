package com.zzh.goodhub.debug

import androidx.activity.ComponentActivity
import com.appdebugbridge.DebugBridge
import com.appdebugbridge.DebugLogEntry
import com.appdebugbridge.DebugLogSink
import com.appdebugbridge.DebugMetrics
import com.appdebugbridge.DebugRouteRegistry
import com.appdebugbridge.DebugScreenshot
import com.appdebugbridge.StateRevisionCounter
import com.appdebugbridge.action.DebugActions
import com.appdebugbridge.actions.ActionContract
import com.appdebugbridge.actions.ActionDescriptor
import com.appdebugbridge.actions.ActionResult
import com.appdebugbridge.capabilities.CapabilityRegistry
import com.appdebugbridge.capabilities.ActionInvocation
import com.appdebugbridge.capabilities.EdgeKind
import com.appdebugbridge.capabilities.InPageFeature
import com.appdebugbridge.capabilities.PrimaryDomain
import com.appdebugbridge.capabilities.RiskLevel
import com.appdebugbridge.capabilities.SceneType
import com.appdebugbridge.capabilities.SubFeatureNode
import com.appdebugbridge.capabilities.TransitionEdge
import com.appdebugbridge.orchestration.RunLifecycleListener
import com.appdebugbridge.orchestration.RunRecord
import com.appdebugbridge.orchestration.RunStatus
import com.zzh.goodhub.BuildConfig
import com.zzh.goodhub.GoodhubApplication
import com.zzh.goodhub.NativeShellActivity
import com.zzh.goodhub.ui.shell.ShellNavBus
import com.zzh.goodhub.ui.shell.ShellPage
import com.zzh.goodhub.ui.theme.AppTheme
import com.zzh.goodhub.ui.theme.AppThemeController

/**
 * 调试桥全端口装配（debug-bridge 全端口适配批，debug 源集——release 零引用）：
 * 对照 SDK `AI_INTEGRATION.md` §2/§4 装配契约逐端口注入——
 *
 * | 端口 | 注入 | 语义 |
 * |---|---|---|
 * | debugNodeProvider/nodeSource/actionDriver | Compose 语义树投影 | 统一节点源（P0-1），观测+动作双面同树 |
 * | actionHandler | DebugActions::execute | 内置语义动作执行（shell_* 自定义动作走 registry 优先分派） |
 * | backDispatcherProvider | 栈顶 Activity 的 OnBackPressedDispatcher | 0.5.4+：Compose `BackHandler` / `ModalBottomSheet` 先消费 `back`，未消费再回落 Activity finish |
 * | capabilityRegistry | 壳导航能力图 + shell_* 三动作 | capabilities/plan/runs 编排面（此前 501） |
 * | currentNodeProvider | ShellNavBus.top 映射 | 编排 settle 定位（此前缺席 → settle_degraded） |
 * | stateRevisionProvider | StateRevisionCounter | 落定校验/缓存失效/乐观锁（此前缺席恒 0） |
 * | stateProvider | 非敏感应用快照 | /debug/state 的 app 字段 |
 * | logSink | 内存环形缓冲 | /debug/logs（此前 501） |
 * | metricsProvider | DebugMetrics | 内存运行时观测 |
 * | tokenListener | DebugTokenStore 私有目录 | token 发现链持久化（Q7，logcat 轮转兜底） |
 * | idlingProvider | !runActive | 编排稳态落定判据 |
 * | overlayStackProvider | 抽屉/确认卡 | 浮层遮挡区分 |
 * | conditionsProvider | DebugFacts 派生 | B5 状态标签剪枝 |
 * | resetHandler | 清栈回主页 | /debug/reset（破坏性，显式注入） |
 * | runLifecycleListener | 留痕进 logSink | run 生命周期观测（B4） |
 *
 * bump 纪律（SDK §4.7 契约）：仅壳页面栈变更（ShellNavBus.onStackChange）bump
 * revision——通用动作后自动递增会伪造 expect.revisionChanged 落定证据，禁做。
 */
object DebugBridgeWiring {

    private val revision = StateRevisionCounter()
    private val logs = RingBufferSink()

    /** 装配入口（GoodhubApplicationDebug 覆写钩子调用；失败只留痕不阻断启动）。 */
    fun install(app: GoodhubApplication) {
        try {
            installInternal(app)
        } catch (e: Throwable) {
            android.util.Log.w("debug-bridge", "install failed: $e")
        }
    }

    private fun installInternal(app: GoodhubApplication) {
        // 壳页面栈变更 = 唯一已知确定态变更源：bump revision + 日志留痕
        ShellNavBus.onStackChange = { stack ->
            revision.bump()
            logs.log("info", "shell stack → [${stack.joinToString(", ") { DebugNavGraph.nodeIdOf(it) }}]")
        }

        val actions = DebugActions(
            rootProvider = { app.currentActivity?.window?.decorView?.rootView },
            // 动作面与观测面共享同一棵投影树（README 漏接线警戒：两处都必须喂）
            nodeProvider = { app.currentActivity?.let { collectNodes(it) } ?: emptyList() },
            actionDriver = com.appdebugbridge.ui.ActionDriver.COMPOSE_SEMANTICS,
            // 0.5.4+：壳内 ModalBottomSheet / BackHandler 由 Compose 先消费返回键，
            // 未注入时 0.5.2 走 Activity fallback 会直接 finish 整个壳 Activity。
            backDispatcherProvider = { (app.currentActivity as? ComponentActivity)?.onBackPressedDispatcher },
            routeRegistry = DebugRouteRegistry(
                mapOf(
                    "home" to {
                        val ctx = app.currentActivity ?: app
                        ctx.startActivity(
                            android.content.Intent(ctx, NativeShellActivity::class.java)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                ),
            ),
        )

        val registry = buildRegistry(actions, app)

        val bridge = DebugBridge(
            stateProvider = { appState(app) },
            debugNodeProvider = { app.currentActivity?.let { collectNodes(it) } ?: emptyList() },
            nodeSource = "compose",
            actionDriver = com.appdebugbridge.ui.ActionDriver.COMPOSE_SEMANTICS,
            actionHandler = actions::execute,
            screenshotProvider = {
                app.currentActivity?.let { DebugScreenshot.capture(it) } ?: ByteArray(0)
            },
            logSink = logs,
            metricsProvider = { DebugMetrics.snapshot(app.currentActivity) },
            capabilityRegistry = registry,
            currentNodeProvider = { currentNode() },
            stateRevisionProvider = { revision.current },
            idlingProvider = { !DebugFacts.runActive },
            overlayStackProvider = { overlayStack() },
            conditionsProvider = { conditions() },
            resetHandler = { ShellNavBus.resetToHome() },
            tokenListener = { token, port ->
                DebugTokenStore.save(app.filesDir.resolve("debug-bridge"), token, port)
                logs.log("info", "token persisted (port=$port)")
            },
            runLifecycleListener = object : RunLifecycleListener {
                override fun onRunStart(record: RunRecord) {
                    logs.log("info", "run ${record.runId} start (${record.steps.size} steps)")
                }

                override fun onRunEnd(record: RunRecord, status: RunStatus) {
                    logs.log(
                        if (status == RunStatus.COMPLETED) "info" else "warning",
                        "run ${record.runId} end: $status",
                    )
                }
            },
        )
        bridge.start()
        logs.log("info", "bridge listening on 127.0.0.1:${bridge.port} (full-port wiring)")
        // 发现行格式 = 契约 SSOT（ai-debug-bridge.md §14）：CLI 按字面 grep
        // "[debug-bridge] listening"（tag 与正文均需含方括号前缀，缺括号即发现不到）。
        android.util.Log.i("debug-bridge", "[debug-bridge] listening on 127.0.0.1:${bridge.port} token=${bridge.token}")
    }

    private fun collectNodes(activity: android.app.Activity) =
        com.appdebugbridge.compose.ComposeSemanticsCollector.collect(
            activity.findViewById(android.R.id.content),
        )

    private fun currentNode(): String =
        ShellNavBus.top?.let { DebugNavGraph.nodeIdOf(it) } ?: DebugNavGraph.HOME_NODE

    private fun overlayStack(): List<String> = buildList {
        if (DebugFacts.drawerOpen) add(DebugNavGraph.DRAWER_NODE)
        if (DebugFacts.consentPending()) add(DebugNavGraph.CONSENT_NODE)
    }

    private fun conditions(): List<String> =
        DebugFacts.conditions(
            runActive = DebugFacts.runActive,
            gatewayRunning = DebugFacts.gatewayRunning,
            consentPending = DebugFacts.consentPending(),
            engineResident = DebugFacts.engineResidentNow(),
        ) + if (AppThemeController.current == AppTheme.dark) listOf("theme:dark") else emptyList()

    /** 非敏感应用快照（/debug/state 的 app 字段；token/key/会话内容禁入）。 */
    private fun appState(app: GoodhubApplication): Map<String, Any?> = mapOf(
        "version" to BuildConfig.VERSION_NAME,
        "shell" to currentNode(),
        "theme" to AppThemeController.current.name,
        "runActive" to DebugFacts.runActive,
        "gatewayRunning" to DebugFacts.gatewayRunning,
        "engineResident" to DebugFacts.engineResidentNow(),
        "consentPending" to DebugFacts.consentPending(),
    )

    /**
     * 能力图装配（freeze 后不可变）：壳导航域 `/shell`——主页 + 四入口/更新页 +
     * 抽屉/确认卡浮层；边动作 = shell_* 三动作（注册进 actionRegistry 后由
     * SDK 分派总线优先消费，未注册路径回落 actionHandler）。
     */
    private fun buildRegistry(actions: DebugActions, app: GoodhubApplication): CapabilityRegistry {
        val registry = CapabilityRegistry()
        registerShellActions(registry, app)
        // 内置动作收编单总线（README 装配契约）：tap_node/set_text/... 与 shell_* 同源分派
        actions.registerInto(registry.actionRegistry)

        val homeNode = SubFeatureNode(
            nodeId = DebugNavGraph.HOME_NODE,
            name = "聊天主页",
            sceneType = SceneType.PAGE,
            edges = ShellPage.entries.map { page ->
                TransitionEdge(
                    id = "edge_chat_to_${page.name.lowercase()}",
                    targetNodeId = DebugNavGraph.nodeIdOf(page),
                    actions = listOf(
                        ActionInvocation(
                            actionId = DebugNavGraph.ACTION_NAVIGATE,
                            staticArgs = mapOf("page" to page.name),
                            isIdempotent = true,
                            expectedNode = DebugNavGraph.nodeIdOf(page),
                        ),
                    ),
                    kind = EdgeKind.NATURAL,
                    expectedNode = DebugNavGraph.nodeIdOf(page),
                    description = "压入${page.title}",
                )
            },
        )
        val pageNodes = ShellPage.entries.map { page ->
            SubFeatureNode(
                nodeId = DebugNavGraph.nodeIdOf(page),
                name = page.title,
                sceneType = SceneType.PAGE,
                inPageFeatures = inPageFeaturesFor(page),
                edges = listOf(
                    popBackEdge(pageKey = page.name.lowercase(), from = DebugNavGraph.nodeIdOf(page)),
                    TransitionEdge(
                        id = "edge_${page.name.lowercase()}_home",
                        targetNodeId = DebugNavGraph.HOME_NODE,
                        actions = listOf(
                            ActionInvocation(
                                actionId = DebugNavGraph.ACTION_HOME,
                                isIdempotent = true,
                                expectedNode = DebugNavGraph.HOME_NODE,
                            ),
                        ),
                        kind = EdgeKind.RESET,
                        expectedNode = DebugNavGraph.HOME_NODE,
                        description = "清栈回聊天主页",
                    ),
                ),
            )
        }
        val overlayNodes = listOf(
            SubFeatureNode(
                nodeId = DebugNavGraph.DRAWER_NODE,
                name = "导航抽屉",
                sceneType = SceneType.DIALOG,
                edges = listOf(popBackEdge("drawer", DebugNavGraph.DRAWER_NODE)),
            ),
            SubFeatureNode(
                nodeId = DebugNavGraph.CONSENT_NODE,
                name = "L2 确认卡",
                sceneType = SceneType.DIALOG,
                edges = listOf(popBackEdge("consent", DebugNavGraph.CONSENT_NODE)),
            ),
        )

        registry.registerDomain(
            PrimaryDomain(
                "shell", "装配壳", DebugNavGraph.HOME_NODE,
                listOf(homeNode) + pageNodes + overlayNodes,
            ),
        )
        registry.freeze()
        return registry
    }

    private fun popBackEdge(pageKey: String, from: String): TransitionEdge = TransitionEdge(
        id = "edge_${pageKey}_back",
        targetNodeId = DebugNavGraph.POP_TARGET,
        actions = listOf(
            ActionInvocation(actionId = DebugNavGraph.ACTION_BACK, isIdempotent = true),
        ),
        kind = EdgeKind.POP,
        expectedNode = null,
        description = "弹出栈顶（动态回退）",
    )

    /**
     * 页内能力声明（InPageFeature = capabilityCatalog 的 featureIds 数据源）：
     * 声明意图与锚点动作供外部 planner/Runner 按 featureIds 建模深功能回归；
     * 风险分级按 SDK C8 口径——MUTATING/DESTRUCTIVE 仅声明供拦截，编排侧默认不自动执行。
     */
    private fun inPageFeaturesFor(page: ShellPage): List<InPageFeature> = when (page) {
        ShellPage.SETTINGS -> listOf(
            InPageFeature(
                id = "settings.theme.switch",
                name = "主题模式切换（暗/亮/暖）",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "暗色"),
                        isIdempotent = true,
                    ),
                ),
                isIdempotent = true,
            ),
            InPageFeature(
                id = "settings.residency.switch",
                name = "端侧驻留策略切换（常驻/即时卸载/智能）",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "常驻"),
                        isIdempotent = true,
                    ),
                ),
                isIdempotent = true,
            ),
            InPageFeature(
                id = "settings.battery.whitelist",
                name = "跳转系统电池优化白名单设置",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "去设置"),
                        isIdempotent = false,
                    ),
                ),
            ),
            InPageFeature(
                id = "settings.runtime.uninstall",
                name = "卸载端侧运行库",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "卸载"),
                        isIdempotent = false,
                    ),
                ),
                riskLevel = RiskLevel.DESTRUCTIVE,
            ),
            InPageFeature(
                id = "settings.pcgateway.regenToken",
                name = "重新生成 PC 配对 Token（旧 Token 立即失效）",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "重新生成"),
                        isIdempotent = false,
                    ),
                ),
                riskLevel = RiskLevel.MUTATING,
            ),
        )
        ShellPage.RESOURCE_CENTER -> listOf(
            InPageFeature(
                id = "resource.tab.switch",
                name = "资源分类 Tab 切换（文件/端侧模型/云端引擎/节点与插件）",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "端侧模型"),
                        isIdempotent = true,
                    ),
                ),
                isIdempotent = true,
            ),
        )
        ShellPage.MEMORY_BOARD -> listOf(
            InPageFeature(
                id = "memory.tab.switch",
                name = "记忆板分栏切换（记忆条目/踩坑教训/操作审计/提示词）",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "踩坑教训"),
                        isIdempotent = true,
                    ),
                ),
                isIdempotent = true,
            ),
        )
        ShellPage.UPDATE -> listOf(
            InPageFeature(
                id = "update.check",
                name = "检查更新（触发更新源网络请求）",
                actions = listOf(
                    ActionInvocation(
                        actionId = "tap_node",
                        staticArgs = mapOf("text" to "检查更新"),
                        isIdempotent = false,
                    ),
                ),
                riskLevel = RiskLevel.MUTATING,
            ),
        )
        ShellPage.TASK_LEDGER -> emptyList()
    }

    private fun registerShellActions(registry: CapabilityRegistry, app: GoodhubApplication) {
        registry.actionRegistry.register(
            ActionDescriptor(
                id = DebugNavGraph.ACTION_NAVIGATE,
                description = "壳内页面跳转（四入口 + 更新；页面名见 available）",
                argsSpec = mapOf("page" to ActionContract.arg("string", required = true)),
            ) { args, _ ->
                val page = ShellPage.entries.firstOrNull { it.name == args["page"]?.toString() }
                if (page == null) {
                    ActionResult(
                        ok = false,
                        error = "unknown_page",
                        data = mapOf("ok" to false, "available" to ShellPage.entries.map { it.name }),
                    )
                } else {
                    ShellNavBus.push(page)
                    ActionResult(
                        ok = true,
                        data = mapOf(
                            "ok" to true,
                            "page" to page.name,
                            "top" to (ShellNavBus.top?.name ?: "CHAT_HOME"),
                        ),
                    )
                }
            },
        )
        registry.actionRegistry.register(
            ActionDescriptor(
                id = DebugNavGraph.ACTION_BACK,
                description = "弹出壳页面栈顶（主页恒在，栈空回 popped=false）",
            ) { _, _ ->
                val popped = ShellNavBus.pop()
                ActionResult(
                    ok = popped,
                    error = if (popped) null else "already_at_home",
                    data = mapOf(
                        "ok" to popped,
                        "popped" to popped,
                        "top" to (ShellNavBus.top?.name ?: "CHAT_HOME"),
                    ),
                )
            },
        )
        registry.actionRegistry.register(
            ActionDescriptor(
                id = DebugNavGraph.ACTION_HOME,
                description = "清壳页面栈回聊天主页（RESET 兜底边）",
            ) { _, _ ->
                ShellNavBus.resetToHome()
                ActionResult(ok = true, data = mapOf("ok" to true, "top" to "CHAT_HOME"))
            },
        )
        // AIDL 接缝探针（2026-12-21）：直连插件服务跑契约向量（发现/bind/initialize/
        // tools-list/F1 异步/负向错误码），不经宿主传输层状态机。
        registry.actionRegistry.register(
            ActionDescriptor(
                id = "aidl_probe",
                description = "AIDL 接缝探针：直连插件服务跑契约向量（发现/bind/initialize/tools-list/F1 异步/负向）",
            ) { _, _ ->
                val d = AidlSeamProbe.run(app, "app.shiguang.shiguang")
                ActionResult(ok = d["ok"] as? Boolean ?: false, data = d)
            },
        )
        // 网关自观测计数器（可观测性批）：连接/请求/鉴权拒绝/工具调用——僵死类
        // 故障不再只能靠外部 ping 兜底。
        registry.actionRegistry.register(
            ActionDescriptor(
                id = "gateway_metrics",
                description = "网关自观测计数：connections/requests/auth_failures/tool_calls/tool_errors",
            ) { _, _ ->
                ActionResult(ok = true, data = com.zzh.goodhub.mcpbridge.GatewayMetrics.snapshot())
            },
        )
    }

    /** 内存环形日志缓冲（/debug/logs 端口；上限 500 条，增量游标 = revision）。 */
    private class RingBufferSink(private val capacity: Int = 500) : DebugLogSink {
        private val buffer = java.util.ArrayDeque<DebugLogEntry>(capacity)

        @Volatile
        private var rev: Int = 0

        @Synchronized
        fun log(level: String, message: String) {
            buffer.addLast(DebugLogEntry(System.currentTimeMillis(), level, message))
            while (buffer.size > capacity) buffer.removeFirst()
            rev++
        }

        override val length: Int
            @Synchronized get() = buffer.size

        override val revision: Int
            get() = rev

        override fun entries(): List<DebugLogEntry> =
            synchronized(buffer) { buffer.toList() }
    }
}
