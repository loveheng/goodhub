package com.zzh.goodhub.mcpbridge

import goodhub.core.mcp.McpNetworkException
import goodhub.core.mcp.StreamTransportResponse
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP 传输镜像（:app 桥层，native-migration §4.2 桥面落位）。
 *
 * 语义源 = lib/mcp/transport/mcp_transport.dart HttpTransport（逐位镜像）：
 * 纯传输——把已编码 JSON-RPC 请求体送到对端取回原始响应，不含协议语义；
 * 状态码语义由协议层（McpClientCore）裁决。Streamable HTTP：POST 单响应 +
 * POST/GET SSE 逐行流。Binder 传输对位随后续件落位。
 *
 * 执行面选型：HttpURLConnection（零新增依赖；Flutter 侧 package:http 为 Dart
 * 面，原生侧以平台栈承载）。
 */
class HttpTransportMirror(
    /** 如 `http://192.168.1.10:8765/mcp`。 */
    private val baseUrl: String,
    /** X-Api-Key（空则不带鉴权头）。 */
    private val apiKey: String? = null,
    /** 单请求超时毫秒（对位 Dart 侧调用方 timeout 责任面的执行载体）。 */
    private val timeoutMs: Int = 30_000,
) : TransportMirror {

    /** 本传输持有中的活动连接（sendStream/getStream 在途；close 强制断言面）。 */
    private val activeConns = java.util.Collections.synchronizedSet(mutableSetOf<HttpURLConnection>())

    private fun requestHeaders(): Map<String, String> {
        val h = mutableMapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json, text/event-stream",
        )
        if (!apiKey.isNullOrEmpty()) h["X-Api-Key"] = apiKey
        return h
    }

    private fun connect(method: String, acceptOverride: String? = null): HttpURLConnection {
        val conn = (URL(baseUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            for ((k, v) in requestHeaders()) setRequestProperty(k, v)
            acceptOverride?.let { setRequestProperty("Accept", it) }
        }
        activeConns.add(conn)
        return conn
    }

    private fun networkFailure(e: Exception): McpNetworkException = when (e) {
        is java.net.SocketTimeoutException -> McpNetworkException("transport timeout: $e")
        is java.io.IOException -> McpNetworkException("transport failed: ${e.message}")
        else -> McpNetworkException("transport failed: $e")
    }

    override fun send(body: String): SyncTransportResponse {
        val conn = connect("POST")
        return try {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val bodyText = if (code in 200..299) {
                conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } else {
                conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            }
            SyncTransportResponse(
                statusCode = code,
                contentType = conn.contentType ?: "",
                body = bodyText,
            )
        } catch (e: Exception) {
            throw networkFailure(e)
        } finally {
            activeConns.remove(conn)
            conn.disconnect()
        }
    }

    override fun sendStream(body: String): StreamTransportResponse {
        val conn = connect("POST")
        return try {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            StreamTransportResponse(
                statusCode = code,
                contentType = conn.contentType ?: "",
                lines = lines(conn, code),
            )
        } catch (e: Exception) {
            conn.disconnect()
            throw networkFailure(e)
        } finally {
            // 读毕（成功/异常）：连接不再归本传输持有——keep-alive 归平台。
            activeConns.remove(conn)
        }
    }

    /** 订阅通知下行通道（GET SSE）：server 主动帧经独立 GET 长连接推送。 */
    fun getStream(): StreamTransportResponse {
        val conn = connect("GET", acceptOverride = "text/event-stream")
        return try {
            val code = conn.responseCode
            if (code < 200 || code >= 300) {
                conn.disconnect()
                throw McpNetworkException("HTTP $code", statusCode = code)
            }
            StreamTransportResponse(
                statusCode = code,
                contentType = conn.contentType ?: "",
                lines = lines(conn, code),
            )
        } catch (e: McpNetworkException) {
            throw e
        } catch (e: Exception) {
            conn.disconnect()
            throw networkFailure(e)
        } finally {
            activeConns.remove(conn)
        }
    }

    private fun lines(conn: HttpURLConnection, code: Int): List<String> {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream ?: conn.inputStream
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readLines()
    }

    /**
     * 幂等关闭：强制断开本传输持有中的活动连接（SSE 长连接——阻塞读经
     * disconnect 以 IOException 返回）。keep-alive 池句柄归平台管理不可关
     * ——真实池释放随 OkHttp/专属 client 切换承接（挂账）。
     */
    override fun close() {
        activeConns.toList().forEach { c ->
            runCatching { c.disconnect() }
        }
        activeConns.clear()
    }
}
