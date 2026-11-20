package com.zzh.goodhub.ui.chat

import goodhub.core.mcp.TurnWallExceeded
import goodhub.core.pii.PiiMaskException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 错误文案白话翻译单测（ux-hardening P0-2 映射契约）：领域异常 → 标题+建议
 * 逐族断言；未命中走通用兜底（不猜，原始异常留痕由调用方负责）。
 */
class ErrorCopyTest {

    // —— 云端推理族 ——

    @Test
    fun http_null状态码走通用云端文案() {
        val c = humanizeError(CloudHttpException(null))
        assertEquals("推理服务返回了错误", c.title)
    }

    @Test
    fun http_401_403凭证文案() {
        assertEquals("推理服务拒绝了访问凭证", humanizeError(CloudHttpException(401)).title)
        assertEquals("推理服务拒绝了访问凭证", humanizeError(CloudHttpException(403)).title)
    }

    @Test
    fun http_429限流文案() {
        val c = humanizeError(CloudHttpException(429))
        assertEquals("请求太频繁，被服务方限流", c.title)
        assertTrue(c.advice.contains("重试"))
    }

    @Test
    fun http_5xx带状态码的暂不可用文案() {
        val c = humanizeError(CloudHttpException(503))
        assertEquals("推理服务暂时不可用（503）", c.title)
    }

    @Test
    fun http_其他4xx走通用云端文案() {
        assertEquals("推理服务返回了错误", humanizeError(CloudHttpException(400)).title)
    }

    @Test
    fun 网络与协议异常文案() {
        assertEquals("连不上推理服务", humanizeError(CloudNetworkException(IOException("x"))).title)
        assertEquals("推理服务的响应不符合协议", humanizeError(CloudProtocolException(IllegalStateException("x"))).title)
    }

    // —— InferenceException 族（message 子串匹配自有抛出点）——

    @Test
    fun 用户终止与步数墙文案() {
        assertEquals("任务已在步数墙处终止", humanizeError(IllegalStateException("用户选择终止: turn=5")).title)
        assertEquals("工具调用步数已达上限", humanizeError(IllegalStateException("步数墙触发 maxTurns=8")).title)
    }

    // —— 安全与摘要管线 ——

    @Test
    fun pii与摘要异常文案() {
        assertEquals("敏感信息处理失败", humanizeError(PiiMaskException("mask fail")).title)
        assertEquals("上下文摘要失败", humanizeError(SummarizeExceptionUi(RuntimeException("x"))).title)
        assertEquals("含敏感信息的发送已被拦截", humanizeError(PiiSendBlockedException(RuntimeException("x"))).title)
    }

    // —— MCP 协议层 ——

    @Test
    fun 步数墙与mcp通信文案() {
        assertEquals("工具调用步数已达上限", humanizeError(TurnWallExceeded("wall")).title)
        assertEquals("MCP 服务通信失败", humanizeError(McpExceptionUi(RuntimeException("x"))).title)
    }

    // —— 传输层形态识别 + 通用兜底 ——

    @Test
    fun 传输层按异常形态识别() {
        assertEquals("等待响应超时", humanizeError(SocketTimeoutException("t")).title)
        assertEquals("网络不通", humanizeError(UnknownHostException("h")).title)
        assertEquals("网络请求失败", humanizeError(IOException("io")).title)
    }

    @Test
    fun 云端网络异常优先于cause链形态() {
        // when 分支顺序契约：CloudNetworkException 先于传输层 cause 链识别命中。
        assertEquals("连不上推理服务", humanizeError(CloudNetworkException(SocketTimeoutException("t"))).title)
    }

    @Test
    fun 未命中走通用兜底() {
        val c = humanizeError(IllegalStateException("未知形态"))
        assertEquals("任务意外中断", c.title)
        assertTrue(c.advice.contains("重试"))
    }
}
