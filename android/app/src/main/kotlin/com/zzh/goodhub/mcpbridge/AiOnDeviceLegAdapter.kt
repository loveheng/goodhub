package com.zzh.goodhub.mcpbridge

import goodhub.core.ai.AiAvailability
import goodhub.core.ai.AiCompleteConfig
import goodhub.core.ai.AiOnDeviceLeg

/**
 * 端侧推理腿适配器（批三：AiCompleteCore onDevice 端口生产实现）。
 *
 * 把 :engine 单执行槽面（[EngineDeviceFace]，宿主聊天同源）适配为 ai/complete
 * 受理链的 [AiOnDeviceLeg]：
 * - availability：引擎不可用（unavailableReason 非空）→ UNAVAILABLE；装载就绪
 *   → READY；未装载/空闲 → COLD（宿主冷装载协调可自动拉起）；
 * - complete：单发推理（临时会话语义——无历史无记忆注入），ChatML JSON 载荷
 *   经 buildOnDeviceChatPromptJson 同构构造，generateStream 聚合完整正文返回。
 *
 * 供给式注入（deviceFaceOf）：AiCompleteService.configure 装配早于
 * EngineDeviceFace 构建（buildChatSource 局部）——经 holder 桥接（未构建=
 * null → UNAVAILABLE，禁伪造能力）。
 *
 * 抢占互锁：本腿**不经**宿主抢占口（preemptAllForHostUse 挂宿主聊天端侧生成
 * 入口 DeviceLeg，不挂 EngineDeviceFace.generateStream）——插件 ai/complete
 * 的端侧推理不会被自己的适配器抢占。
 */
class AiOnDeviceLegAdapter(
    private val deviceFaceOf: () -> EngineDeviceFace?,
) : AiOnDeviceLeg {

    override val availability: AiAvailability
        get() {
            val face = deviceFaceOf() ?: return AiAvailability.UNAVAILABLE
            if (face.unavailableReason() != null) return AiAvailability.UNAVAILABLE
            return when (face.loadState) {
                DeviceLoadCoordinator.LoadState.ready -> AiAvailability.READY
                else -> AiAvailability.COLD
            }
        }

    override fun complete(instruction: String, input: String, config: AiCompleteConfig): String {
        val face = deviceFaceOf() ?: throw IllegalStateException("宿主端侧推理未装配")
        val promptJson = buildOnDeviceChatPromptJson(
            listOf(
                goodhub.core.cloud.SystemMessage(instruction),
                goodhub.core.cloud.UserMessage(input),
            ),
            contextTokens = null,
        )
        val parts = face.generateStream(promptJson, config.effectiveMaxTokens)
        return parts.joinToString("")
    }
}
