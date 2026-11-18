package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudDone
import goodhub.core.cloud.CloudHttpException
import goodhub.core.cloud.CloudProtocolException
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.cloud.CloudTextDelta
import goodhub.core.cloud.CloudToolCallDelta

/** 端侧腿契约最小面（恢复切端复用；thunk 断装配互引环——云腿恢复切端 ↔ 端腿失败切云）。 */
interface DeviceLegFace {
    fun send(request: CloudChatRequest, reason: String): List<CloudStreamEvent>
}

/**
 * 混合引擎云腿（语义源 lib/coordinator/hybrid_cloud_leg.dart，S3 拆分件，
 * 契约逐位镜像；native-migration P3｜2b 路由件族切片四）。
 *
 * 云端发送 + 恢复逻辑随腿走：云失败 → 切端是本腿职责（跨腿的「端失败 → 切云」
 * 在 DeviceLeg，两者不做装饰器互包）。
 *
 * 降级判据分类（逐类镜像）：
 * - TimeoutException / CloudNetworkException / 其他裸 Exception → 计入传输超时
 *   降级判据 + 当次端侧兜底（产出优先）；无兜底时：裸 Exception 包装为
 *   CloudNetworkException 上抛（UI 白话卡给「连不上推理服务」），其余 rethrow；
 * - CloudHttpException 仅 5xx/429 计入降级判据；401/403 客户端侧错误不降级
 *   （换端侧也治不了坏 Key），但当次仍端侧兜底（产出优先）；
 * - 空产出（流干净完成零可见内容）与协议违规是设计上直露的结论性失败——
 *   原样上抛不进兜底；空产出有兜底时走端侧（产出优先）。
 */
class CloudLeg(
    private val controller: DegradationControllerMirror,
    private val deviceLegOf: () -> DeviceLegFace,
) {
    /** 降级控制器镜像面（Dart DegradationController 消费的三报告 + 双超时常量）。 */
    interface DegradationControllerMirror {
        fun reportSuccess()
        fun reportTransportTimeout()
        fun reportServerError(statusCode: Int)
        val firstTokenTimeoutMs: Long
        val interEventGapTimeoutMs: Long
        fun shouldUseCloud(): Boolean
    }

    /** 云腿发送编排（流内事件原样转发 + 异常分类处置；看门狗由宿主侧承载）。 */
    fun send(
        cloud: CloudLlmEngineFace,
        request: CloudChatRequest,
        allowDeviceFallback: Boolean,
        onActivity: (() -> Unit)? = null,
    ): List<CloudStreamEvent> = try {
        val events = cloud.send(request, onActivity).toList()
        controller.reportSuccess()
        // T7 实测：流式契约干净完成但零可见产出——产出优先语义下走端侧兜底；
        // 无兜底（带工具）显式暴露，禁静默空产出。可见产出 = 正文/工具增量
        // （Done 是收尾标记不计——推理型模型可把 max_tokens 烧在思维链）。
        val sawOutput = events.any { it is CloudTextDelta || it is CloudToolCallDelta }
        if (!sawOutput) {
            if (allowDeviceFallback) {
                return deviceLegOf().send(request, reason = "云端空产出（流完成但零可见内容）")
            }
            throw InferenceException("云端空产出（流完成但零可见内容/工具调用）")
        }
        events
    } catch (e: CloudHttpException) {
        // 仅 5xx/429 计入降级判据；401/403 客户端侧错误不降级（换端侧也治不了坏 Key），
        // 但当次请求仍端侧兜底（产出优先）。
        controller.reportServerError(e.statusCode ?: 0)
        if (allowDeviceFallback) {
            return deviceLegOf().send(request, reason = "云端 HTTP ${e.statusCode ?: "流内错误"}")
        }
        throw e
    } catch (e: CloudNetworkException) {
        controller.reportTransportTimeout()
        if (allowDeviceFallback) {
            return deviceLegOf().send(request, reason = "云端连接失败/超时")
        }
        throw e
    } catch (e: Exception) {
        // 语义排除：空产出与协议违规是设计上直露的结论性失败，原样上抛不进兜底；
        // 其余未映射裸异常按传输中断收口（2026-10-21 真机实测教训），禁静默吞。
        if (e is InferenceException || e is CloudProtocolException) throw e
        controller.reportTransportTimeout()
        if (allowDeviceFallback) {
            return deviceLegOf().send(request, reason = "云端流异常中断: $e")
        }
        throw CloudNetworkException("云端流异常中断: $e")
    }

    /** 传输中断/超时类入口（看门狗触发与网络异常共用同一降级判据链）。 */
    fun sendWithTransportFailure(
        request: CloudChatRequest,
        allowDeviceFallback: Boolean,
        reason: String,
    ): List<CloudStreamEvent> {
        controller.reportTransportTimeout()
        if (allowDeviceFallback) {
            return deviceLegOf().send(request, reason = reason)
        }
        throw CloudNetworkException(reason)
    }
}

/** 推理失败域基类镜像（Dart InferenceException 族；UI 错误卡按该族白话化）。 */
open class InferenceException(message: String) : Exception(message)

/** 云端网络异常（传输层中断/超时收口形态）。 */
class CloudNetworkException(message: String) : Exception(message)
