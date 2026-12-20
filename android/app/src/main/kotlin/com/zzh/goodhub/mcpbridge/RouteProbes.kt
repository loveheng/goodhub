package com.zzh.goodhub.mcpbridge

/**
 * 路由判定链现场取证集（语义源 lib/coordinator/hybrid_route_probes.dart，
 * S3 拆分件，契约逐位镜像；native-migration P3｜2b 路由件族切片三）。
 *
 * 纯采集零路由决策——判定 = CapabilityRouter.evaluateDeviceRoute、消费 =
 * HybridEngine 编排；本件只回答「现场是什么」。单点采集禁二次读取（窗口值
 * 源 S14c 单次读取纪律）。
 *
 * 探针异常方向纪律：断网探测异常=在线（反向会让用户静默失去云端能力）/
 * 前台探测异常=后台（宁暂存不误切云外发数据）/门禁重试 2 次仍败=unknown 如实
 * 留痕/内存探针异常=null 不判（禁把探针故障读成内存紧张）。
 */
object RouteProbes {

    /** 端侧 prompt 构造结果（实际载荷 + 裁剪后内容字符数 + 选中模型）。 */
    data class DevicePrompt(val promptJson: String, val contentChars: Int, val selectedModel: ModelOption?)

    /** 选中端侧模型选项（窗口值/采样参数同源）。 */
    data class ModelOption(val dirName: String, val contextTokens: Int?)

    /** 设备门禁裁决（advisory 只留痕不拦截）。 */
    data class Gate(val pass: Boolean, val reason: String, val unknown: Boolean)

    /** 路由判定链消费的现场取证集（send 一次采集，全段复用）。 */
    data class Probes(
        val offline: Boolean,
        val gate: Gate,
        val requirement: CapabilityRouter.Requirement,
        val deviceCold: Boolean,
        val wantDevice: Boolean,
        /** 用户显式「优先端侧」（与 wantDevice 的派生混合判据区分——分派层
         *  显式降级禁切云的判据源）。 */
        val preferOnDevice: Boolean,
        val foreground: Boolean,
        val subject: CapabilityRouter.CallerSubject,
        val selectedModel: ModelOption?,
        val preparedPrompt: DevicePrompt?,
        val residentMatched: Boolean?,
        val availMemBytes: Int?,
        val quotaExceeded: Boolean,
    ) {
        /** 输入估算（窗口段消费；preparedPrompt 为 null = 双未知不拦口径）。 */
        val inputEstimateTokens: Int? get() = preparedPrompt?.contentChars
    }

    /** 采集注入面（平台探针;全部可空=缺省口径）。 */
    interface EnableCapableState {
        val loadState: DeviceLoadCoordinator.LoadState
    }

