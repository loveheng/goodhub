package com.zzh.goodhub.ui.chat

import goodhub.core.mcp.McpException
import goodhub.core.mcp.TurnWallExceeded
import goodhub.core.pii.PiiMaskException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 错误文案白话翻译（对位 lib/ui/error_copy.dart，ux-hardening P0-2）：
 * 领域异常 → 用户可读的「标题 + 建议」。纯函数集中收敛 UI copy——单测直测映射，
 * 页面只负责渲染；原始异常始终随错误卡留痕（可复制），翻译不吞信息。
 *
 * 覆盖云端推理 / 端侧混合推理 / 安全与摘要管线 / MCP 协议层 + 传输层超时与
 * 网络异常；未命中走通用兜底。文案口径：标题说清「发生了什么」，建议只给
 * 「下一步做什么」，不暴露引擎/端点/协议内部名词。
 */

/** 翻译产物：标题（一句话）+ 建议（下一步）。 */
data class ErrorCopy(val title: String, val advice: String)

/** 云端 HTTP 异常（CloudHttpException 最小镜像；statusCode null = 流内 error 事件）。 */
class CloudHttpException(val statusCode: Int?) : Exception("cloud http $statusCode")

/** 云端网络异常（CloudNetworkException 最小镜像）。 */
class CloudNetworkException(cause: Throwable) : Exception(cause)

/** 云端协议异常（CloudProtocolException 最小镜像）。 */
class CloudProtocolException(cause: Throwable) : Exception(cause)

/** 异常 → 白话文案。类型未命中时兜底（保原始异常留痕由调用方负责）。 */
fun humanizeError(error: Throwable): ErrorCopy = when (error) {
    // —— 云端推理（CloudLlmException 族）——
    is CloudHttpException -> {
        // 流内 error 事件无状态码（null）→ 通用云端错误；有码才谈分流。
        val code = error.statusCode
        when {
            code == null -> ErrorCopy(
                "推理服务返回了错误",
                "重试；持续失败可到设置页检查端点配置",
            )
            code == 401 || code == 403 -> ErrorCopy(
                "推理服务拒绝了访问凭证",
                "到设置页检查该端点的 API Key 是否有效，然后重试",
            )
            code == 429 -> ErrorCopy("请求太频繁，被服务方限流", "等一分钟左右再重试")
            code >= 500 -> ErrorCopy(
                "推理服务暂时不可用（$code）",
                "对方服务在故障中，稍后重试；持续失败可在设置页换一个端点",
            )
            else -> ErrorCopy(
                "推理服务返回了错误",
                "重试；持续失败可到设置页检查端点配置",
            )
        }
    }
    is CloudNetworkException -> ErrorCopy(
        "连不上推理服务",
        "检查网络连接与端点地址是否可达，然后重试",
    )
    is CloudProtocolException -> ErrorCopy(
        "推理服务的响应不符合协议",
        "重试；持续失败请更新应用或联系服务提供方",
    )

    // —— 端侧/混合推理（InferenceException 族：message 子串精确匹配自有抛出点）——
    else -> {
        val msg = error.message ?: ""
        when {
            msg.contains("用户选择终止") -> ErrorCopy(
                "任务已在步数墙处终止",
                "可重新发送任务继续；把任务拆小更易一次完成",
            )
            msg.contains("步数墙触发") -> ErrorCopy(
                "工具调用步数已达上限",
                "重试，或把任务拆成更小的几步",
            )
            else -> fallback(error)
        }
    }
}

/** 兜底分支：安全与摘要管线 / MCP 协议层 / 传输层 / 通用（不猜，交给留痕的原始异常）。 */
private fun fallback(error: Throwable): ErrorCopy = when (error) {
    // —— 安全与摘要管线（coordinator 抛出，UI 消费）——
    is PiiSendBlockedException -> ErrorCopy(
        "含敏感信息的发送已被拦截",
        "按围栏拦截卡的选择操作，或修改内容后重试",
    )
    is PiiMaskException -> ErrorCopy(
        "敏感信息处理失败",
        "重试；持续失败可新建会话避开当前上下文",
    )
    is SummarizeExceptionUi -> ErrorCopy(
        "上下文摘要失败",
        "重试；可新建会话减轻上下文负担",
    )

    // —— MCP 协议层（mcp_error.dart）——
    is TurnWallExceeded -> ErrorCopy(
        "工具调用步数已达上限",
        "重试，或把任务拆成更小的几步",
    )
    is McpExceptionUi -> ErrorCopy(
        "MCP 服务通信失败",
        "到设置页检查服务端点状态，然后重试",
    )

    // —— 传输层（按异常形态识别），未命中走通用兜底 ——
    else -> transportOrGeneric(error)
}

/** 传输层识别（超时/断连/HTTP 形态），未命中走通用兜底。 */
private fun transportOrGeneric(error: Throwable): ErrorCopy = when {
    error is SocketTimeoutException || error.cause is SocketTimeoutException ->
        ErrorCopy("等待响应超时", "检查网络后重试")
    error is UnknownHostException || error.cause is UnknownHostException ->
        ErrorCopy("网络不通", "检查网络连接后重试")
    error is IOException ->
        ErrorCopy("网络请求失败", "检查网络后重试")
    else -> ErrorCopy(
        "任务意外中断",
        "重试；若反复出现可反馈（错误详情可复制）",
    )
}

/** MCP 服务通信异常（McpException 最小镜像，聊天批⑥编排桥接线后归一）。 */
class McpExceptionUi(cause: Throwable) : Exception(cause)

/** 围栏发送拦截（PiiSendBlockedException 最小镜像；:core PiiFence 落位后归一）。 */
class PiiSendBlockedException(cause: Throwable) : Exception(cause)

/** 上下文摘要失败（SummarizeException 最小镜像；:core 摘要管线落位后归一）。 */
class SummarizeExceptionUi(cause: Throwable) : Exception(cause)
