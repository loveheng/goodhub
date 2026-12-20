package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.runtime.DegradationController
import goodhub.core.tool.MemoryToolExecutor

/**
 * 混合引擎编排面（引擎客户端接线批，语义源 lib/coordinator/hybrid_cloud_engine.dart
 * HybridCloudEngine.send 契约镜像）：探针采集 → 判定链 → 冷装载协调 → 双腿分派，
 * 作为 [ChatRunEngineAdapter.EngineFace] 生产实现并入聊天链。
 *
 * 编排序（禁改序，Dart 源逐段注记）：
 * 1. [RouteProbes.collect] 一次取齐现场（纯读取零决策）；
 * 2. 门禁 advisory（不拦路——真保护 = 运行时护栏链，2026-10-31 用户裁决）；
 * 3. [CapabilityRouter.evaluateDeviceRoute] 六段判定；
 * 4. 排除位违规/治理违规快速失败不切云；
 * 5. D3 离线装载等待特例（latency 段 + offline → 交装载分支）；
 * 6. [DeviceLoadCoordinator.coordinateDeviceLoad]（场景 A/B/C）→ 端腿 / 云腿。
 *
 * 端侧职责硬约束（§2）：需要云端工具编排的请求不得走端侧——注入面以
 * [deviceToolFaceAllow] 白名单收口（宿主本地元工具放行：端侧单发不产工具
 * 调用，元工具静默缺席 = 离线降级的可接受语义；MCP 服务端工具仍走云端）。
 *
 * DispatchProfile 准入画像查表（profileExcluded）经 [profileExcludedProbe]
 * 注入接线（余项接线批，Dart hybrid_cloud_engine.dart admission read 段镜像）：
 * 双坏画像查表即切云，不让 `:engine` 死一次确认坏后端；画像缺失/指纹漂移/
 * 读取失败 = 不拦路（DEGRADE 留痕交运行时护栏链兜底）。
 */