    fun collect(
        hasTools: Boolean,
        deviceToolPolicyOk: Boolean?,
        controllerShouldUseCloud: Boolean,
        preferOnDevice: Boolean,
        onDeviceMounted: Boolean,
        enableCapableState: DeviceLoadCoordinator.LoadState?,
        isOffline: (() -> Boolean)? = null,
        isForeground: (() -> Boolean)? = null,
        deviceTierGate: (() -> Pair<Boolean, String>)? = null,
        modelResolver: (() -> ModelOption?)? = null,
        residentTicketModelId: (() -> String?)? = null,
        availMemProbe: (() -> Int?)? = null,
        quotaChecker: (() -> Boolean)? = null,
        promptBuilder: ((ModelOption) -> RouteProbes.DevicePrompt)? = null,
    ): Probes {
        // —— 物理断网探测（异常视作在线：朝向更丰富路径，P2-1 口径）——
        var offline = false
        if (isOffline != null) {
            try {
                offline = isOffline()
            } catch (e: Exception) {
                // DEGRADE: 探测失败视作在线
            }
        }
        // —— 设备门禁（advisory；重试 2 次仍败按 unknown 如实留痕）——
        var gate = Gate(pass = true, reason = "无门禁位", unknown = false)
        if (deviceTierGate != null) {
            var lastError: Exception? = null
            for (attempt in 1..2) {
                try {
                    val r = deviceTierGate()
                    gate = Gate(pass = r.first, reason = r.second, unknown = false)
                    lastError = null
                    break
                } catch (e: Exception) {
                    lastError = e
                }
            }
            if (lastError != null) {
                gate = Gate(pass = false, reason = "门禁探测异常（重试后仍失败：$lastError），端侧状态未知", unknown = true)
            }
        }
        // —— 判据声明（S14：显式 requirement 优先，缺省按请求形状推导）——
        // 2026-12-17 修「选端侧模型后无法使用」：宿主声明工具面时端侧单轮无
        // 工具 → 声明侧 BLOCK 强制云端，preferOnDevice 形同虚设。用户显式选
        // 「优先端侧」= 接受端侧局限（工具执行不了即纯文本回）——声明面按
        // 端侧可服务处理，BLOCK 让位。
        val requirement = CapabilityRouter.deriveChatRequirement(
            toolCount = if (hasTools) 1 else 0,
            deviceToolPolicy = if (preferOnDevice) {
                { _ -> true }
            } else if (deviceToolPolicyOk != null) {
                { _ -> deviceToolPolicyOk }
            } else null,
        )
        val deviceCold = enableCapableState?.let { it != DeviceLoadCoordinator.LoadState.ready } ?: true
        val wantDevice = offline || !controllerShouldUseCloud || preferOnDevice
        val canDeviceCandidate = onDeviceMounted
        // —— 前台态判定（探针缺省或异常 → 视为后台，保守不误切云外发数据）——
        var foreground = false
        if (canDeviceCandidate && wantDevice && isForeground != null) {
            try {
                foreground = isForeground()
            } catch (_: Exception) {
                // DEGRADE: 探测异常按后台保守处理
            }
        }
        val subject = if (foreground) CapabilityRouter.CallerSubject.hostForeground else CapabilityRouter.CallerSubject.hostBackground
        // —— 窗口值源单次读取（S14c：窗口段/画像段/驻留取证三处复用）——
        val selectedModel = if (canDeviceCandidate && wantDevice) modelResolver?.invoke() else null
        // —— 驻留资产匹配度取证（K19）：仅端侧已就绪时查票据——冷态下无驻留
        // 可言。票据 modelId 与装载入参同源（dirName@digest），前缀比对 dirName。
        var residentMatched: Boolean? = null
        if (onDeviceMounted && !deviceCold && selectedModel != null) {
            try {
                val resident = residentTicketModelId?.invoke() ?: ""
                if (resident.isNotEmpty()) {
                    val dir = selectedModel.dirName
                    residentMatched = resident == dir || resident.startsWith("$dir@")
                }
            } catch (_: Exception) {
                // DEGRADE: 票据不可达 = 未知不判，交装载链路对账
            }
        }
        // —— 动态准入取证（S14d）：探针异常 = null 不判，禁把探针故障读成内存紧张。
        var availMemBytes: Int? = null
        if (onDeviceMounted && availMemProbe != null) {
            try {
                availMemBytes = availMemProbe()
            } catch (_: Exception) {
                // DEGRADE: 取证不可达不判
            }
        }
        val quotaExceeded = onDeviceMounted && (quotaChecker?.invoke() ?: false)
        // —— 端侧载荷构造单源（buildDevicePrompt，禁二次估法）：窗口准入
        //（S14c inputEstimateTokens）与 P1-5 超窗预检必须复用本结果——按裁剪前
        // 原始消息全量估算会误判超窗（真机：1B bundle 每轮误拒）。构造器缺席
        // = 双未知不拦口径（preparedPrompt null）。
        val preparedPrompt = if (selectedModel != null && promptBuilder != null) {
            promptBuilder(selectedModel)
        } else {
            null
        }
        return Probes(
            offline = offline,
            gate = gate,
            requirement = requirement,
            deviceCold = deviceCold,
            wantDevice = wantDevice,
            preferOnDevice = preferOnDevice,
            foreground = foreground,
            subject = subject,
            selectedModel = selectedModel,
            preparedPrompt = preparedPrompt,
            residentMatched = residentMatched,
            availMemBytes = availMemBytes,
            quotaExceeded = quotaExceeded,
        )
    }
}
