package goodhub.core.tool

/**
 * 执行面链装配器（Dart `tool_executor_chain.dart` 语义镜像，P1 工具链抽纯）。
 *
 * 存在的理由：链式执行面若由调用点手工逐层包裹，极易把新层的 inner 指向
 * **链上任一段**而非「已装好的整条链」——内层即被整层丢弃（架构债 #19，
 * 2026-10-23 实证）。本装配器把折叠方向固定为**逐层向外**，调用点无法再
 * 表达该错误形状——缺陷从此不可表达，而非靠评审盯住。
 *
 * 装配语义：
 * - 层按「**优先级高 → 低**」给出，列表首位 = 最外层 = 最先命中；
 * - 折叠方向固定：末端兜底 → 依次向外包裹 → 返回最外层；
 * - 兜底缺省 = **显式拒绝**（不静默透传，避免未认领工具悄悄跑到别的层）。
 */
data class AssembledToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
)

data class ToolExecutionResult(
    val content: String,
    val isError: Boolean,
)

/** 链层工厂：接收「已装好的下一层」返回本层实例。 */
fun interface ToolExecutorLayer {
    fun build(inner: ToolExecutor): ToolExecutor
}

fun interface ToolExecutor {
    fun execute(call: AssembledToolCall): ToolExecutionResult
}

/** 兜底执行面（链条末端）：所有层都不认领 → 可自纠的错误内容，不静默透传。 */
class RejectingFallbackExecutor : ToolExecutor {
    override fun execute(call: AssembledToolCall): ToolExecutionResult =
        ToolExecutionResult(
            content = "工具 ${call.name} 未接入执行面（链末端兜底拒绝）",
            isError = true,
        )
}

/**
 * 按「优先级高 → 低」装配执行面链（**唯一入口**）。
 *
 * **不变式**：给定 N 层，返回链上恰有 N 层——任一层都在链上（早前手工包裹
 * 形态允许「新层 inner 指向链中段」，内层即被覆盖丢弃，见架构债 #19）。
 */
fun composeToolExecutorChain(
    layers: List<ToolExecutorLayer>,
    fallback: ToolExecutor? = null,
): ToolExecutor {
    var inner: ToolExecutor = fallback ?: RejectingFallbackExecutor()
    for (build in layers.reversed()) {
        inner = build.build(inner)
    }
    return inner
}
