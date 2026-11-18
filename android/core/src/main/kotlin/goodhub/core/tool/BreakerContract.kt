package goodhub.core.tool

/**
 * 两步熔断与步数墙的排查卡契约（Dart `tool_breaker.dart` 语义镜像，P1 工具链
 * 抽纯；M2-T4b，拍板 C1/C3）。
 *
 * - **熔断（C1）**：按工具计数——同工具连续 N（默认 2）次执行报错（isError
 *   回填与协议异常均计）→ 强中止+排查卡；该工具成功/新用户轮次/人工单步重试
 *   才重置，**交叉其他工具成功不重置**；user_rejected（isError=false）天然不计；
 * - **步数墙（§12）**：max_turns 轮耗尽仍要求工具 → 排查卡，「重试」=人工批准
 *   放宽上限 +10 续跑（HITL 越过护栏——墙防无人看管的空转，不防人）；
 * - **delegate 为 null（无人值守/AI 入口）**：熔断即抛 InferenceException 强
 *   中止、步数墙即终止——保守缺省，严禁静默续跑。
 */
data class BreakerReport(
    val toolName: String,
    val consecutiveFailures: Int,
    /** 最近一次 isError 结果原文（排查卡等宽错误摘要区）。 */
    val lastError: String,
    val argumentsJson: String,
)

data class StepWallReport(
    val turnsUsed: Int,
    val limit: Int,
)

/** 熔断排查卡决议（拍板 C3 三操作）。 */
sealed class BreakerResolution {
    /** 单步重试：重发同一调用（计数重置；再失败重新累积）。 */
    object RetryOnce : BreakerResolution()

    /** 跳过：当前失败调用按 isError 回填，循环继续（模型自行绕行；计数不重置）。 */
    object SkipOnce : BreakerResolution()

    /** 人工接管：挂起等用户口述/粘贴结果，以 isError=false 回填（模型当正常数据用）。 */
    data class ManualResult(val text: String) : BreakerResolution()
}

/** 排查卡委托（UI T4c 实现；测试注入假件）。Dart 侧为 Future 异步接口，本镜像为同步注入面（与 loop 镜像同口径），协程化随后续链推进。 */
interface BlockDelegate {
    /** 工具熔断触发。 */
    fun onBreakerTripped(report: BreakerReport): BreakerResolution

    /** 步数墙超限。返回 true = 放宽上限 +10 续跑；false = 终止。 */
    fun onStepWallReached(report: StepWallReport): Boolean
}