class HybridEngineFace(
    /** 云端健康降级控制器（:core 纯状态机；路由判据与冷却承载）。 */
    private val controller: DegradationController,
    /** 云端引擎（null = 未配置 BYOK，仅端侧路径）。 */
    private val cloud: CloudLlmEngineFace?,
    /** 端侧引擎面（null = 引擎未挂载/平台不支持）。 */
    private val deviceFace: DeviceLeg.DeviceEngineFace?,
    /** 端侧显式装载能力（与 deviceFace 同实例实现；null = 无能力面直通就绪）。 */
    private val deviceLoad: DeviceLoadCoordinator.EnableCapable?,
    /** 用户偏好优先端侧（每次 send 实时读——面板切换即生效）。 */
    private val preferOnDevice: () -> Boolean = { false },
    /** 选中端侧模型解析（ModelRegistry.readSelection 注入位）。 */
    private val readSelectedModel: () -> RouteProbes.ModelOption? = { null },
    /** 驻留票据 modelId 取证（K19 驻留匹配段消费）。 */
    private val residentTicketModelId: (() -> String?)? = null,
    /** 物理断网探测（null = 不探测视作在线）。 */
    private val isOffline: (() -> Boolean)? = null,
    /** 前台态探针（null = 视为后台保守处理）。 */
    private val isForeground: () -> Boolean = { true },
    /** 整机可用内存探针（内存地板段值源；null = 不判交运行时护栏）。 */
    private val availMemProbe: (() -> Int?)? = null,
    /** 历史策略偏好读取注入位（buildDevicePrompt 缝）。 */
    private val historyPrefsReader: ((String) -> String?)? = null,
    /** 冷装载暂存标记（场景 B：后台触发装载暂存等前台）。 */
    private val pendingLoadMarker: DeviceLoadCoordinator.PendingLoadMarker =
        object : DeviceLoadCoordinator.PendingLoadMarker {
            override fun mark() { /* 缺省 = 内存暂存（生产面注入 prefs 落盘标记） */ }
        },
    /** 准入画像排除探针（DispatchProfile.routeBlockedFor 注入位；恒 false = 未接线）。 */
    private val profileExcludedProbe: () -> Boolean = { false },
    /** 排除位守卫（CloudChatRequest 暂无 requirement 声明面——恒不禁；登记）。 */
    private val cloudForbidden: (CloudChatRequest) -> Boolean = { false },
) : com.zzh.goodhub.chat.ChatRunEngineAdapter.EngineFace {

    /** 降级控制器镜像适配（CloudLeg 消费面 ↔ :core 状态机）。 */
    private val ctrlMirror = object : CloudLeg.DegradationControllerMirror {
        override fun reportSuccess() = controller.reportSuccess()
        override fun reportTransportTimeout() = controller.reportTransportTimeout()
        override fun reportServerError(statusCode: Int) = controller.reportServerError(statusCode)
        override val firstTokenTimeoutMs: Long get() = controller.firstTokenTimeoutMs
        override val interEventGapTimeoutMs: Long get() = controller.interEventGapTimeoutMs
        override fun shouldUseCloud(): Boolean = controller.shouldUseCloud
    }

    /** 云腿（thunk 断互引环：云腿恢复切端 ↔ 端腿失败切云）。 */
    private val cloudLeg = CloudLeg(ctrlMirror, deviceLegOf = { deviceLeg })

    /** 端腿惰性构造（纯云端形态永不构造——deviceFace! 在此安全）。 */
    private val deviceLeg: DeviceLeg by lazy {
        DeviceLeg(
            cloudLeg = cloudLeg,
            cloud = cloud,
            device = deviceFace!!,
            readSelectedModel = readSelectedModel,
            devicePromptOf = { req ->
                buildDevicePrompt(req, readSelectedModel(), historyPrefsReader)
            },
        )
    }

    /** 端侧载荷构造单源（collector 同源，禁二次估法）。 */
    private fun promptBuilderOf(request: CloudChatRequest): (RouteProbes.ModelOption) -> RouteProbes.DevicePrompt =
        { m -> buildDevicePrompt(request, m, historyPrefsReader) }

    override fun send(request: CloudChatRequest): List<CloudStreamEvent> {
        // —— ① 探针采集（独立件，纯读取零决策）——
        val probes = RouteProbes.collect(
            hasTools = request.tools.isNotEmpty(),
            deviceToolPolicyOk = deviceToolFaceAllow(request.tools),
            controllerShouldUseCloud = ctrlMirror.shouldUseCloud(),
            preferOnDevice = preferOnDevice(),
            onDeviceMounted = deviceFace != null,
            enableCapableState = deviceLoad?.loadState,
            isOffline = isOffline,
            isForeground = isForeground,
            modelResolver = readSelectedModel,
            residentTicketModelId = residentTicketModelId,
            availMemProbe = availMemProbe,
            quotaChecker = null, // 聊天路径无按身份配额（W5 外部通道接线时注入）
            promptBuilder = if (deviceFace != null) promptBuilderOf(request) else null,
        )
        // —— ② 门禁 advisory（不拦截）——
        if (!probes.gate.pass) {
            System.err.println("[HybridEngine] [advisory] 门禁不达标（不拦截）：${probes.gate.reason}")
        }
        // —— ③ 准入画像查表（设计稿 §6：双坏画像查表即切云——探针消费前置，
        // 与 Dart 消费序一致：read → routeTarget()==null → 排除位）——
        val profileExcluded = profileExcludedProbe()
        // —— ③' 判定（capability_router 纯函数）——
        val verdict = CapabilityRouter.evaluateDeviceRoute(
            requirement = probes.requirement,
            deviceMounted = deviceFace != null,
            deviceCold = probes.deviceCold,
            windowTokens = probes.selectedModel?.contextTokens,
            profileExcluded = profileExcluded,
            offline = probes.offline,
            subject = probes.subject,
            residentMatched = probes.residentMatched,
            inputEstimateTokens = probes.inputEstimateTokens,
            outputReserve = request.maxTokens ?: 512,
            availMemBytes = probes.availMemBytes,
            quotaExceeded = probes.quotaExceeded,
        )
        // [ROUTE] 结构化行 = 路由判定可观测载体（logcat 可 grep）。
        println(
            "[ROUTE] ${if (verdict.deviceAllowed) "ALLOW" else "BLOCK"}" +
                " stage=${verdict.blockedAt?.name ?: "-"}" +
                " declSide=${verdict.declarationSide}" +
                " subject=${probes.subject.name}" +
                " residentMatched=${probes.residentMatched?.toString() ?: "unknown"}" +
                " cold=${probes.deviceCold} offline=${probes.offline}" +
                (if (verdict.reason.isEmpty()) "" else " reason=${verdict.reason}"),
        )
        // —— ④ 排除位/治理违规快速失败（不切云）——
        if (verdict.localOnlyViolation || verdict.governanceViolation) {
            throw InferenceException("本轮请求无法完成：${verdict.reason}")
        }
        var canDevice = verdict.deviceAllowed && deviceFace != null
        // —— ⑤ D3 离线装载等待特例（云端不可达时分流必失败，交装载分支）——
        if (!verdict.deviceAllowed &&
            verdict.blockedAt == CapabilityRouter.Stage.latency &&
            probes.offline
        ) {
            canDevice = true
        }
        // —— ⑥ 分派（冷装载状态机 → 端腿 / 云腿）——
        if (canDevice && probes.wantDevice) {
            when (
                val load = DeviceLoadCoordinator.coordinateDeviceLoad(
                    cap = deviceLoad,
                    foreground = probes.foreground,
                    cloudForbidden = cloudForbidden(request),
                    hasCloud = cloud != null,
                    pendingLoadMarker = pendingLoadMarker,
                )
            ) {
                is DeviceLoadCoordinator.Result.Ready ->
                    return deviceLeg.send(request, reason = "端侧路由命中", prompt = probes.preparedPrompt)
                is DeviceLoadCoordinator.Result.Deferred ->
                    // 场景 B 暂存 / 终态装载失败：本轮显式收口不切云。
                    throw InferenceException(load.exception)
                DeviceLoadCoordinator.Result.CloudFallback -> {
                    // 2026-12-18 用户拍板：显式「优先端侧」下装载失败不静默切云——
                    // 模型切换必须主动提醒，禁无声降级（自动模式仍产出优先切云）。
                    if (probes.preferOnDevice) {
                        throw InferenceException(
                            "端侧引擎暂不可用（你已选择优先端侧，本轮未自动切换云端）" +
                                "——可在模型面板切回「自动（云端优先）」或稍后重试",
                        )
                    }
                    // 场景 C 可自愈类：降级云端完成本轮（产出优先）。
                    val c = cloud ?: throw InferenceException(
                        "端侧加载失败且云端未配置——请检查云端引擎配置后重试",
                    )
                    return cloudLeg.send(c, request, allowDeviceFallback = false)
                }
            }
        }
        if (deviceFace != null && !canDevice) {
            println(
                "[HybridEngine] 端侧跳过（${if (verdict.declarationSide) "声明侧" else "端侧状态侧"}）：${verdict.reason}",
            )
        }
        // 云路（端腿兜底沿随 CloudLeg 装配；画像双坏 = 禁端腿兜底——Dart
        // allowDeviceFallback: canDevice && !profileExcluded 语义镜像）。
        val c = cloud ?: throw InferenceException(
            "云端未配置且端侧不可用：${verdict.reason.ifEmpty { "端侧引擎未挂载" }}",
        )
        return cloudLeg.send(c, request, allowDeviceFallback = deviceFace != null && !profileExcluded)
    }

    companion object {
        /**
         * 端侧工具面判据（S2 纯聊天收口；Dart hybrid_assembly.deviceToolFaceAllow
         * 对位）：tools 全为宿主本地元工具 → 放行（端侧单发不产工具调用，元工具
         * 静默缺席 = 离线降级的可接受语义）；出现任何 MCP 服务端工具仍走云端
         * （§2 硬约束本意不变）。工具名一律引用 owner 单源常量（防字符串双源
         * 漂移——query_memory 曾漏单致纯聊天永不可端侧）。
         */
        fun deviceToolFaceAllow(tools: List<goodhub.core.cloud.CloudToolSchema>): Boolean =
            tools.all { t ->
                t.name == MemoryToolExecutor.UPDATE_TOOL_NAME ||
                    t.name == MemoryToolExecutor.QUERY_TOOL_NAME
            }
    }
}
