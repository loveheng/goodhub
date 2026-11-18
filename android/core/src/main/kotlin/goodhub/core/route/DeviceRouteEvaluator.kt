package goodhub.core.route

/**
 * 六段判定链纯函数（Dart `evaluateDeviceRoute` 语义镜像，P1 大件抽纯）。
 * 镜像逐段逐条对齐，禁「顺手现代化」——并发策略/拒绝码/落空处置逐位保持。
 */

/** P1-5 预检判据（纯函数；S14c 自 hybrid_cloud_engine 迁入单源）：内容字符数（ASCII 最坏 1 字 1 token 口径）+ 输出预留 + JSON 脚手架开销 64，超窗口 = 拒绝。 */
fun onDeviceInputOverflows(contentChars: Int, outputReserve: Int, windowTokens: Int): Boolean =
    contentChars + outputReserve + 64 > windowTokens

/**
 * 六段判定链纯函数。
 *
 * - [windowTokens]：当前资产窗口（null = 窗口未知——**窗口未知不拦**，防未知
 *   窗口误杀端侧）；[inputEstimateTokens] = 端侧 prompt builder 裁剪后实际
 *   可送达载荷逐 message 求和（禁按原始请求全量估算）；null = 未知不判；
 * - [availMemBytes] ≤ K_AVAIL_MEM_ABSOLUTE_FLOOR_BYTES → 内存地板落空（资源
 *   故障类，分流云端；地板不入准入画像红线）；
 * - [quotaExceeded] → 配额段落空（**治理违规类**，快速失败不切云，K9）。
 */
