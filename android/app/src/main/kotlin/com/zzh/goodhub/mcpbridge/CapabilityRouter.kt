package com.zzh.goodhub.mcpbridge

/**
 * 路由治理层纯判定函数（语义源 lib/coordinator/capability_router.dart，
 * task-capability §5.1，契约逐位镜像；native-migration P3｜2b 路由件族切片一）。
 *
 * 判定链六段，顺序固定：声明 → 窗口准入 → 时效 → 端侧就绪 → 准入画像 →
 * 云端可达。落空分类红线：前两段属「声明自身可满足性」（declarationSide），
 * 后几段属「端侧当前状态」（资源问题）——两类文案与降级路径不得混淆。
 *
 * 排除位（K10）：声明 localOnly 时，处置本应是「分流云端」的落空一律改判
 * 排除位违规（快速失败不切云——切云即违反声明 = 该步数据出境）。两处例外
 * （处置本就不切云）：①时效段离线冷态（装载等待）；②配额段（治理违规）。
 */
object CapabilityRouter {

    // —— 能力需求声明（Dart core/capability_requirement.dart 镜像面）——
    enum class LatencyClass { interactive, batch }

    data class Requirement(
        val needsTools: Boolean = false,
        val needsStructuredOutput: Boolean = false,
        val localOnly: Boolean = false,
        val tokenBudget: Int? = null,
        val latencyClass: LatencyClass = LatencyClass.batch,
    )

    /** 判定链段位（顺序即评估序）。 */
    enum class Stage { declaration, windowAdmission, latency, readiness, admissionProfile, memoryFloor, quota }

    /** 调用主体属性（跨 App 场景以调用方 App 为准不以宿主为准）。 */
    enum class CallerSubject { hostForeground, hostBackground, externalApp }

    /** 路由判定结论（纯值，可缓存/可测）。 */
    data class Verdict(
        val deviceAllowed: Boolean,
        val blockedAt: Stage? = null,
        val reason: String = "",
        val declarationSide: Boolean = false,
        val governanceViolation: Boolean = false,
        val localOnlyViolation: Boolean = false,
    ) {
        companion object {
            val ALLOW = Verdict(deviceAllowed = true)
        }
    }

    /** availMem 绝对地板（单源 = engine/MemoryGuardEvaluator.kt ABSOLUTE_FLOOR_BYTES 1GB，漂移须双端同步）。 */
    const val AVAIL_MEM_ABSOLUTE_FLOOR_BYTES = 1024 * 1024 * 1024

    /** P1-5 预检判据纯函数：内容字符数 + 输出预留 + JSON 脚手架开销 64，超窗口 = 拒绝。 */
    fun onDeviceInputOverflows(contentChars: Int, outputReserve: Int, windowTokens: Int): Boolean =
        contentChars + outputReserve + 64 > windowTokens

    /** 聊天路径推导口径（无显式声明时的过渡等价映射，零行为变化）。 */
    fun deriveChatRequirement(
        toolCount: Int,
        deviceToolPolicy: ((List<String>) -> Boolean)? = null,
        tools: List<String> = emptyList(),
    ): Requirement {
        val toolFaceDeviceOk = toolCount == 0 || (deviceToolPolicy?.invoke(tools) ?: false)
        return Requirement(needsTools = !toolFaceDeviceOk)
    }

