package goodhub.core.route

/**
 * 端云路由六段判定链纯函数（Dart `capability_router.dart` 语义镜像，P1 大件
 * 抽纯）。全文件纯逻辑零平台渗透（依赖 = CapabilityRequirement 契约镜像）。
 */

/** 能力需求声明（Dart `CapabilityRequirement` 判定所需字段镜像）。 */
data class CapabilityRequirement(
    val needsTools: Boolean = true,
    val needsStructuredOutput: Boolean = false,
    val canRunOffline: Boolean = false,
    val localOnly: Boolean = false,
    val tokenBudget: Int? = null,
    val latencyClass: LatencyClass = LatencyClass.interactive,
)

/** 时效档位（mirror：仅 interactive 参与判定）。 */
enum class LatencyClass { interactive, background }

/** 落空段位。 */
enum class DeviceRouteStage {
    /** ① 声明：needsTools / needsStructuredOutput / localOnly 组合可满足性。 */
    declaration,

    /** ② 窗口准入：tokenBudget vs 资产窗口（静态准入段）。 */
    windowAdmission,

    /** ③ 时效：latencyClass × 冷热态 × 网络可达。 */
    latency,

    /** ④ 端侧就绪：引擎挂载态。 */
    readiness,

    /** ⑤ 准入画像：DispatchProfile 双坏排除。 */
    admissionProfile,

    /** ⑤' 内存地板：availMem 跌破绝对地板（资源故障类，分流云端）。 */
    memoryFloor,

    /** ⑥ 配额：按调用方身份超限（**治理违规类**，快速失败不切云）。 */
    quota,
}

/** 路由判定结论（纯值，可缓存/可测）。 */
data class DeviceRouteVerdict(
    /** 端侧路径是否放行。 */
    val deviceAllowed: Boolean,
    /** 落空段位（放行时 null——判定链全过）。 */
    val blockedAt: DeviceRouteStage? = null,
    /** 落空原因（人可读，含理由码；逐级可区分）。 */
    val reason: String = "",
    /**
     * 落空分类：true = 声明自身可满足性侧（编排问题）；false = 端侧当前
     * 状态侧（资源问题）。放行时 false 无语义。
     */
    val declarationSide: Boolean = false,
    /**
     * 治理违规类落空（K9：配额超限）——**快速失败不切云**（切云 = 把调用方
     * 算力成本转嫁宿主云端账单与并发容量，配额形同虚设）。
     */
    val governanceViolation: Boolean = false,
    /**
     * 排除位违规落空（K10：声明 localOnly 禁止云端）——**快速失败不切云**
     * （切云即违反声明 = 该步数据出境）。与 governanceViolation 分属两端口径：
     * 治理违规 = 调用方超额（配额），排除位违规 = 声明禁止出境。
     */
    val localOnlyViolation: Boolean = false,
) {
    companion object {
        /** 全过。 */
        val ALLOW = DeviceRouteVerdict(deviceAllowed = true)
    }
}

/** availMem 绝对地板（S14d）：单源 = engine/MemoryGuardEvaluator.kt ABSOLUTE_FLOOR_BYTES（1GB）——双端同值镜像，漂移须同步。红线：地板只作动态准入判定，不入准入画像。 */
const val K_AVAIL_MEM_ABSOLUTE_FLOOR_BYTES = 1024 * 1024 * 1024

/** 配额超限治理异常（K9）：治理违规快速失败**不切云**。 */
class QuotaExceededException(val subject: String, val retryAfterMs: Long? = null) :
    RuntimeException("端侧算力配额超限（主体：$subject）${retryAfterMs?.let { "，建议 ${it / 1000}s 后重试" } ?: ""}")

/** 排除位违规异常（K10）：声明 localOnly 禁止云端，落空时快速失败不切云。 */
class LocalOnlyViolationException(message: String, val stage: DeviceRouteStage? = null) :
    RuntimeException("LocalOnlyViolationException: $message${stage?.let { "（落空段位：${it.name}）" } ?: ""}")

/** 调用主体属性（S14b；红线：跨 App 场景以调用方 App 为准不以宿主为准）。 */
enum class CallerSubject {
    /** 宿主前台交互：结果须即时可见，可触发换驻留（换装载走既有场景 C 链）。 */
    hostForeground,

    /** 宿主后台任务：驻留不匹配时分流云端，**禁触发换驻留**（K19）。 */
    hostBackground,

    /** 外部 App 调用（W5 供给面导出通道接线；以调用方 App 身份为准）。 */
    externalApp,
}

/** 理由码（D3 裁决口径）。 */
enum class LatencyReasonCode(val code: String) {
    /** 在线 + 交互级 + 冷态 → 分流云端（最保守档）。 */
    coldLoadBypassedToCloud("COLD_LOAD_BYPASSED_TO_CLOUD"),

    /** 离线 + 交互级 + 冷态 → 装载等待（云端不可达，分流必失败）。 */
    offlineColdLoadWait("OFFLINE_COLD_LOAD_WAIT"),
}