fun evaluateDeviceRoute(
    requirement: CapabilityRequirement,
    deviceMounted: Boolean,
    deviceCold: Boolean,
    windowTokens: Int? = null,
    profileExcluded: Boolean = false,
    offline: Boolean = false,
    subject: CallerSubject = CallerSubject.hostForeground,
    residentMatched: Boolean? = null,
    inputEstimateTokens: Int? = null,
    outputReserve: Int = 512,
    availMemBytes: Int? = null,
    quotaExceeded: Boolean = false,
): DeviceRouteVerdict {
    // 落空构造器（S14e）：排除位口径统一收口一处——处置本应是「分流云端」的
    // 落空，若本步声明带 localOnly 排除位，则改判为排除位违规（快速失败不切云）。
    // 两处例外（处置本就不切云，排除位不改变处置）：① 时效段离线冷态（装载等待）；
    // ② 配额段（治理违规另有类型化异常）。
    fun blocked(
        stage: DeviceRouteStage,
        reason: String,
        declarationSide: Boolean = false,
        governance: Boolean = false,
        cloudFallbackApplies: Boolean = true,
    ) = DeviceRouteVerdict(
        deviceAllowed = false,
        blockedAt = stage,
        reason = reason,
        declarationSide = declarationSide,
        governanceViolation = governance,
        localOnlyViolation = requirement.localOnly && cloudFallbackApplies && !governance,
    )

    // ① 声明段——声明自身可满足性。
    // 声明自相矛盾 = 禁云端 + 端侧承载缺位（端侧供给面单轮无工具 K20 / 结构化
    // 承载未落地 K15），任何供给路径都无法满足 → 显式失败（不切云）。
    val deviceCannotServe = requirement.needsTools || requirement.needsStructuredOutput
    if (deviceCannotServe && requirement.localOnly) {
        return blocked(
            DeviceRouteStage.declaration,
            "声明不可满足：localOnly 禁止云端，" +
                (if (requirement.needsTools) "声明需要工具（端侧单轮无工具）" else "") +
                (if (requirement.needsStructuredOutput) "声明需结构化产出（端侧约束解码承载未就绪）" else ""),
            declarationSide = true,
        )
    }
    // needsTools / 结构化 → 端侧不可服务（但云端可服务 → 分流云端，编排问题）。
    if (deviceCannotServe) {
        return blocked(
            DeviceRouteStage.declaration,
            if (requirement.needsTools) "声明需要工具（端侧供给面单轮无工具）→ 云端编排"
            else "声明需结构化产出（端侧约束解码承载未就绪）",
            declarationSide = true,
        )
    }

    // ② 窗口准入段——静态准入（声明 × 资产规格，路由前可判定）。
    // 红线（S14c）：超窗拒绝并切云保产出，端侧不引入第二套截断。
    // 双未知不判（窗口或估算任一缺席即放行，归因交账）。
    if (windowTokens != null && inputEstimateTokens != null) {
        if (onDeviceInputOverflows(inputEstimateTokens, outputReserve, windowTokens)) {
            return blocked(
                DeviceRouteStage.windowAdmission,
                "窗口准入落空：输入估算(~$inputEstimateTokens)+输出预留" +
                    "($outputReserve)+64 超资产窗口($windowTokens)",
                declarationSide = true,
            )
        }
    }
    // ②-b 声明预算维度：本步 token 预算（输入+输出）被超 → 拒（声明自身可
    // 满足性侧）。窗口未知时由 budget 独立裁决（对照表缺席不豁免声明）。
    val budget = requirement.tokenBudget
    if (budget != null && inputEstimateTokens != null) {
        if (inputEstimateTokens + outputReserve > budget) {
            return blocked(
                DeviceRouteStage.windowAdmission,
                "窗口准入落空：输入估算(~$inputEstimateTokens)+输出预留" +
                    "($outputReserve) 超声明 tokenBudget($budget)",
                declarationSide = true,
            )
        }
    }

    // ③ 时效段——交互级遇冷态按 D3 最保守档。离线 + 冷态 → 装载等待（判定
    // 不拦——交既有就绪段装载分支处理）；在线冷态 → 分流云端（带排除位时
    // 改判快速失败不切云，S14e）。
    if (requirement.latencyClass == LatencyClass.interactive && deviceCold) {
        val code = if (offline) LatencyReasonCode.offlineColdLoadWait
        else LatencyReasonCode.coldLoadBypassedToCloud
        return blocked(
            DeviceRouteStage.latency,
            "时效落空：交互级遇端侧冷态 → ${code.code}",
            cloudFallbackApplies = !offline,
        )
    }

    // ④ 端侧就绪段。
    if (!deviceMounted) {
        return blocked(DeviceRouteStage.readiness, "端侧当前状态：引擎未挂载")
    }

    // ④' 驻留资产匹配度（K19）：驻留不匹配 = 换驻留 = 换装载 = 进程重建 +
    // 秒级冷装载。仅宿主前台交互可触发换驻留；后台任务 / 外部 App 在前台
    // 活跃期禁触发换驻留 → 分流云端。residentMatched = null 不拦，交装载链路对账。
    if (residentMatched == false && subject != CallerSubject.hostForeground) {
        return blocked(
            DeviceRouteStage.readiness,
            "端侧当前状态：驻留资产不匹配且主体为" +
                (if (subject == CallerSubject.hostBackground) "宿主后台任务" else "外部 App") +
                "（前台活跃期禁换驻留，K19）",
        )
    }

    // ⑤ 准入画像段（双坏查表即切云，不让 :engine 死一次确认坏后端）。
    if (profileExcluded) {
        return blocked(DeviceRouteStage.admissionProfile, "端侧当前状态：准入画像双坏（全后端 EXCLUDED/ERROR）")
    }

    // ⑤' 内存地板段（S14d，资源故障类 → 分流云端保产出）。地板只作动态准入，
    // 不入准入画像（红线：混入会污染后端健康判定）。
    if (availMemBytes != null && availMemBytes <= K_AVAIL_MEM_ABSOLUTE_FLOOR_BYTES) {
        return blocked(
            DeviceRouteStage.memoryFloor,
            "端侧当前状态：availMem(${availMemBytes / (1024 * 1024)}MB) " +
                "跌破绝对地板(${K_AVAIL_MEM_ABSOLUTE_FLOOR_BYTES / (1024 * 1024)}MB)",
        )
    }

    // ⑥ 配额段（S14d，治理违规类 → 快速失败不切云，K9）：与资源故障类落空
    // 分属两端口径，处置相反。
    if (quotaExceeded) {
        return blocked(
            DeviceRouteStage.quota,
            "治理违规：调用方(${subject.name})端侧算力配额超限 → 快速失败不切云",
            governance = true,
        )
    }

    // ⑥ 云端可达段：不拦端侧，只作落空处置的可行性输入（资源故障落空 + 云端
    // 不可达 = 无可产出路径 → 显式失败）。结果随调用方 offline 自取。
    return DeviceRouteVerdict.ALLOW
}

/**
 * 聊天路径推导口径（无显式声明时的过渡等价映射，零行为变化）。
 *
 * needsTools = 带工具 且 工具面非设备可放行——即旧 `toolFaceOk` 判据
 * （`tools.isEmpty || deviceToolPolicy(tools)`）取反编码进声明。其余维度取
 * 保守缺省。显式 CapabilityRequirement 优先，推导仅兜底。
 */
fun deriveChatRequirement(
    toolsCount: Int,
    deviceToolPolicy: ((toolsCount: Int) -> Boolean)? = null,
): CapabilityRequirement {
    val toolFaceDeviceOk = toolsCount == 0 || (deviceToolPolicy?.invoke(toolsCount) ?: false)
    return CapabilityRequirement(needsTools = !toolFaceDeviceOk)
}
