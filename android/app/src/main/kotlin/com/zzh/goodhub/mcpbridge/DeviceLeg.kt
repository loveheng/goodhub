package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudFinishReason

/**
 * 混合引擎端腿（语义源 lib/coordinator/hybrid_device_leg.dart，S3 拆分件，
 * 契约逐位镜像；native-migration P3｜2b 路由件族切片五）。
 *
 * 端侧单发 + 超窗拒绝切云 + EngineDied 无缝切云 + 零产出归因与坏后端记账。
 */
class DeviceLeg(
    private val cloudLeg: CloudLeg,
    private val cloud: CloudLlmEngineFace?,
    private val device: DeviceEngineFace,
    private val readSelectedModel: () -> RouteProbes.ModelOption?,
    /** 端侧载荷构造单源注入位（buildDevicePrompt 对位；null = 仅主入口 prompt 复用）。 */
    private val devicePromptOf: ((CloudChatRequest) -> RouteProbes.DevicePrompt)? = null,
) : DeviceLegFace {

    /** 端侧引擎最小面（生成流 + 取消 + 失败归因，Dart OnDeviceLlmEngine 镜像）。 */
    interface DeviceEngineFace {
        val engineName: String
        fun generateStream(promptJson: String, maxTokens: Int): List<String>
        fun unavailableReason(): String?
        fun lastFailureReason(): String?
        fun cancelActive()
    }

    /** P1-5 端侧输入超窗拒绝（拒绝优先——设备路径禁第二套截断，拒绝沿切云保产出）。 */
    class OnDeviceContextOverflowException(val windowTokens: Int, val estimateTokens: Int) :
        Exception("端侧输入超窗: ~$estimateTokens tokens > window $windowTokens")

    /** EngineDied 内部切云信号（禁裸抛上墙，出白话文案）。 */
    class EngineDiedException(val diedReason: String) : Exception(diedReason)

    /** DispatchProfile 坏后端记账原因（§7 写入单点消费）。 */
    enum class BackendReason { zeroOutput, crash }

    override fun send(request: CloudChatRequest, reason: String): List<CloudStreamEvent> =
        send(request, reason, prompt = null)

    fun send(
        request: CloudChatRequest,
        reason: String,
        prompt: RouteProbes.DevicePrompt?,
    ): List<CloudStreamEvent> = try {
        sendInternal(request, reason, prompt)
    } catch (e: OnDeviceContextOverflowException) {
        // P1-5 拒绝路径（「拒绝优先」）：超窗 = 可自愈（换云端产出），不进运行时
        // 坏后端记账（超窗是请求形状问题，非设备/后端缺陷）。
        if (cloud == null) {
            throw InferenceException(
                "输入超出端侧模型上下文窗口（约 ${e.windowTokens} tokens）且未配置云端兜底——请缩短当前输入，或配置云端模型后自动切换"
            )
        }
        cloudLeg.send(cloud, request, allowDeviceFallback = false)
    } catch (e: EngineDiedException) {
        // DispatchProfile 写入（§7）：运行时崩溃/死亡 → 标 EXCLUDED（eviction
        // 归因过滤内聚在 recordBackendExcluded）；:engine 死亡无缝切云，绝不闪退。
        recordBackendExcluded(readSelectedModel(), BackendReason.crash, e.diedReason)
        if (cloud == null) {
            // 云端缺席：EngineDied 是内部信号非用户文案——翻译成白话。
            throw InferenceException(
                "端侧已中断且未配置云端兜底（${engineInterruptReason(e)}）——可稍后重试，或配置云端模型后自动切换"
            )
        }
        // 切云沿复用 cloudLeg.send（非裸流）：继承看门狗与空产出显式报错。
        cloudLeg.send(cloud, request, allowDeviceFallback = false)
    }

    private fun sendInternal(
        request: CloudChatRequest,
        reason: String,
        prompt: RouteProbes.DevicePrompt?,
    ): List<CloudStreamEvent> {
        val out = mutableListOf<CloudStreamEvent>()
        // QoS 抢占钩子（批三互锁件）：宿主端侧生成入口抢占插件的 ai/complete
        // 端侧在途（K20——宿主优先，插件在途取消+摘除；ai/complete 端侧腿经
        // AiOnDeviceLegAdapter.generateStream 不经此处，无自抢占）。
        runCatching { goodhub.core.ai.AiCompleteService.instance.preemptAllForHostUse() }
        // 端侧单发路径（§2 端侧职责内的活）：prompt 构造单源（buildDevicePrompt，
        // 禁二次估法）——主入口已构造时复用，云端兜底等旁路经 devicePromptOf
        // 自行构造；两者皆缺 = 装配未接线（行为同存量桩，零产出归因路径兜底）。
        val prepared = prompt ?: devicePromptOf?.invoke(request)
        val promptJson = prepared?.promptJson ?: ""
        // P1-5 输入零预算预检（拒绝优先）：GenieX 系无 contextTokens 标注跳过
        // 预检（历史字符预算机制在场兜底，硬编码默认窗口会误拒正常多轮对话）。
        // [Fact] 超窗 SDK 行为实证（2026-11-04 Ace 6）：GenieX llama_cpp 超窗 =
        // SDK 硬失败 → 空产出干净闭合，预检缺席时生产侧空产出路径兜底。
        // 判据 = 裁剪后实际载荷（+64 JSON 脚手架）+ 输出预留（按裁剪前原始
        // 消息全量估算会误判超窗——1280 窗口 1B bundle 每轮误拒）。
        prepared?.selectedModel?.contextTokens?.let { ctxTokens ->
            val outputReserve = request.maxTokens ?: 512
            if (CapabilityRouter.onDeviceInputOverflows(
                    prepared.contentChars, outputReserve, ctxTokens
                )
            ) {
                throw OnDeviceContextOverflowException(
                    ctxTokens, prepared.contentChars + outputReserve + 64
                )
            }
        }
        // P1-6 流式契约：逐 delta 投递；零产出（无事件）走下方归因。
        val deltas = device.generateStream(promptJson, request.maxTokens ?: 512)
        for (d in deltas) {
            out.add(CloudTextDelta(d))
        }
        if (deltas.isEmpty()) {
            // 零产出归因（2026-10-30 真机实证）：端侧运行时失败 ≠ 装载失败——
            // 禁报笼统「空产出」，真因必须透出。I6 归因防护（2026-11-05）：归因时
            // 引擎非就绪 = 零产出不可信为模型缺陷——按会话死亡语义抛 EngineDied
            //（catch 无缝切云），禁记 zeroOutput（否则基础设施事件持久化成坏后端
            // 记忆，下轮无故跳开端侧）。引擎就绪时 status=null 禁拼进用户文案。
            val status = device.unavailableReason()
            val aware = device.lastFailureReason()
            if (status != null) {
                throw EngineDiedException("session not ready at empty-output attribution ($status)")
            }
            val why = aware ?: status ?: "空产出（模型未产出任何内容）"
            throw InferenceException("端侧生成失败（端侧引擎就绪）：$why")
        }
        out.add(CloudDone(finishReason = CloudFinishReason.stop))
        return out
    }

    /** EngineDied 收口时的坏后端记账（写入单点——零产出与 crash 两沿共用）。 */
    private fun recordBackendExcluded(selected: RouteProbes.ModelOption?, reason: BackendReason, diedReason: String = "") {
        if (reason == BackendReason.crash && evictionLifecycleDied(diedReason)) {
            // 归因过滤（2026-11-05）：在途被驱逐打断/数据面 EOF/装载未完成类可
            // 重试分码不是后端缺陷——记 crash 会把正常生命周期事件持久化成坏后端
            // 记忆，下轮无故跳开端侧。真进程死亡/看门狗/死锁类照记。
            return
        }
        // 生产面接 OnDeviceAssetManager.readDispatchProfile + 标 EXCLUDED（§7）。
    }

    companion object {
        /** 归因过滤单源（禁第二份过滤）：驱逐生命周期/外部终止码禁入端侧性能画像。 */
        fun evictionLifecycleDied(diedReason: String): Boolean {
            val r = diedReason.lowercase()
            return r.contains("session_aborted_by_eviction") ||
                r.contains("data plane eof") ||
                r.contains("session_loading") ||
                r.contains("session_epoch_mismatch") ||
                r.contains("session_model_mismatch") ||
                r.contains("preempted_by_host") ||
                r.contains("device_throttled") ||
                r.contains("caller_cancelled") ||
                r.contains("caller_died")
        }

        /** 端侧中断真因白话化（错误卡文案，禁裸露内部异常串；温控已摘除）。 */
        fun engineInterruptReason(e: EngineDiedException): String {
            val r = e.diedReason.lowercase()
            // K11：协作式打断未生效 = 等待窗口耗尽且在途生成可能仍在跑，不得
            // 表述为「已腾出/已打断」。
            if (r.contains("interrupt_not_effective") || r.contains("interrupt not effective")) {
                return "端侧算力正被占用，协作式打断未生效（算力尚未让出）"
            }
            if (r.contains("busy")) return "引擎正忙（上一轮尚未让出算力）"
            if (r.contains("session") || r.contains("loading")) return "端侧会话未就绪"
            return "引擎中断"
        }
    }
}
