package com.zzh.goodhub

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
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
 * 与 MainActivity（Flutter 宿主）并行共存、不接管启动位（双轨切流归 P5｜6）；
 * 聊天页经 [ChatRunBridge] 接云路直连执行器（BYOK profile 在场即云路，缺席
 * 走页面内降级提示——禁静默）。
 * 主题 = AppTheme 偏好单源（与设置段族同键）。
 * 宿主形态 = ComposeView 直挂（无 activity-compose 依赖，compose-ui 自带 setContent）。
 */
class NativeShellActivity : ComponentActivity() {

    /** 端侧 prefs（onCreate 建；onStart 消费 pendingLoad 暂存标记也读此面）。 */
    private lateinit var onDevicePrefs: android.content.SharedPreferences

    /** pendingLoad 预热消费钩子（buildChatSource 装配 deviceFace 后注入；null = 端侧未挂载）。 */
    @Volatile
    private var pendingLoadWarmup: (() -> Unit)? = null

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
        // 任务账本存储（保真B｜1c 账本件）：Run 工具执行记账 + 账本页真数据源（双消费）。
        val taskLedger = com.zzh.goodhub.mcpbridge.TaskLedgerStore(
            java.io.File(filesDir, "task-ledger.jsonl"),
        )
        // 端侧 prefs（引擎客户端接线批：驻留策略 Bundle 管线 + 模型选择键域）。
        onDevicePrefs = getSharedPreferences("goodhub_ondevice", Context.MODE_PRIVATE)
        val modelsRoot = java.io.File(filesDir, "models")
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
        val chatSource = buildChatSource(consentController, taskLedger, modelsRoot)
        val taskLedgerAdapter = com.zzh.goodhub.ui.pages.TaskLedgerUiSourceBridge(taskLedger)
        // PC 网关服务面（网关D）：Guarded 链复用（PC 路恒全屏呼叫——foreground=false），
        // 出站 PiiFence 遮蔽 + ops.log 审计（server=pc-gateway，沙盒记忆同目录）。
        val gatewayMemoryStore = com.zzh.goodhub.mcpbridge.MemoryStoreBridge(
            dir = java.io.File(filesDir, "sandbox-memory"),
        )
        val gatewayServer = com.zzh.goodhub.mcpbridge.GatewayServer(
            executor = com.zzh.goodhub.chat.ChatRunExecutorFactory.buildGuardedChain(
                gateDelegate = com.zzh.goodhub.chat.AppGateDelegate(
                    context = applicationContext,
                    controller = null,
                    foreground = { false },
                ),
                memoryStore = gatewayMemoryStore,
                onNotice = null,
            ),
            audit = { tool, ok, error -> gatewayMemoryStore.audit("pc-gateway", tool, ok, error) },
        )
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
                            com.zzh.goodhub.mcpbridge.ResourceStoreBridge(
                                dir = java.io.File(filesDir, "sandbox-resources"),
                            ),
                            cacheDir = java.io.File(filesDir, "exports"),
                        ),
                        // 更新页真数据源（保真B｜1c）：UpdateBridge 面 + PackageManager 版本读。
                        updateSource = com.zzh.goodhub.ui.pages.UpdateServiceUiSourceBridge(
                            this@NativeShellActivity,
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
    private fun buildChatSource(
        consentController: com.zzh.goodhub.ui.chat.GatewayConsentController,
        taskLedger: com.zzh.goodhub.mcpbridge.TaskLedgerStore,
        modelsRoot: java.io.File,
    ): ChatPageUiSource? {
        return try {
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
            val byok = ByokStoreBridge(prefs, secure)
            val profiles = byok.load()
            val preferredId = byok.preferredProfileId() ?: profiles.firstOrNull()?.id
            val profile = profiles.firstOrNull { it.id == preferredId }
            val apiKey = profile?.let { byok.apiKey(it.id) }
            // 云端默认配置（用户拍板：云端用 .env 默认配置）——BYOK profile 缺席时
            // 回退 BuildConfig 注入面（构建期从仓根 .env 注入 TEST_LLM_* 三键）。
            val cloudProfile: ByokStoreBridge.ByokProfile? =
                profile?.let { p ->
                    ByokStoreBridge.ByokProfile(
                        id = p.id, name = p.name, protocol = p.protocol,
                        baseUrl = p.baseUrl, model = p.model,
                    )
                } ?: BuildConfig.CLOUD_BASE_URL.takeIf { it.isNotEmpty() }?.let { baseUrl ->
                    ByokStoreBridge.ByokProfile(
                        id = "env-default", name = "默认云端",
                        protocol = ByokProtocol.openaiCompatible,
                        baseUrl = baseUrl, model = BuildConfig.CLOUD_MODEL,
                    )
                }
            if (cloudProfile == null) {
                System.err.println("[DEGRADE] native-shell: BYOK profile 与 .env 默认配置均缺席，聊天走降级渲染态")
                return null
            }
            val key = apiKey ?: BuildConfig.CLOUD_API_KEY
            if (key.isEmpty()) {
                System.err.println("[DEGRADE] native-shell: 云路 API key 缺席，聊天走降级渲染态")
                return null
            }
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
            // 云路动态装配面（保真A｜2 语义随迁）：每次 send 读 preferred profile
            // 动态构造 BYOK 引擎（ModelPickerSheet 选中即落盘，下一请求即用新引擎）。
            val cloudFace = object : com.zzh.goodhub.mcpbridge.CloudLlmEngineFace {
                private fun current(): ByokCloudEngine {
                    val preferredId = byok.preferredProfileId()
                    val p = profiles.firstOrNull { it.id == preferredId } ?: cloudProfile!!
                    return ByokCloudEngine(p, byok.apiKey(p.id) ?: key)
                }
                override val name: String get() = current().name
                override fun send(
                    request: goodhub.core.cloud.CloudChatRequest,
                    onActivity: (() -> Unit)?,
                ): Sequence<goodhub.core.cloud.CloudStreamEvent> =
                    current().send(request, onActivity)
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
                isForeground = {
                    (application as GoodhubApplication).resumedActivity != null
                },
            )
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
            val executor = ChatRunExecutorFactory.cloudDirect(
                engineFace = hybridFace,
                gateDelegate = gateDelegate,
                memoryStore = memoryStore,
                // abort → cancelActive 链（余项接线批）：用户中止同步打断端侧在途生成。
                onAbort = { deviceFace.cancelActive() },
            )
            // 模型面板数据（保真A｜2 云端真清单 + 引擎接线批端侧真清单/选择态）。
            val preferredNow = byok.preferredProfileId()?.let { id -> profiles.firstOrNull { it.id == id } }
            val effectiveProfile = preferredNow ?: cloudProfile
            // 药丸文案语义（保真 UI 债）：原版「自动（云…）」= 云优先自动路由口径。
            val modelSummary = "自动（云端 · ${effectiveProfile.model}）"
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
                preferredCloudId = effectiveProfile.id.takeIf { profiles.any { p -> p.id == it } },
            )
            // 会话持久化服务门面（保真A｜1）：生产目录 = filesDir（应用支持目录面），
            // 每会话一 JSON + 配额账本；init 列会话 + 恢复配额。
            val sessionService = com.zzh.goodhub.chat.ChatSessionServiceKt(filesDir.absolutePath).apply { init() }
            ChatRunBridge(
                executor = executor,
                sessionService = sessionService,
                taskLedger = taskLedger,
                modelSummary = modelSummary,
                modelPickerData = modelPickerData,
                onCloudEngineSelected = { id -> byok.setPreferredProfileId(id) },
                // 端侧模型切换（引擎客户端接线批）：面板选中即落盘选择键（ModelRegistry
                // readSelection 下次路由即用；装载随冷装载协调懒触发）。
                onDeviceModelSelected = { dir ->
                    onDevicePrefs.edit()
                        .putString(com.zzh.goodhub.mcpbridge.ModelRegistry.SELECTION_KEY, dir)
                        .apply()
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
                    }
                },
            )
        } catch (e: Exception) {
            System.err.println("[DEGRADE] native-shell: 聊天源装配失败走降级: $e")
            null
        }
    }
}