    /** 六段判定链纯函数（段落语义见 Dart 源逐行注记；禁改序）。 */
    fun evaluateDeviceRoute(
        requirement: Requirement,
        deviceMounted: Boolean,
        deviceCold: Boolean,
        profileExcluded: Boolean,
        offline: Boolean,
        subject: CallerSubject = CallerSubject.hostForeground,
        windowTokens: Int? = null,
        residentMatched: Boolean? = null,
        inputEstimateTokens: Int? = null,
        outputReserve: Int = 512,
        availMemBytes: Int? = null,
        quotaExceeded: Boolean = false,
    ): Verdict {
        // 落空构造器（S14e）：排除位口径统一收口一处。
        fun blocked(
            stage: Stage,
            reason: String,
            declarationSide: Boolean = false,
            governance: Boolean = false,
            cloudFallbackApplies: Boolean = true,
        ) = Verdict(
            deviceAllowed = false,
            blockedAt = stage,
            reason = reason,
            declarationSide = declarationSide,
            governanceViolation = governance,
            localOnlyViolation = requirement.localOnly && cloudFallbackApplies && !governance,
        )

        // ① 声明段——声明自身可满足性（自相矛盾 = 显式失败不切云）。
        val deviceCannotServe = requirement.needsTools || requirement.needsStructuredOutput
        if (deviceCannotServe && requirement.localOnly) {
            return blocked(
                Stage.declaration,
                "声明不可满足：localOnly 禁止云端，" +
                    (if (requirement.needsTools) "声明需要工具（端侧单轮无工具）" else "") +
                    (if (requirement.needsStructuredOutput) "声明需结构化产出（端侧约束解码承载未就绪）" else ""),
                declarationSide = true,
            )
        }
        if (deviceCannotServe) {
            return blocked(
                Stage.declaration,
                if (requirement.needsTools) "声明需要工具（端侧供给面单轮无工具）→ 云端编排"
                else "声明需结构化产出（端侧约束解码承载未就绪）",
                declarationSide = true,
            )
        }

        // ② 窗口准入段——静态准入（双未知不判：窗口或估算任一缺席即放行）。
        if (windowTokens != null && inputEstimateTokens != null) {
            if (onDeviceInputOverflows(inputEstimateTokens, outputReserve, windowTokens)) {
                return blocked(
                    Stage.windowAdmission,
                    "窗口准入落空：输入估算(~$inputEstimateTokens)+输出预留($outputReserve)+64 超资产窗口($windowTokens)",
                    declarationSide = true,
                )
            }
        }
        val budget = requirement.tokenBudget
        if (budget != null && inputEstimateTokens != null) {
            if (inputEstimateTokens + outputReserve > budget) {
                return blocked(
                    Stage.windowAdmission,
                    "窗口准入落空：输入估算(~$inputEstimateTokens)+输出预留($outputReserve) 超声明 tokenBudget($budget)",
                    declarationSide = true,
                )
            }
        }

        // ③ 时效段——交互级遇冷态按 D3 最保守档；离线冷态处置 = 装载等待
        // （排除位不改变处置）；在线冷态 = 分流云端 → 带排除位时改判快速失败。
        if (requirement.latencyClass == LatencyClass.interactive && deviceCold) {
            val code = if (offline) "OFFLINE_COLD_LOAD_WAIT" else "COLD_LOAD_BYPASSED_TO_CLOUD"
            return blocked(
                Stage.latency,
                "时效落空：交互级遇端侧冷态 → $code",
                cloudFallbackApplies = !offline,
            )
        }

        // ④ 端侧就绪段。
        if (!deviceMounted) {
            return blocked(Stage.readiness, "端侧当前状态：引擎未挂载")
        }

        // ④' 驻留资产匹配度（K19）：仅宿主前台交互可触发换驻留；后台/外部 App
        // 分流云端。residentMatched = null（取证不可达）不拦，交装载链路对账。
        if (residentMatched == false && subject != CallerSubject.hostForeground) {
            return blocked(
                Stage.readiness,
                "端侧当前状态：驻留资产不匹配且主体为" +
                    (if (subject == CallerSubject.hostBackground) "宿主后台任务" else "外部 App") +
                    "（前台活跃期禁换驻留，K19）",
            )
        }

        // ⑤ 准入画像段（双坏查表即切云，不让 :engine 死一次确认坏后端）。
        if (profileExcluded) {
            return blocked(Stage.admissionProfile, "端侧当前状态：准入画像双坏（全后端 EXCLUDED/ERROR）")
        }

        // ⑤' 内存地板段（资源故障类 → 分流云端保产出；地板不入准入画像——红线）。
        if (availMemBytes != null && availMemBytes <= AVAIL_MEM_ABSOLUTE_FLOOR_BYTES) {
            return blocked(
                Stage.memoryFloor,
                "端侧当前状态：availMem(${availMemBytes / (1024 * 1024)}MB) " +
                    "跌破绝对地板(${AVAIL_MEM_ABSOLUTE_FLOOR_BYTES / (1024 * 1024)}MB)",
            )
        }

        // ⑥ 配额段（治理违规类 → 快速失败不切云，K9）。
        if (quotaExceeded) {
            return blocked(
                Stage.quota,
                "治理违规：调用方(${subject.name})端侧算力配额超限 → 快速失败不切云",
                governance = true,
            )
        }

        // ⑥ 云端可达段：不拦端侧，只作落空处置的可行性输入。
        return Verdict.ALLOW
    }
}
