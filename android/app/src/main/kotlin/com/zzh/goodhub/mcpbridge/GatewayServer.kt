package com.zzh.goodhub.mcpbridge

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.JsonObject
import goodhub.core.tool.ToolExecutor
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PC 网关服务面（网关D：pending-confirm #29/1 原生化；语义源 lib
 * gateway_security 服务端段——Streamable HTTP / tools/call 入口 / Bearer
 * 鉴权 / PII 出站遮蔽 / ops 审计）。
 *
 * - **鉴权**：Authorization: Bearer <token> 恒等校验（无 token 启动 = 免鉴权
 *   显式逃生口，Dart 同口径）；失配 401 JSON-RPC error；
 * - **tools/call**：经 Guarded 链执行（PC 路恒全屏呼叫——AppGateDelegate
 *   foreground=false），出站文本过 [PiiFence.redactSync]（fail-closed 遮蔽），
 *   审计走 memoryStore ops.log（server=pc-gateway）；
 * - **线程模型**：accept 单线程循环 + 逐连接同步处理（PC 单调用方语义），
 *   stop() 关 socket + 置位退出。
 */
class GatewayServer(
    private val executor: ToolExecutor,
    private val audit: (tool: String, ok: Boolean, error: String?) -> Unit,
    private val knownMasks: () -> Map<String, String> = { emptyMap() },
    /** 执行器提供位（插件挂载批：每请求消费运行时快照重建链；null = 固定执行器）。 */
    private val executorProvider: (() -> ToolExecutor)? = null,
    /** tools/list 投影位（插件挂载批：海关 F1.9 只回 shared；null = 恒空诚实降级）。 */
    private val toolsProvider: (() -> List<goodhub.core.tool.ToolSchemaMirror>)? = null,
    /**
     * 会话豁免集注入位（网关会话批）：调用方在 executorProvider 重建链时把本集
     * 传入 PermissionGateway（经 buildGuardedChain sharedSessionGrants）——「本网
     * 关会话记住该工具」作用域 = start→stop 生命周期；每请求重建链下实例自持
     * 豁免随请求即弃（T3.11 联调实证复选框落空）。stop 即清空（C7 会话终 = 豁免终）。
     */
    private val sharedSessionGrants: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet(),
) {

    private val gson = Gson()
    private val runningFlag = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    val running: Boolean get() = runningFlag.get()
    val sessionGrants: MutableSet<String> get() = sharedSessionGrants
    var boundPort: Int = 0
        private set

    /** 启动（阻塞 accept 跑独立线程；端口占用/IO 异常 DEGRADE 留痕返 false）。 */
    fun start(port: Int, token: String?): Boolean {
        if (runningFlag.get()) return true
        return try {
            val ss = ServerSocket(port)
            serverSocket = ss
            boundPort = ss.localPort
            runningFlag.set(true)
            acceptThread = Thread {
                while (runningFlag.get()) {
                    try {
                        ss.accept().use { conn -> handleConnection(conn, token) }
                    } catch (e: Exception) {
                        if (runningFlag.get()) {
                            System.err.println("[DEGRADE] gateway: 连接处理失败: $e")
                        }
                    }
                }
            }.apply { isDaemon = true; name = "gateway-accept"; start() }
            true
        } catch (e: Exception) {
            System.err.println("[DEGRADE] gateway: 启动失败 port=$port: $e")
            stop()
            false
        }
    }

    fun stop() {
        runningFlag.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        sharedSessionGrants.clear() // C7：网关会话终 = 豁免终（不跨 stop 存活）
    }

    /** 单连接处理：HTTP/1.1 极简面（单请求单响应，Connection: close）。 */
    private fun handleConnection(conn: Socket, token: String?) {
        conn.soTimeout = 30_000
        val ins = conn.getInputStream()
        // 头段按 ASCII 逐字节读（HTTP 规范头恒 ASCII）；body 按 content-length
        // **字节**读后整段 UTF-8 解码——旧实现经 InputStreamReader 按「字符」凑
        // 字节数，多字节 UTF-8 体（中文参数）恒差读 → 30s soTimeout 杀连接
        // （PC 侧 curl exit 52，T3.11 联调实证）。
        fun readLineRaw(): String? {
            val sb = StringBuilder()
            while (true) {
                val c = ins.read()
                if (c < 0) return if (sb.isEmpty()) null else sb.toString()
                if (c == '\r'.code) continue
                if (c == '\n'.code) return sb.toString()
                sb.append(c.toChar())
            }
        }
        val requestLine = readLineRaw() ?: return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLineRaw() ?: break
            if (line.isBlank()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = ins.read(buf, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            String(buf, 0, read, Charsets.UTF_8)
        } else ""

        val (status, payload) = dispatch(requestLine, headers, body, token)
        val out = conn.getOutputStream()
        val bytes = payload.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 $status\r\n".toByteArray())
        out.write("Content-Type: application/json\r\n".toByteArray())
        if (status.startsWith("401")) out.write("WWW-Authenticate: Bearer realm=goodhub-gateway\r\n".toByteArray())
        out.write("Content-Length: ${bytes.size}\r\n".toByteArray())
        out.write("Connection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    /** JSON-RPC 分派（鉴权前置；方法面 = tools/call + tools/list + ping）。 */
    private fun dispatch(
        requestLine: String,
        headers: Map<String, String>,
        body: String,
        token: String?,
    ): Pair<String, String> {
        // Bearer 鉴权（无 token 启动 = 免鉴权显式逃生口）。
        if (!token.isNullOrBlank()) {
            val auth = headers["authorization"] ?: ""
            if (auth != "Bearer $token") {
                return "401 Unauthorized" to rpcError(null, -32001, "鉴权失败（Bearer token 不匹配）")
            }
        }
        val rpc = runCatching { gson.fromJson(body, JsonObject::class.java) }.getOrNull()
            ?: return "400 Bad Request" to rpcError(null, -32700, "JSON 解析失败")
        val id = rpc.get("id")
        val method = rpc.get("method")?.asString ?: return "400 Bad Request" to rpcError(id, -32600, "缺 method")

        return when (method) {
            "ping" -> "200 OK" to rpcResult(id, gson.toJsonTree(mapOf("pong" to true)).toString())
            "tools/list" -> "200 OK" to rpcResult(id, gson.toJson(toolsListPayload()))
            "tools/call" -> handleToolsCall(id, rpc.get("params")?.asJsonObject)
            else -> "200 OK" to rpcError(id, -32601, "未知方法: $method")
        }
    }

    /** tools/list 投影（海关 F1.9：PC 投影只回 shared；未接线 = 恒空诚实降级）。 */
    private fun toolsListPayload(): Map<String, List<Map<String, Any?>>> {
        val schemas = toolsProvider?.invoke() ?: emptyList()
        val tools = schemas.map { s ->
            val schema: Any = s.parametersSchema?.let {
                runCatching { JsonParser.parseString(it) }.getOrNull() ?: JsonObject()
            } ?: JsonObject()
            mapOf("name" to s.name, "description" to s.description, "inputSchema" to schema)
        }
        return mapOf("tools" to tools)
    }

    /** tools/call：Guarded 链执行 → PII 出站遮蔽 → ops 审计 → JSON-RPC 结果。 */
    private fun handleToolsCall(id: com.google.gson.JsonElement?, params: JsonObject?): Pair<String, String> {
        val name = params?.get("name")?.asString
            ?: return "400 Bad Request" to rpcError(id, -32602, "缺 tools/call name")
        val arguments = params.get("arguments")
        val argsJson = arguments?.toString() ?: "{}"

        val started = System.currentTimeMillis()
        // 每请求消费执行器提供位（插件挂载批：快照换代即下轮生效；null = 固定链）。
        val activeExecutor = executorProvider?.invoke() ?: executor
        val result = runCatching { activeExecutor.execute(goodhub.core.tool.AssembledToolCall(id = name, name = name, argumentsJson = argsJson)) }
        val elapsed = System.currentTimeMillis() - started

        return result.fold(
            onSuccess = { r ->
                // PII 出站遮蔽（fail-closed）：结果文本过栅栏后外发。
                val outbound = PiiFence.redactSync(r.content, knownMasks())
                audit(name, !r.isError, if (r.isError) r.content.take(160) else null)
                System.out.println(
                    "[AUDIT] pc-gateway tool=$name ok=${!r.isError} ms=$elapsed masked=${outbound.maskedCount}",
                )
                val payload = gson.toJson(
                    mapOf(
                        "content" to listOf(mapOf("type" to "text", "text" to outbound.text)),
                        "isError" to r.isError,
                    ),
                )
                "200 OK" to rpcResult(id, payload)
            },
            onFailure = { e ->
                audit(name, false, e.message)
                "200 OK" to rpcError(id, -32000, "工具执行异常: ${e.message}")
            },
        )
    }

    private fun rpcResult(id: com.google.gson.JsonElement?, result: String): String =
        """{"jsonrpc":"2.0","id":${id ?: "null"},"result":$result}"""

    private fun rpcError(id: com.google.gson.JsonElement?, code: Int, message: String): String =
        gson.toJson(
            mapOf(
                "jsonrpc" to "2.0",
                "id" to (id ?: null),
                "error" to mapOf("code" to code, "message" to message),
            ),
        )
}
