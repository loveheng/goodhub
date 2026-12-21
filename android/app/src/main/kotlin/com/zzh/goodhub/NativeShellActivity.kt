package com.zzh.goodhub

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.zzh.goodhub.ui.chat.ChatRunBridge
import com.zzh.goodhub.chat.ChatRunExecutorFactory
import com.zzh.goodhub.mcpbridge.ByokCloudEngine
import com.zzh.goodhub.mcpbridge.ByokProtocol
import com.zzh.goodhub.mcpbridge.ByokStoreBridge
import com.zzh.goodhub.mcpbridge.ModelRegistry
import com.zzh.goodhub.mcpbridge.SecureKeyValue
import com.zzh.goodhub.ui.chat.ChatPage
import com.zzh.goodhub.ui.chat.ChatUtilityPage
import com.zzh.goodhub.ui.chat.ChatPageUiSource
import com.zzh.goodhub.ui.chat.ChatStatusController
import com.zzh.goodhub.ui.chat.ConversationMetaUi
import com.zzh.goodhub.ui.shell.GoodhubShell
import com.zzh.goodhub.ui.theme.AppTheme
import com.zzh.goodhub.ui.theme.AppThemeController
import com.zzh.goodhub.ui.theme.GoodhubTheme
import com.zzh.goodhub.ui.theme.readAppThemePref

/**
 * 装配壳宿主（native-migration 装配壳批次 + P5｜3 混合推理接线）：Compose 侧
 * 页面栈 + 抽屉四入口 + 聊天主路径装配。
 *
 * 唯一宿主、LAUNCHER 启动位（P5｜6 双轨切流后 Flutter 宿主 MainActivity 已退役）；
 * 聊天页经 [ChatRunBridge] 接云路直连执行器（BYOK profile 在场即云路，缺席
 * 走页面内降级提示——禁静默）。
 * 主题 = AppTheme 偏好单源（与设置段族同键）。
 * 宿主形态 = ComposeView 直挂（无 activity-compose 依赖，compose-ui 自带 setContent）。
 */
class NativeShellActivity : ComponentActivity() {

    /** 端侧 prefs（onCreate 建；onStart 消费 pendingLoad 暂存标记也读此面）。 */
    private lateinit var onDevicePrefs: android.content.SharedPreferences

    /** 端侧模型导入流（2026-12-17 修「文件太大」）：选择器 launcher + pending deferred。 */
    private var onDeviceImportDeferred: kotlinx.coroutines.CompletableDeferred<List<android.net.Uri>>? = null
    private lateinit var onDeviceImportLauncher: ActivityResultLauncher<android.content.Intent>

    /** pendingLoad 预热消费钩子（buildChatSource 装配 deviceFace 后注入；null = 端侧未挂载）。 */
    @Volatile
    private var pendingLoadWarmup: (() -> Unit)? = null
    /** 端侧引擎面 holder（批三：AiCompleteService.configure 装配早于 buildChatSource
     *  构建——经此 holder 供给式桥接 onDevice 腿；null = 端侧未挂载=UNAVAILABLE）。 */
    private var deviceFaceRef: com.zzh.goodhub.mcpbridge.EngineDeviceFace? = null
    /** Deferred 消费执行器挂位（批四后续：入池任务 claim→执行→交付）。 */
    private var supplyPoolRef: goodhub.core.ai.SupplyTaskPool? = null
    private var deferredExecutor: com.zzh.goodhub.mcpbridge.AiDeferredTaskExecutor? = null
    /** Skill 注册表常驻实例（批六：RemoteServerRuntime CoW 注册与 cloudDirect
     *  composeSystemPrompt 同源——双实例即注册/激活分裂）。 */
    private val skillRegistryRef = goodhub.core.tool.SkillRegistry()
    /** 资源库常驻实例（批七：设置页资源中心与 cloudDirect localResource 层同源
     *  ——双实例即 entries 状态分歧）。 */
    private val resourceStoreRef: com.zzh.goodhub.mcpbridge.ResourceStoreBridge by lazy {
        com.zzh.goodhub.mcpbridge.ResourceStoreBridge(dir = java.io.File(filesDir, "sandbox-resources"))
    }

