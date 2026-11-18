package goodhub.core.runtime

/**
 * 装配 Profile 与运行场景能力集（Dart `run_profile.dart` 语义镜像，P1 收尾批
 * 抽纯；施工稿 arch-consolidation §S2）。
 *
 * 只管能力上限（Capabilities Ceiling），不做主体裁剪——调用主体的每请求裁决
 * 在 ToolDispatcher.call 运行时校验（§S6），与 profile 正交。
 */

/** 运行场景。 */
enum class RunProfile { chat, gateway, headless }

/** 某个 profile 下允许接线的能力集（**只增不减的声明，不做事后裁剪**）。 */
data class RunCapabilities(
    /** 反向推理（server → 宿主引擎）。无人值守路径关：宿主推理资源不无限外借。 */
    val sampling: Boolean,
    /** 结构化提问（server → 宿主弹层）。恒需有人值守 UI，网关/任务管道恒 false。 */
    val elicitation: Boolean,
    /** 逐 server 模板（prompts）同步与 CoW 注入。常驻路径关：模板变更由聊天侧驱动。 */
    val cowSync: Boolean,
    /** 多插件任务编排围栏（计划卡 / 批量授权）。仅在显式传入 planState 时生效。 */
    val planFence: Boolean,
) {
    companion object {
        val CHAT = RunCapabilities(sampling = true, elicitation = true, cowSync = true, planFence = true)
        val GATEWAY = RunCapabilities(sampling = true, elicitation = false, cowSync = false, planFence = false)
        val HEADLESS = RunCapabilities(sampling = false, elicitation = false, cowSync = false, planFence = false)
    }
}

/** profile → 能力集（唯一映射点；新增 profile 必须在此登记）。 */
fun capabilitiesFor(profile: RunProfile): RunCapabilities = when (profile) {
    RunProfile.chat -> RunCapabilities.CHAT
    RunProfile.gateway -> RunCapabilities.GATEWAY
    RunProfile.headless -> RunCapabilities.HEADLESS
}