    /** Deferred 排空触发（黄金窗口消费：后台线程——generateStream 阻塞数秒）。 */
    private fun drainDeferredTasks() {
        val executor = deferredExecutor ?: return
        Thread { executor.drain() }.apply { isDaemon = true }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 全屏纪律：targetSdk 36 下系统栏强制 e2e 语义，但缺省窗口仍被夹在系统栏
        // 之间（decor frame 顶部 141px/底部 84px），而 Compose 侧 TopAppBar/Scaffold
        // 还会再各自加一次 statusBars/navigationBars padding——上下双份留白。
        // 显式 enableEdgeToEdge 让窗口铺满全屏，insets 只由 Compose 消费一次。
        enableEdgeToEdge()
        val saved = readAppThemePref(this)
        // 保真C｜1：主题单源控制器——启动 init（缺省 dark 对齐原版）+ 运行时 observe
        // （设置段切换即时生效，免重启）。
        AppThemeController.init(saved ?: AppTheme.dark)
        // L2 确认卡控制器（架构债 #29 补线）：页面层挂载渲染 + AppGateDelegate 前台路。
        val consentController = com.zzh.goodhub.ui.chat.GatewayConsentController()
        // 调试事实源（debug-bridge 全端口适配批）：L2 确认卡在挂 → /overlay/consent 浮层节点。
        com.zzh.goodhub.debug.DebugFacts.consentShowing = { consentController.pending != null }
        // dogfood 渠道闸（批九：BuildConfig.DOGFOOD 装配注入——实验特性白名单挂位）。
        com.zzh.goodhub.debug.DebugFacts.dogfood = BuildConfig.DOGFOOD
        // 任务账本存储（保真B｜1c 账本件）：Run 工具执行记账 + 账本页真数据源（双消费）。
        val taskLedger = com.zzh.goodhub.mcpbridge.TaskLedgerStore(
            java.io.File(filesDir, "task-ledger.jsonl"),
        )
        // 端侧 prefs（引擎客户端接线批：驻留策略 Bundle 管线 + 模型选择键域）。
        onDevicePrefs = getSharedPreferences("goodhub_ondevice", Context.MODE_PRIVATE)
        val modelsRoot = java.io.File(filesDir, "models")
        // 端侧模型导入流（2026-12-17 修「导入端侧模型提示文件太大」）：此前导入
        // 执行面未接线（onDeviceModelImport 注入位空置），模型文件误走「文件资源」
        // 8MB 文本资源桥必撞 too_large。现接 OpenMultipleDocuments 选择器 →
        // imports cache 拷贝 → OnDeviceAssetsUiSourceBridge 执行面（models 目录
        // 无大小上限，模型天然 GB 级）→ selectModel + 准入探针。
        onDeviceImportLauncher = registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val uris = mutableListOf<android.net.Uri>()
            result.data?.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
            }
            result.data?.data?.let { uris.add(it) }
            onDeviceImportDeferred?.complete(uris)
        }
        System.out.println("[qa-debug] onDeviceModelImport assigned")
        com.zzh.goodhub.ui.sections.onDeviceModelImport = { onFlash, onImported ->
            System.out.println("[qa-debug] import flow invoked")
            onDeviceImportDeferred = kotlinx.coroutines.CompletableDeferred()
            val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            onDeviceImportLauncher.launch(intent)
            lifecycleScope.launch {
                val uris = onDeviceImportDeferred?.await() ?: emptyList()
                val paths = uris.mapNotNull { uri ->
                    runCatching {
                        val dir = java.io.File(cacheDir, "imports").apply { mkdirs() }
                        val name = (uri.lastPathSegment ?: "import-${System.currentTimeMillis()}")
                            .takeLast(80)
                            .replace(Regex("[\\\\/:*?\"<>|\\s]"), "_")
                        val f = java.io.File(dir, "${System.currentTimeMillis()}-$name")
                        contentResolver.openInputStream(uri)?.use { input ->
                            f.outputStream().use { input.copyTo(it) }
                        } ?: return@mapNotNull null
                        f.absolutePath
                    }.getOrNull()
                }
                if (paths.isEmpty()) {
                    onFlash("文件读取失败，请重试")
                    return@launch
                }
                // GGUF 关闸（decisions.md ADR 2026-11-01）：GGUF 通路未放开，显式拒绝。
                if (com.zzh.goodhub.ui.chat.OnDeviceModelImport.GGUF_GATE_DISABLED &&
                    paths.any { com.zzh.goodhub.ui.chat.OnDeviceModelImport.isGguf(it) }
                ) {
                    onFlash("GGUF 导入通路尚未放开（暂只支持 QAIRT 包），请改用 QAIRT 压缩包导入")
                    return@launch
                }
                val assets = com.zzh.goodhub.ui.pages.OnDeviceAssetsUiSourceBridge(
                    modelsRoot = modelsRoot,
                    writeSelected = { dir ->
                        onDevicePrefs.edit()
                            .putString(com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, dir)
                            .apply()
                    },
                )
                val displayName = com.zzh.goodhub.ui.chat.OnDeviceModelImport
                    .suggestedName(paths.first())
                val dirName = com.zzh.goodhub.ui.chat.OnDeviceModelImport
                    .uniqueDirName(displayName, ModelRegistry.scan(modelsRoot).map { it.dirName }.toSet())
                val target = com.zzh.goodhub.ui.chat.ImportTargetUi(dirName, displayName)
                val imported = if (com.zzh.goodhub.ui.chat.OnDeviceModelImport.isArchive(paths)) {
                    assets.importFromArchive(paths.first(), target) { p ->
                        onFlash(com.zzh.goodhub.ui.chat.OnDeviceModelImport.progressText(p))
                    }
                } else {
                    assets.importFromPickedFiles(paths, target) { p ->
                        onFlash(com.zzh.goodhub.ui.chat.OnDeviceModelImport.progressText(p))
                    }
                }
                if (imported != null) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        assets.selectModel(imported)
                    }
                    assets.probeAdmission(imported)
                    onImported()
                    onFlash("端侧模型导入完成：$displayName")
                } else {
                    onFlash("端侧模型导入失败，请重试")
                }
            }
        }
        // 引擎客户端绑定 owner（旧 Flutter 桥 EngineServiceBridge 的纯 Kotlin 对位）：
        // 驻留策略读取注入位 → initEngine Bundle（KEY_RESIDENCY_STRATEGY 单源）。
        com.zzh.goodhub.engine.EngineClient.residencyStrategyReader = {
            onDevicePrefs.getString("ondevice.residency", null)
        }
        com.zzh.goodhub.engine.EngineClient.isForegroundProbe = {
            (application as GoodhubApplication).resumedActivity != null
        }
        com.zzh.goodhub.engine.EngineClient.bind(applicationContext)
        // 调试事实源（debug-bridge 全端口适配批）：端侧驻留票据探测（conditionsProvider 口径）。
        com.zzh.goodhub.debug.DebugFacts.engineResident = {
            com.zzh.goodhub.engine.EngineClient.engineControl?.checkSession() != null
        }
        // 本地插件运行时（插件挂载批）：发现→信任/开关闸门→Binder 挂载池单一 owner；
        // 聊天 Run / PC 网关经 snapshot() 只读快照消费，禁就地构造连接池。
        // 私有单槽门控（私有≠免隔离）：插件全部 privateServerIds，须 use_server 占槽。
        val pluginPrefs = object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
            private val sp = getSharedPreferences("goodhub_plugins", Context.MODE_PRIVATE)
            override fun getString(key: String): String? = sp.getString(key, null)
            override fun putString(key: String, value: String) {
                sp.edit().putString(key, value).apply()
            }
            override fun remove(key: String) {
                sp.edit().remove(key).apply()
            }
        }
        val pluginScanner = com.zzh.goodhub.mcpbridge.LocalPluginScanner(applicationContext)
        // sampling 反向推理供给（反向 sampling 接线批）：D3 临时会话语义 + per-server
        // 滑动窗口配额（内存态重启清零——D3 防滥用口径，挂载批遗留①收口）。completeCore
        // 统一受理链（ai/complete 原语、per-caller 档案、死亡打断）归 ai-capability-export
        // 移植批——当前 D2 引擎直连路径（Dart 过渡期同构，生产装配禁长期双路径钉住）。
        val samplingQuota = goodhub.core.mcp.SamplingQuota()
        // Deferred 消费执行器挂位（批四后续：SupplyTaskPool 入池任务的实际执行/交付）——
        // 池实例先行构造注入 configure；消费触发 = 冷装载就绪/Run 收尾双挂位。
        val supplyPool = goodhub.core.ai.SupplyTaskPool()
        supplyPoolRef = supplyPool
        // 违规冻结注册表（批五解冻面）：冻结集合与设置页治理面板同键持久化
        // （ai.frozen.callers，重启不清）；冻结/解冻变更即写回。
        val violationRegistry = goodhub.core.ai.AiViolationRegistry(
            onFrozenChanged = { frozen ->
                getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                    .edit().putStringSet("ai.frozen.callers", frozen).apply()
            },
            initialFrozen = com.zzh.goodhub.ui.sections.readFrozenCallers(this).toSet(),
        )
        // ai/complete 统一受理链（ai-capability-export 移植批）：sampling/ai 共享
        // 云腿（byokEngineFace 动态读面单源）+ K22 配额 + ai/cancel/抢占/死亡在途表；
        // 端侧腿经 AiOnDeviceLegAdapter 供给式桥接（批三：deviceFace 构建晚于
        // configure，经 deviceFaceRef holder 注入）；多帧 _async / 档案违规面挂账。
        goodhub.core.ai.AiCompleteService.configure(
            onDevice = com.zzh.goodhub.mcpbridge.AiOnDeviceLegAdapter { deviceFaceRef },
            taskPool = supplyPool,
            violationRegistry = violationRegistry,
            cloudEngine = object : goodhub.core.mcp.SamplingEngine {
                override val name: String get() = "goodhub-cloud"
                override fun sendText(messages: List<goodhub.core.mcp.ChatMessageData>, maxTokens: Int): List<String> {
                    val face = byokEngineFace()
                        ?: throw goodhub.core.mcp.McpRpcException(
                            goodhub.core.ai.AiWire.FAILURE_RPC_CODE,
                            "宿主云端推理未装配（BYOK 未配置）",
                            com.google.gson.JsonObject().apply {
                                addProperty("status", goodhub.core.ai.AiWire.FAIL_HOST_OFFLINE)
                            },
                        )
                    return com.zzh.goodhub.mcpbridge.CloudSamplingEngineFace(face).sendText(messages, maxTokens)
                }
            },
            quota = goodhub.core.runtime.SupplyQuota(),
        )
        val samplingHandlerOf: (String) -> goodhub.core.mcp.SamplingRequestHandler? = { serverKey ->
            val sampling = byokEngineFace()?.let {
                goodhub.core.mcp.samplingRequestHandler(
                    com.zzh.goodhub.mcpbridge.CloudSamplingEngineFace(it),
                    samplingQuota,
                    serverKey,
                )
            }
            goodhub.core.mcp.SamplingRequestHandler { method, params, emit ->
                val ai = goodhub.core.ai.AiCompleteService.instance.accept(method, params, serverKey, emit)
                when {
                    ai != null -> ai
                    sampling != null -> sampling.handle(method, params, null)
                    else -> throw goodhub.core.mcp.McpRpcException(-32601, "宿主未启用反向请求处理: $method")
                }
            }
        }
        val pluginRuntime = com.zzh.goodhub.mcpbridge.LocalPluginRuntime(
            scanner = pluginScanner,
            trust = com.zzh.goodhub.mcpbridge.PluginTrustStore(pluginPrefs),
            switches = com.zzh.goodhub.mcpbridge.PluginSwitchStore(pluginPrefs),
            clientFactory = com.zzh.goodhub.mcpbridge.LocalPluginClientFactory.binder(
                applicationContext,
                reverseHandlerOf = { info -> samplingHandlerOf(info.serverId) },
                callerDiedOf = { serverId -> goodhub.core.ai.AiCompleteService.instance.callerDied(serverId) },
            ),
            samplingHandlerOf = samplingHandlerOf,
            defaultPrivateIdProvider = {
                getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                    .getString("default.private.server", null)
            },
            faceAudit = { tool, ok, error ->
                System.out.println("[AUDIT] local-plugin tool=$tool ok=$ok${error?.let { " err=$it" } ?: ""}")
            },
            notifier = { msg, danger ->
                if (danger) System.err.println("[DEGRADE] plugin-mount: $msg")
                else System.out.println("[plugin-mount] $msg")
            },
            taskDrainHook = { _, face -> drainPluginAiTasks(face) },
        )
        // 钉选默认私有服务读取（资源中心页同键单源；null = 未钉选走纯公共回退）。
        val localPluginsSource = com.zzh.goodhub.mcpbridge.LocalPluginsSourceBridge(
            scanFace = { pluginScanner.scan() },
            trust = com.zzh.goodhub.mcpbridge.PluginTrustStore(pluginPrefs),
            switches = com.zzh.goodhub.mcpbridge.PluginSwitchStore(pluginPrefs),
            onWrite = { pluginRuntime.refresh() },
        )
        // 启动挂载走后台线程（binder 冷启动 + 协商阻塞语义，禁占主线程）；
        // 挂载完变更时钟递增驱动 UI 重扫 + 装配消费换代。
        Thread {
            runCatching { pluginRuntime.remountAll() }
                .onFailure { System.err.println("[DEGRADE] plugin initial mount: $it") }
        }.start()
        pluginRuntime.registerPackageWatcher(applicationContext)
        // 远程端点运行时（接线③）：mcp_servers.json 目录 + 常驻池同构形态——
        // 钉选同键单源（default.private.server，与本地插件段共用）。
        val remoteStore = com.zzh.goodhub.mcpbridge.ServerEndpointStoreBridge(
            file = java.io.File(filesDir, "mcp_servers.json"),
            secure = secureMirror(),
        )
        val remoteRuntime = com.zzh.goodhub.mcpbridge.RemoteServerRuntime(
            store = remoteStore,
            skillRegistry = skillRegistryRef,
            clientFactory = { endpoint, apiKey ->
                goodhub.core.mcp.McpClientCore(
                    com.zzh.goodhub.mcpbridge.HttpTransportMirror(endpoint, apiKey),
                )
            },
            defaultPrivateIdProvider = {
                getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                    .getString("default.private.server", null)
            },
            faceAudit = { tool, ok, error ->
                System.out.println("[AUDIT] remote-server tool=$tool ok=$ok${error?.let { " err=$it" } ?: ""}")
            },
            samplingHandlerOf = samplingHandlerOf,
            notifier = { msg, danger ->
                if (danger) System.err.println("[DEGRADE] remote-mount: $msg")
                else System.out.println("[remote-mount] $msg")
            },
        )
        val nodesSource = com.zzh.goodhub.mcpbridge.NodesSourceBridge(
            store = remoteStore,
            runtime = remoteRuntime,
            prober = com.zzh.goodhub.mcpbridge.NodesSourceBridge.prober(),
        )
        Thread {
            runCatching { remoteRuntime.refresh() }
                .onFailure { System.err.println("[DEGRADE] remote initial mount: $it") }
        }.start()
        // BYOK profile 迁移批已随默认配置退役（2026-12-17 用户拍板去掉默认配置）：
        // 云端模型一律走设置页用户自建 BYOK profile，无 env 播种、无 env-default 回退。
        val chatSource = buildChatSource(consentController, taskLedger, modelsRoot, pluginRuntime, remoteRuntime)
        val taskLedgerAdapter = com.zzh.goodhub.ui.pages.TaskLedgerUiSourceBridge(taskLedger)
        // PC 网关服务面（网关D）：Guarded 链复用（PC 路恒全屏呼叫——foreground=false），
        // 出站 PiiFence 遮蔽 + ops.log 审计（server=pc-gateway，沙盒记忆同目录）。
        val gatewayMemoryStore = com.zzh.goodhub.mcpbridge.MemoryStoreBridge(
            dir = java.io.File(filesDir, "sandbox-memory"),
        )
        val gatewayGate = com.zzh.goodhub.chat.AppGateDelegate(
            context = applicationContext,
            controller = null,
            foreground = { false },
        )
        // 网关会话豁免集（网关会话批）：owner = 网关装配面，跨请求共享「记住该工具」；
        // GatewayServer stop 即清（C7 会话终 = 豁免终）。
        val gatewaySessionGrants = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        // ②③ 会话批：会话级绑定/豁免读取位（声明为局部函数——构造后赋值；
        // 请求期才执行，彼时 gatewayServer 已就绪）。
        var gatewaySessionBinding: (String) -> String? = { _ -> null }
        var gatewaySessionGrantsFor: (String) -> MutableSet<String> = { _ -> java.util.concurrent.ConcurrentHashMap.newKeySet() }
        val gatewayServer = com.zzh.goodhub.mcpbridge.GatewayServer(
            executor = com.zzh.goodhub.chat.ChatRunExecutorFactory.buildGuardedChain(
                gateDelegate = gatewayGate,
                memoryStore = gatewayMemoryStore,
                onNotice = null,
                sharedSessionGrants = gatewaySessionGrants,
            ),
            audit = { tool, ok, error -> gatewayMemoryStore.audit("pc-gateway", tool, ok, error) },
            sharedSessionGrants = gatewaySessionGrants,
            // initialize 握手 serverInfo（② conformance 适配批）：BuildConfig 真版本
            // （与 debug 桥 state 快照同源）——标准 MCP 客户端首帧即读宿主身份。
            serverInfo = mapOf("name" to "goodhub", "version" to BuildConfig.VERSION_NAME),
            // 插件挂载批 + 接线③：每请求消费合并快照（本地插件 + 远程端点，换代即生效）。
            executorProvider = {
                com.zzh.goodhub.chat.ChatRunExecutorFactory.buildGuardedChain(
                    gateDelegate = gatewayGate,
                    memoryStore = gatewayMemoryStore,
                    onNotice = null,
                    pluginSnapshot = com.zzh.goodhub.mcpbridge.RemoteServerRuntime.merge(
                        pluginRuntime.snapshot(),
                        remoteRuntime.snapshot(),
                    ),
                    sharedSessionGrants = gatewaySessionGrants,
                )
            },
            toolsProvider = {
                com.zzh.goodhub.chat.ChatRunExecutorFactory.gatewayToolSchemas(
                    com.zzh.goodhub.mcpbridge.RemoteServerRuntime.merge(
                        pluginRuntime.snapshot(),
                        remoteRuntime.snapshot(),
                    ),
                )
            },
            // ②③ 会话批：会话在场走会话级执行器——连接级私有绑定随会话持久
            // （use_server 占槽写回后，后续 tools/list 与 tools/call 同会话生效；
            // 未带会话头的既有单帧客户端回落上方无会话语义路径，零破坏）。
            sessionExecutorProvider = { sid ->
                val snap = com.zzh.goodhub.mcpbridge.RemoteServerRuntime.merge(
                    pluginRuntime.snapshot(),
                    remoteRuntime.snapshot(),
                )
                com.zzh.goodhub.chat.ChatRunExecutorFactory.buildGuardedChain(
                    gateDelegate = gatewayGate,
                    memoryStore = gatewayMemoryStore,
                    onNotice = null,
                    pluginSnapshot = snap,
                    // 会话绑定三态：未占槽（null）→ 纯公共面（不回退宿主钉选——
                    // 与 Dart 版「连接级绑定不改宿主槽位」同语义）；
                    // 显式清空（""）→ 纯公共；占槽（id）→ 该私有域进面。
                    sessionBound = gatewaySessionBinding(sid),
                    sharedSessionGrants = gatewaySessionGrantsFor(sid),
                )
            },
            sessionToolsProvider = { sid ->
                val snap = com.zzh.goodhub.mcpbridge.RemoteServerRuntime.merge(
                    pluginRuntime.snapshot(),
                    remoteRuntime.snapshot(),
                )
                com.zzh.goodhub.chat.ChatRunExecutorFactory.gatewayToolSchemas(
                    snap,
                    gatewaySessionBinding(sid),
                )
            },
        )
        // ②③ 会话批：会话级绑定/豁免读取位绑定真身（构造后赋值——请求期才
        // 执行，彼时 gatewayServer 已就绪；占位默认值仅防初始化窗口误调）。
        gatewaySessionBinding = { sid -> gatewayServer.sessionBinding(sid) }
        gatewaySessionGrantsFor = { sid -> gatewayServer.sessionGrantsFor(sid) }
        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                GoodhubTheme(AppThemeController.current) {
                    GoodhubShell(
                        chatSource = chatSource,
                        consentController = consentController,
                        // 记忆板真数据源（保真B｜1）：复用聊天执行链同款 MemoryStoreBridge。
                        memorySource = com.zzh.goodhub.ui.pages.MemoryStoreUiSourceBridge(
                            com.zzh.goodhub.mcpbridge.MemoryStoreBridge(
                                dir = java.io.File(filesDir, "sandbox-memory"),
                            ),
                        ),
                        // 资源中心真数据源（保真B｜1b）：FileProvider exports 副本面共享。
                        resourceSource = com.zzh.goodhub.ui.pages.ResourceStoreUiSourceBridge(
                            resourceStoreRef,
                            cacheDir = java.io.File(filesDir, "exports"),
                        ),
                        // 更新页真数据源（保真B｜1c）：UpdateBridge 面 + PackageManager 版本读。
                        // 缺省源 = BuildConfig.UPDATE_SOURCE_URL（dart-define 的 Gradle 等价，
                        // 发布链 release-r2 注入；.env 键可覆写）。
                        updateSource = com.zzh.goodhub.ui.pages.UpdateServiceUiSourceBridge(
                            this@NativeShellActivity,
                            defaultSourceUrl = BuildConfig.UPDATE_SOURCE_URL,
                            prefs = object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
                                private val sp =
                                    getSharedPreferences("goodhub_updates", Context.MODE_PRIVATE)
                                override fun getString(key: String): String? = sp.getString(key, null)
                                override fun putString(key: String, value: String) {
                                    sp.edit().putString(key, value).apply()
                                }
                                override fun remove(key: String) {
                                    sp.edit().remove(key).apply()
                                }
                            },
                        ),
                        // 任务账本真数据源（保真B｜1c 账本件）：复用聊天记账同款 store。
                        ledgerSource = taskLedgerAdapter,
                        // 设置段真数据源（保真B｜1c 余项）：Cow 覆写库 + 全局 Prompt 库。
                        cowSource = com.zzh.goodhub.ui.pages.CowOverridesUiSourceBridge(
                            com.zzh.goodhub.mcpbridge.CowOverridesStore(
                                java.io.File(filesDir, "cow-overrides.json"),
                            ),
                        ),
                        userPromptsSource = com.zzh.goodhub.ui.pages.UserPromptsUiSourceBridge(
                            com.zzh.goodhub.mcpbridge.UserPromptsStore(
                                java.io.File(filesDir, "user-prompts.json"),
                            ),
                        ),
                        // 端侧配置真数据源（引擎接线批）：双安装器真面 + 驻留/门控 prefs
                        // + 切档重放钩子（initEngine Bundle 管线即时生效）。
                        onDeviceConfigSource = com.zzh.goodhub.mcpbridge.OnDeviceConfigUiSourceBridge(
                            this@NativeShellActivity,
                            prefs = object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
                                override fun getString(key: String): String? =
                                    onDevicePrefs.getString(key, null)
                                override fun putString(key: String, value: String) {
                                    onDevicePrefs.edit().putString(key, value).apply()
                                }
                                override fun remove(key: String) {
                                    onDevicePrefs.edit().remove(key).apply()
                                }
                            },
                            onResidencyChanged = {
                                com.zzh.goodhub.engine.EngineClient.replayInitEngine()
                            },
                        ),
                        // PC 网关段控制源（网关D）：服务面 + FGS 保活 + 恒全屏呼叫链。
                        gatewayControlSource = com.zzh.goodhub.mcpbridge.GatewayControlSourceBridge(
                            context = this@NativeShellActivity,
                            server = gatewayServer,
                            startServer = { port, token ->
                                com.zzh.goodhub.debug.DebugFacts.gatewayRunning = true
                                gatewayServer.start(port, token)
                            },
                            stopServer = {
                                com.zzh.goodhub.debug.DebugFacts.gatewayRunning = false
                                gatewayServer.stop()
                            },
                            isServerRunning = { gatewayServer.running },
                        ),
                        // 资源中心「端侧模型」段真数据源（余项接线批）：磁盘注册表
                        // + 选择/历史策略 prefs + :engine 运行实况票据。
                        onDeviceModelsSource = com.zzh.goodhub.ui.pages.OnDeviceModelUiSourceBridge(
                            modelsRoot = modelsRoot,
                            prefs = object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
                                override fun getString(key: String): String? =
                                    onDevicePrefs.getString(key, null)
                                override fun putString(key: String, value: String) {
                                    onDevicePrefs.edit().putString(key, value).apply()
                                }
                                override fun remove(key: String) {
                                    onDevicePrefs.edit().remove(key).apply()
                                }
                            },
                            ticketOf = {
                                com.zzh.goodhub.engine.EngineClient.engineControl?.checkSession()?.let { t ->
                                    com.zzh.goodhub.ui.sections.SessionTicketUi(
                                        modelId = t.modelId,
                                        runtimeDetail = t.runtimeDetail,
                                        statusName = t.status.name,
                                    )
                                }
                            },
                        ),
                        // 本地插件段真数据源（插件接线批）：发现 + 信任治理 + 挂载开关。
                        localPluginsSource = localPluginsSource,
                        // 本地插件卡工具区数据源（节点卡 tools 源注入批）：快照 faces 缓存投影。
                        pluginToolsSource = com.zzh.goodhub.mcpbridge.PluginToolsUiSourceBridge(pluginRuntime),
                        // 本地插件变更时钟（挂载批）：挂载/摘除/治理写递增 → UI 重扫热刷新。
                        localPluginsChanges = pluginRuntime.changesFlow,
                        // 节点段真数据源（接线③）：远程端点目录 + 探活 + 开关挂载。
                        nodesSource = nodesSource,
                        // 聊天页绑定上下文热刷新时钟（会话接线批）：同源消费。
                        chatPluginChanges = pluginRuntime.changesFlow,
                        // 云端引擎段真数据源（会话接线批②）：BYOK 段读写 + 密钥安全存储。
                        // 历史策略 prefs 域 = onDevicePrefs（收敛批：llm.history_policy.model.*
                        // 键域端侧/云端共用一文件——与端侧段桥和运行面消费同源）。
                        byokSource = com.zzh.goodhub.ui.pages.ByokUiSourceBridge(
                            buildByokStore(),
                            prefsReader = { key -> onDevicePrefs.getString(key, null) },
                            prefsWriter = { key, value ->
                                onDevicePrefs.edit().putString(key, value).apply()
                            },
                        ),
                        onFlash = { msg ->
                            // 跨页瞬态提示承载（验收缺口修补：原空实现吞降级提示）。
                            android.widget.Toast.makeText(
                                this@NativeShellActivity,
                                msg,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
            }
        }
        setContentView(composeView)
    }

    /** 前台进入预热消费（余项接线批：场景 B 暂存标记 TTL 内即触发端侧装载）。 */
    override fun onStart() {
        super.onStart()
        consumePendingLoadWarmup()
    }

    /**
     * pendingLoad 预热消费（Dart OnDevicePendingLoad 语义镜像 + 预热扩展）：
     * 暂存标记未过 TTL → 清标记 + 通告「正在为您启动端侧加速」+ 后台冷装载
     * （enable 幂等，已驻留零重载；不抢前台请求——用户发起轮走正常装载协调）。
     */
    private fun consumePendingLoadWarmup() {
        if (!::onDevicePrefs.isInitialized) return
        val key = com.zzh.goodhub.mcpbridge.DeviceLoadCoordinator.PENDING_LOAD_KEY
        val at = onDevicePrefs.getString(key, null)?.toLongOrNull()
        val now = System.currentTimeMillis()
        if (at == null) return
        if (!com.zzh.goodhub.mcpbridge.DeviceLoadCoordinator.isPendingLoadFresh(at, now)) {
            // 过期顺带清标记（Dart remaining() 过期清理同语义）。
            onDevicePrefs.edit().remove(key).apply()
            return
        }
        onDevicePrefs.edit().remove(key).apply()
        val warm = pendingLoadWarmup ?: return
        android.widget.Toast.makeText(
            this, "已检测到后台任务，正在为您启动端侧加速…", android.widget.Toast.LENGTH_SHORT,
        ).show()
        Thread {
            try {
                warm()
            } catch (e: Exception) {
                System.err.println("[DEGRADE] pendingLoad warmup: $e")
            }
        }.start()
    }

    /**
     * 聊天源生产装配（P5｜3 云路直连 + 引擎客户端接线批混合路由）：引擎面 =
     * HybridEngineFace（探针→判定→冷装载→云腿/端腿分派）；BYOK profile 缺席且
     * .env 缺省缺 → null（页面降级提示，禁静默）。
     */
    /** 远程端点令牌安全存储镜像（接线③：F1.12 密钥纪律——明文走安全面，JSON 只存 hasKey）。 */
    private fun secureMirror(): com.zzh.goodhub.mcpbridge.SecureKeyValue =
        object : com.zzh.goodhub.mcpbridge.SecureKeyValue {
            private val sp =
                getSharedPreferences("goodhub_secure", Context.MODE_PRIVATE)
            override fun read(key: String): String? = sp.getString(key, null)
            override fun write(key: String, value: String) {
                sp.edit().putString(key, value).apply()
            }
            override fun delete(key: String) {
                sp.edit().remove(key).apply()
            }
        }

    /**
     * 云路动态引擎面构造单源（反向 sampling 接线批提取，消第二副本）：每次 send
     * 读 preferred profile 动态构造 BYOK 引擎（保真A｜2 语义随迁）；BYOK profile
     * 缺席 → null（消费方降级，禁静默）。
     */
    /**
     * M1 认领消费排空（ai-app-split §3 Notify-then-Pull 的 Pull 面）：循环
     * claim_ai_task → 按任务动作路由推理（llm_tags = 云端单发）→ apply_ai_result
     * 回写，直到 idle/出错。云端未装配或动作不支持时按契约 apply note
     * （failed 收尾），禁任务留 processing 僵尸。apply 失败即退出本轮（下轮
     * 周期再试），防同任务死循环。
     */
    private fun drainPluginAiTasks(face: com.zzh.goodhub.mcpbridge.LocalPluginFace) {
        while (true) {
            val claimed = runCatching {
                face.execute(goodhub.core.tool.AssembledToolCall("m1", "claim_ai_task", "{}"))
            }.getOrElse { return }
            if (claimed.isError) return
            val payload = runCatching {
                com.google.gson.JsonParser.parseString(claimed.content).asJsonObject
            }.getOrNull() ?: return
            val status = payload.get("status")?.takeIf { it.isJsonPrimitive }?.asString ?: return
            if (status != "claimed") return // idle / not_found = 排空完成
            val taskId = payload.get("task_id")?.asString ?: return
            val itemId = payload.get("item_id")?.asString ?: return
            val taskAction = payload.get("task_action")?.asString ?: return
            val text = payload.get("text")?.asString ?: ""
            // 动作类型归一（"template_apply:<id>" 类带后缀动作取冒号前主类型）
            when (val actionKind = taskAction.substringBefore(":")) {
                "llm_tags" -> {
                    val engine = byokEngineFace()
                    val tags: List<String>? = engine?.let { cloud ->
                        runCatching {
                            val texts = com.zzh.goodhub.mcpbridge.CloudSamplingEngineFace(cloud).sendText(
                                listOf(
                                    goodhub.core.mcp.SystemChatMessage("你是标签提取器。输出严格为 JSON 字符串数组。"),
                                    goodhub.core.mcp.UserChatMessage(
                                        "从以下条目内容提取 3~5 个贴合内容的中文短语标签，只返回一个 JSON 字符串数组，不要输出其他文字。\n\n正文：\n$text",
                                    ),
                                ),
                                maxTokens = 256,
                            )
                            val raw = texts.joinToString("")
                                .trim()
                                .removePrefix("```json").removePrefix("```")
                                .removeSuffix("```").trim()
                            com.google.gson.JsonParser.parseString(raw).asJsonArray.map { it.asString }
                        }.getOrNull()
                    }
                    if (tags.isNullOrEmpty()) {
                        applyM1Result(face, taskId, itemId, note = "宿主云端推理未产出标签（云端未装配或解析失败）")
                    } else {
                        applyM1Result(face, taskId, itemId, tags = tags)
                    }
                }
                "template_apply" -> {
                    // 模板任务（ai-template.md §6）：claim 显式回 template_id + 正文 text；
                    // 宿主 resources/read 取派生 skill → 云端按 skill 处理正文 → 回写模板三列
                    //（apply_ai_result 契约：只写 template_id/template_output/template_output_anchor，原文不动）。
                    val templateId = payload.get("template_id")?.takeIf { it.isJsonPrimitive }?.asString
                    val engine = byokEngineFace()
                    val output: String? = if (templateId.isNullOrBlank()) null else engine?.let { cloud ->
                        runCatching {
                            val skill = face.readResource("goodshare://templates/$templateId")
                            if (skill.isBlank()) return@runCatching null
                            val texts = com.zzh.goodhub.mcpbridge.CloudSamplingEngineFace(cloud).sendText(
                                listOf(
                                    goodhub.core.mcp.SystemChatMessage(
                                        "你是内容生产助手。严格按照给定模板的要求处理内容，直接输出处理结果正文，" +
                                            "不要输出解释、前言或代码块包裹。\n\n模板要求：\n$skill",
                                    ),
                                    goodhub.core.mcp.UserChatMessage(text),
                                ),
                                maxTokens = 2048,
                            )
                            texts.joinToString("")
                                .trim()
                                .removePrefix("```markdown").removePrefix("```")
                                .removeSuffix("```").trim()
                                .ifBlank { null }
                        }.getOrNull()
                    }
                    if (output.isNullOrBlank()) {
                        applyM1Result(face, taskId, itemId, note = "宿主云端推理未产出模板结果（云端未装配/模板读取失败/解析失败）")
                    } else {
                        applyM1Result(face, taskId, itemId, templateOutput = output, templateId = templateId)
                    }
                }
                else -> applyM1Result(face, taskId, itemId, note = "宿主暂不支持任务动作: $taskAction")
            }
        }
    }

    /** M1 apply 回写（ai-app-split §3.4：summary_md / tags / template_output / note 至少一项）。 */
    private fun applyM1Result(
        face: com.zzh.goodhub.mcpbridge.LocalPluginFace,
        taskId: String,
        itemId: String,
        tags: List<String>? = null,
        note: String? = null,
        templateOutput: String? = null,
        templateId: String? = null,
    ) {
        val argsJson = com.google.gson.JsonObject().apply {
            addProperty("task_id", taskId)
            addProperty("id", itemId)
            if (!tags.isNullOrEmpty()) {
                add("tags", com.google.gson.JsonArray().apply { tags.forEach { add(it) } })
            }
            if (!templateOutput.isNullOrBlank()) addProperty("template_output", templateOutput)
            if (!templateId.isNullOrBlank()) addProperty("template_id", templateId)
            if (!note.isNullOrBlank()) addProperty("note", note)
        }.toString()
        val r = face.execute(goodhub.core.tool.AssembledToolCall("m1", "apply_ai_result", argsJson))
        if (r.isError) {
            System.err.println("[DEGRADE] m1 apply_ai_result failed: ${r.content.take(200)}")
            throw IllegalStateException("apply_ai_result 回写失败") // 中断本轮排空，防同任务死循环
        }
    }

    private fun byokEngineFace(): com.zzh.goodhub.mcpbridge.CloudLlmEngineFace? {
        val byok = buildByokStore()
        val profiles = byok.load()
        val preferredId = byok.preferredProfileId() ?: profiles.firstOrNull()?.id
        val profile = profiles.firstOrNull { it.id == preferredId } ?: return null
        val key = byok.apiKey(profile.id)
        if (key.isNullOrEmpty()) return null
        val cloudProfile = ByokStoreBridge.ByokProfile(
            id = profile.id, name = profile.name, protocol = profile.protocol,
            baseUrl = profile.baseUrl, model = profile.model,
        )
        return object : com.zzh.goodhub.mcpbridge.CloudLlmEngineFace {
            private fun current(): ByokCloudEngine {
                val preferredId = byok.preferredProfileId()
                val p = profiles.firstOrNull { it.id == preferredId } ?: cloudProfile
                return ByokCloudEngine(p, byok.apiKey(p.id) ?: key)
            }
            override val name: String get() = current().name
            override fun send(
                request: goodhub.core.cloud.CloudChatRequest,
                onActivity: (() -> Unit)?,
            ): Sequence<goodhub.core.cloud.CloudStreamEvent> =
                current().send(request, onActivity)
        }
    }

    /** BYOK 配置仓构造单源（会话接线批②：聊天链与资源中心段共用同 prefs/secure 文件）。 */
    private fun buildByokStore(): ByokStoreBridge {
        val prefs = object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
            private val sp = getSharedPreferences("goodhub_byok", Context.MODE_PRIVATE)
            override fun getString(key: String): String? = sp.getString(key, null)
            override fun putString(key: String, value: String) {
                sp.edit().putString(key, value).apply()
            }
            override fun remove(key: String) {
                sp.edit().remove(key).apply()
            }
        }
        val secure = object : SecureKeyValue {
            // 验证档：明文 prefs 承载（AM1 HMAC 口径生产实现接 Keystore，随收口批换装）。
            private val sp = getSharedPreferences("goodhub_byok_secure", Context.MODE_PRIVATE)
            override fun read(key: String): String? = sp.getString(key, null)
            override fun write(key: String, value: String) {
                sp.edit().putString(key, value).apply()
            }
            override fun delete(key: String) {
                sp.edit().remove(key).apply()
            }
        }
        return ByokStoreBridge(prefs, secure)
    }

    private fun buildChatSource(
        consentController: com.zzh.goodhub.ui.chat.GatewayConsentController,
        taskLedger: com.zzh.goodhub.mcpbridge.TaskLedgerStore,
        modelsRoot: java.io.File,
        pluginRuntime: com.zzh.goodhub.mcpbridge.LocalPluginRuntime? = null,
        remoteRuntime: com.zzh.goodhub.mcpbridge.RemoteServerRuntime? = null,
    ): ChatPageUiSource? {
        return try {
            val byok = buildByokStore()
            val profiles = byok.load()
            // Guarded 链装配（架构债 #29 补线）：L2 delegate 双路（前台应用内卡 /
            // 后台全屏醒目呼叫）+ 记忆工具面（update_memory=L2 确认卡消费方）。
            val app = application as GoodhubApplication
            val gateDelegate = com.zzh.goodhub.chat.AppGateDelegate(
                context = applicationContext,
                controller = consentController,
                foreground = { app.resumedActivity != null },
            )
            val memoryStore = com.zzh.goodhub.mcpbridge.MemoryStoreBridge(
                dir = java.io.File(filesDir, "sandbox-memory"),
            )
            // 云路动态装配面（保真A｜2 语义随迁；反向 sampling 批提取为构造单源）：
            // 每次 send 读 preferred profile 动态构造 BYOK 引擎。装配期不再强制
            // profile 在位——缺席延迟到 send 时报错（用户后配 profile 免重启生效，
            // 修复「编排桥未接入（聊天批⑥）」一次性装配快照缺陷 2026-12-17）。
            val cloudFace = object : com.zzh.goodhub.mcpbridge.CloudLlmEngineFace {
                private fun delegate() = byokEngineFace()
                    ?: error("云端引擎缺席（BYOK profile 未配置）")
                override val name: String
                    get() = runCatching { delegate().name }.getOrDefault("云端（未配置）")
                override fun send(
                    request: goodhub.core.cloud.CloudChatRequest,
                    onActivity: (() -> Unit)?,
                ): Sequence<goodhub.core.cloud.CloudStreamEvent> = delegate().send(request, onActivity)
            }
            // 端侧引擎面（引擎客户端接线批）：控制面经 EngineClient（bind 于 onCreate），
            // 模型解析 = 磁盘注册表 + 选择 prefs；事件回调挂/摘 = EngineClient 收口位。
            val deviceFace = com.zzh.goodhub.mcpbridge.EngineDeviceFace(
                controlOf = { com.zzh.goodhub.engine.EngineClient.engineControl },
                readyGate = com.zzh.goodhub.engine.EngineClient.readyGate,
                modelsRoot = modelsRoot,
                modelResolver = {
                    com.zzh.goodhub.mcpbridge.ModelRegistry.readSelection(
                        modelsRoot,
                        onDevicePrefs.getString(
                            com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, null,
                        ),
                    )?.let { m ->
                        com.zzh.goodhub.mcpbridge.RouteProbes.ModelOption(m.dirName, m.contextTokens)
                    }
                },
                registerFinished = { cb ->
                    com.zzh.goodhub.engine.EngineClient.onGenerateFinished = cb
                },
                registerDied = { cb ->
                    com.zzh.goodhub.engine.EngineClient.onEngineDied = cb
                    com.zzh.goodhub.engine.EngineClient.onIpcDeadlock = cb
                    com.zzh.goodhub.engine.EngineClient.onProcessDied = cb
                },
                // 等闸失败重连（2026-12-18 修「TTL 驱逐后端侧 10s 空等切云」）：驱逐
                // noteGone 后 gate 永不自行恢复——未连接走 bind 重连（onServiceConnected
                // → initEngine → noteReady）；已连接走 reviveReady（bind 幂等早退 +
                // initEngine 重放补 noteReady）。
                reconnect = {
                    com.zzh.goodhub.engine.EngineClient.bind(applicationContext)
                    com.zzh.goodhub.engine.EngineClient.reviveReady()
                },
                isForeground = {
                    (application as GoodhubApplication).resumedActivity != null
                },
            )
            // 批三：端侧腿供给式桥接（AiCompleteService.configure 先于本段装配，
            // holder 注入使 onDevice 腿在 deviceFace 就绪后即生效）。
            deviceFaceRef = deviceFace
            // Deferred 消费执行器构造（批四后续）：端侧算力面就绪即排空一次
            // （黄金窗口消费：冷装载完成后池中 queued 任务立即可执行）。
            val deferred = deferredExecutor ?: com.zzh.goodhub.mcpbridge.AiDeferredTaskExecutor(
                pool = supplyPoolRef ?: goodhub.core.ai.SupplyTaskPool(),
                deviceFace = deviceFace,
            ).also { deferredExecutor = it }
            drainDeferredTasks()
            // 混合引擎面（探针→判定→冷装载→云腿/端腿分派；断网探测走系统连接面）。
            val hybridFace = com.zzh.goodhub.mcpbridge.HybridEngineFace(
                controller = goodhub.core.runtime.DegradationController(),
                cloud = cloudFace,
                deviceFace = deviceFace,
                deviceLoad = deviceFace,
                preferOnDevice = {
                    getSharedPreferences(
                        com.zzh.goodhub.ui.chat.NATIVE_PREFS, Context.MODE_PRIVATE,
                    ).getBoolean("routing.preferOnDevice", false)
                },
                readSelectedModel = {
                    com.zzh.goodhub.mcpbridge.ModelRegistry.readSelection(
                        modelsRoot,
                        onDevicePrefs.getString(
                            com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, null,
                        ),
                    )?.let { m ->
                        com.zzh.goodhub.mcpbridge.RouteProbes.ModelOption(m.dirName, m.contextTokens)
                    }
                },
                residentTicketModelId = { deviceFace.residentTicketModelId() },
                isOffline = {
                    // 物理断网探测（异常/不可达 = 离线口径的镜像：RouteProbes 侧
                    // 探测异常视作在线——此处连接面查询失败抛异常亦由其兜底）。
                    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                    val nw = cm.activeNetwork
                    if (nw == null) {
                        true
                    } else {
                        val caps = cm.getNetworkCapabilities(nw)
                        caps == null ||
                            !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    }
                },
                isForeground = {
                    (application as GoodhubApplication).resumedActivity != null
                },
                // 历史策略偏好读取（历史策略收敛批）：端侧腿 buildDevicePrompt 消费——
                // 键域单源 llm.history_policy.model.*（与 OnDeviceModel 段桥同文件同键）。
                historyPrefsReader = { key ->
                    onDevicePrefs.getString(key, null)
                },
                // DispatchProfile 准入画像查表（余项接线批）：选中模型目录
                // .admission.json 读回 + 驱动指纹比对——双坏画像查表即切云。
                profileExcludedProbe = {
                    com.zzh.goodhub.mcpbridge.DispatchProfile.routeBlockedFor(
                        modelsRoot,
                        onDevicePrefs.getString(
                            com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, null,
                        ),
                        android.os.Build.FINGERPRINT,
                    )
                },
                pendingLoadMarker = object :
                    com.zzh.goodhub.mcpbridge.DeviceLoadCoordinator.PendingLoadMarker {
                    override fun mark() {
                        // 场景 B 暂存标记（落盘等前台；onStart 预热消费——余项接线批）。
                        onDevicePrefs.edit()
                            .putString(
                                com.zzh.goodhub.mcpbridge.DeviceLoadCoordinator.PENDING_LOAD_KEY,
                                System.currentTimeMillis().toString(),
                            )
                            .apply()
                    }
                },
            )
            // pendingLoad 预热消费钩子（余项接线批）：onStart 检测到未过期暂存
            // 标记时后台触发冷装载（enable 幂等——已驻留即零重载）。
            pendingLoadWarmup = { deviceFace.enable() }
            // 会话持久化服务门面（保真A｜1）：生产目录 = filesDir（应用支持目录面），
            // 每会话一 JSON + 配额账本；init 列会话 + 恢复配额。构建前置 = executor
            // 会话绑定读取依赖（会话接线批）。
            val sessionService = com.zzh.goodhub.chat.ChatSessionServiceKt(filesDir.absolutePath).apply { init() }
            val executor = ChatRunExecutorFactory.cloudDirect(
                engineFace = hybridFace,
                gateDelegate = gateDelegate,
                memoryStore = memoryStore,
                // $ref 注水面（批七：RefStoreCore 生产实例——spill 落 cache/ref-spill
                // 原子写；资源中心库同源注入 localResource 层）。
                refStore = goodhub.core.ref.RefStoreCore(
                    storage = com.zzh.goodhub.mcpbridge.SpillStorageBridge(
                        java.io.File(filesDir, "ref-spill"),
                    ),
                    cacheDir = filesDir.resolve("ref-spill").absolutePath,
                ),
                resourceStore = resourceStoreRef,
                // abort → cancelActive 链（余项接线批）：用户中止同步打断端侧在途生成。
                onAbort = { deviceFace.cancelActive() },
                // 插件挂载批：每 Run 消费挂载快照（挂载/摘除/开关下次 Run 生效）。
                pluginRuntime = pluginRuntime,
                // 会话绑定三态（会话接线批）：每 Run 读会话 activePrivateServerId
                // 原值——""=显式公共 / id=会话覆盖钉选 / null=钉选回退。
                sessionBinding = { sessionService.session.activePrivateServerId },
                // use_server 占槽写回（2026-11-22 真机缺陷修复）：占槽成功即落
                // 会话绑定——null=all 清空=显式公共 ""。
                onUseServer = { target ->
                    sessionService.session.bindPrivateServer(target ?: "")
                },
                // Skill 注册表（批六接线：activationToolSchema 下发 + composeSystemPrompt
                // 三级组装；来源收敛 = builtin/cow/user——CowSkillSync prompts/list
                // 拉取面留挂账，当前空注册表=可激活清单零渲染痕迹）。
                skillRegistry = skillRegistryRef,
                // 接线③：远程端点快照合并消费（挂载/卸载下次 Run 生效）。
                remoteRuntime = remoteRuntime,
            )
            // 模型面板数据（保真A｜2 云端真清单 + 引擎接线批端侧真清单/选择态）。
            val preferredNow = byok.preferredProfileId()?.let { id -> profiles.firstOrNull { it.id == id } }
            val effectiveProfile = preferredNow
            // 药丸文案语义（保真 UI 债）：原版「自动（云…）」= 云优先自动路由口径。
            val modelSummary = effectiveProfile?.let { "自动（云端 · ${it.model}）" } ?: "自动（云端 · 未配置）"
            val deviceModels = com.zzh.goodhub.mcpbridge.ModelRegistry.scan(modelsRoot)
            val selectedDevice = com.zzh.goodhub.mcpbridge.ModelRegistry.readSelection(
                modelsRoot,
                onDevicePrefs.getString(
                    com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, null,
                ),
            )
            val modelPickerData = com.zzh.goodhub.ui.chat.ModelPickerData(
                preferOnDevice = getSharedPreferences(
                    com.zzh.goodhub.ui.chat.NATIVE_PREFS, Context.MODE_PRIVATE,
                ).getBoolean("routing.preferOnDevice", false),
                deviceModels = deviceModels.map {
                    com.zzh.goodhub.ui.chat.DeviceModelOption(it.dirName, it.displayName)
                },
                selectedDeviceDir = selectedDevice?.dirName,
                cloudEngines = profiles.map {
                    com.zzh.goodhub.ui.chat.CloudEngineOption(it.id, it.name, it.model)
                },
                preferredCloudId = effectiveProfile?.id?.takeIf { id -> profiles.any { p -> p.id == id } },
            )
            // 会话持久化服务门面（保真A｜1）：生产目录 = filesDir（应用支持目录面），
            // 每会话一 JSON + 配额账本；init 列会话 + 恢复配额。
            ChatRunBridge(
                executor = executor,
                sessionService = sessionService,
                taskLedger = taskLedger,
                // 会话绑定投影源（会话接线批）：弹层选项/钉选默认读挂载快照。
                pluginRuntime = pluginRuntime,
                // 接线③：弹层远程端点选项投影源。
                remoteRuntime = remoteRuntime,
                modelSummary = modelSummary,
                modelPickerData = modelPickerData,
                onCloudEngineSelected = { id -> byok.setPreferredProfileId(id) },
                // 端侧模型切换（引擎客户端接线批）：面板选中即落盘选择键（ModelRegistry
                // readSelection 下次路由即用；装载随冷装载协调懒触发）。
                // 2026-12-17 修「选端侧模型后无法使用」：路由来源独立于模型选择
                // （默认自动=云端优先），选中端侧模型后路由仍走云端——端侧永不
                // 生效。选中即同步切「优先端侧」，符合选择即生效预期。
                onDeviceModelSelected = { dir ->
                    onDevicePrefs.edit()
                        .putString(com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, dir)
                        .apply()
                    getSharedPreferences(
                        com.zzh.goodhub.ui.chat.NATIVE_PREFS, Context.MODE_PRIVATE,
                    ).edit().putBoolean("routing.preferOnDevice", true).apply()
                },
                // Run 期前台保活（run 级 FGS）：后台全屏呼叫路前置——无 FGS 时 ROM
                // 管控（cached freezer/Thanox）挂起后台进程，云路 ECONNABORTED。
                runKeepAlive = { active ->
                    // 调试事实源（debug-bridge 全端口适配批）：Run 在挂 → idlingProvider 反相口径。
                    com.zzh.goodhub.debug.DebugFacts.runActive = active
                    if (active) {
                        GatewayForegroundService.start(applicationContext)
                    } else {
                        GatewayForegroundService.stop(applicationContext)
                        // Run 收尾 = 引擎空闲黄金窗口：排空 Deferred 池中任务。
                        drainDeferredTasks()
                    }
                },
            )
        } catch (e: Exception) {
            System.err.println("[DEGRADE] native-shell: 聊天源装配失败走降级: $e")
            null
        }
    }
}
