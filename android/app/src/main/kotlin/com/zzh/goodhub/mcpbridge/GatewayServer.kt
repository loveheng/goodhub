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
     * 会话级执行器提供位（②③ 会话批）：入参 = 会话 id，出参 = 该会话绑定的
     * 执行链（私有槽位 + 会话豁免集随会话持久）。null = 回落 [executorProvider]
     * / [executor]（无会话语义，既有测试与单帧客户端零破坏）。
     * 宿主装配 = NativeShellActivity 按会话重建 buildGuardedChain。
     */
    private val sessionExecutorProvider: ((sessionId: String) -> ToolExecutor)? = null,
    /**
     * 会话级目录投影位（②③ 会话批）：入参 = 会话 id，出参 = 该会话可见目录
     * （连接级私有绑定使私有域进面）。null = 回落 [toolsProvider]。
     */
    private val sessionToolsProvider: ((sessionId: String) -> List<goodhub.core.tool.ToolSchemaMirror>)? = null,
    /**
     * 会话豁免集注入位（网关会话批）：调用方在 executorProvider 重建链时把本集
     * 传入 PermissionGateway（经 buildGuardedChain sharedSessionGrants）——「本网
     * 关会话记住该工具」作用域 = start→stop 生命周期；每请求重建链下实例自持
     * 豁免随请求即弃（T3.11 联调实证复选框落空）。stop 即清空（C7 会话终 = 豁免终）。
     */
    private val sharedSessionGrants: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet(),
    /**
     * initialize 应答的 serverInfo（② conformance 适配批）：null = 内置缺省
     * （name=goodhub-gateway / version=unknown，纯 JVM 测试无 BuildConfig 语境）。
     * 宿主装配传 BuildConfig 真版本——标准 MCP 客户端握手首帧即可读宿主身份。
     */
    private val serverInfo: Map<String, String>? = null,
    /**
     * 投影海关（策略投影批）：挂载快照提供位——initialize 期解析 `?policy=`
     * 绑定会话策略后，tools/list / tools/call 均按本位提供的 faces 现算投影。
     * null = 无策略投影输入（既有 shared-only 海关路径零破坏）。
     */
    private val projectionFacesProvider: (() -> ProjectionFilter.ServerFaces)? = null,
    /**
     * 系统工具 `gateway__list_servers` 目录源：宿主装配层从挂载快照现算
     * （id / tier / source / shared 数；不含凭据与端点——零隐私约束）。
     * null = 不暴露系统工具。
     */
    private val serverCatalogProvider: (() -> List<ServerCatalogEntry>)? = null,
) {

    private val gson = Gson()
    private val runningFlag = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    /**
     * 入站会话表（② conformance 适配批；语义基准 = Dart 时代 `McpGatewayServer`）：
     * initialize 下发 `Mcp-Session-Id`，后续请求带该头即复用该会话上下文。
     *
     * 会话承载**连接级私有绑定**（`use_server` 占槽写回）——这是 PC 链路
     * 「占槽跨请求持久」的载体（Dart 版同语义：连接级投影切换，**不改宿主槽位**，
     * 与「PC 不得改写宿主状态」同权限集合）。
     *
     * 兼容口径：未带会话头的请求按纯公共面处理（既有单帧 curl 客户端零破坏）；
     * 带会话头 = 该会话上下文生效（私有绑定 + 目录投影）。
     */
    private val sessions = java.util.concurrent.ConcurrentHashMap<String, GatewaySession>()

    /** 连接处理并发上限（④ 2026-12-21）：每连接一线程模型下防线程无界膨胀。 */
    private val handlerSlots = java.util.concurrent.Semaphore(16)

    val running: Boolean get() = runningFlag.get()
    val sessionGrants: MutableSet<String> get() = sharedSessionGrants
    var boundPort: Int = 0
        private set

    /**
     * 会话级私有绑定读取（②③ 装配口）：宿主在 sessionExecutorProvider 重建链时
     * 取本会话的占槽状态喂 buildGuardedChain sessionBound。
     * null = 该会话未占槽（纯公共面语义——**不回退宿主钉选**，与 Dart 版
     * 「连接级绑定不改宿主槽位」同语义）；id = 该私有域已占槽。
     */
    fun sessionBinding(sessionId: String): String? = sessions[sessionId]?.activePrivateServerId

    /**
     * 会话级豁免集派生（②③ 装配口）：「记住该工具」按会话隔离持久——
     * 禁跨会话提权（Dart 版安全上下文随连接派生同源，2026-10-17 P0-B 教训）。
     * 查无会话 = 空集（调用即非法会话，回落公共豁免语义）。
     */
    fun sessionGrantsFor(sessionId: String): MutableSet<String> =
        sessions[sessionId]?.grants ?: java.util.concurrent.ConcurrentHashMap.newKeySet()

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
                        // ④（2026-12-21 E2E 实证修复）：accept 线程此前串行处理连接——
                        // tools/call 同步执行（可能挂 Binder/云端调用）期间后续连接全部
                        // 排队，一次卡死即整网关僵死（LISTEN 存活、ping 超时、CLOSE_WAIT
                        // 堆积）。改每连接一线程：accept 循环只 accept，并发由
                        // handlerSlots 封顶（超限即时 503）。
                        val conn = ss.accept()
                        if (!handlerSlots.tryAcquire()) {
                            runCatching {
                                conn.getOutputStream().write(
                                    "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                                )
                            }
                            runCatching { conn.close() }
                            continue
                        }
                        Thread {
                            try {
                                handleConnection(conn, token)
                            } catch (e: Exception) {
                                if (runningFlag.get()) {
                                    System.err.println("[DEGRADE] gateway: 连接处理失败: $e")
                                }
                            } finally {
                                handlerSlots.release()
                                runCatching { conn.close() }
                            }
                        }.apply { isDaemon = true; name = "gateway-conn" }.start()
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
        sessions.clear() // ②③：连接级私有绑定随会话终——与 Dart 版 stop 清会话表同语义
    }

    /** 单连接处理：HTTP/1.1 极简面（单请求单响应，Connection: close）。 */
    private fun handleConnection(conn: Socket, token: String?) {
        conn.soTimeout = 30_000
        GatewayMetrics.onConnection()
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

        val resp = dispatch(requestLine, headers, body, token)
        val out = conn.getOutputStream()
        val bytes = resp.payload.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 ${resp.status}\r\n".toByteArray())
        out.write("Content-Type: application/json\r\n".toByteArray())
        if (resp.status.startsWith("401")) out.write("WWW-Authenticate: Bearer realm=goodhub-gateway\r\n".toByteArray())
        // ②：initialize 会话下发——标准 MCP 客户端后续请求须回带（Dart 版同语义）。
        resp.sessionId?.let { out.write("Mcp-Session-Id: $it\r\n".toByteArray()) }
        out.write("Content-Length: ${bytes.size}\r\n".toByteArray())
        out.write("Connection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    /** 分派结果：HTTP 状态 + JSON-RPC 体 + 会话 id（仅 initialize 下发非 null）。 */
    private class DispatchResult(val status: String, val payload: String, val sessionId: String? = null)

    /** JSON-RPC 分派（鉴权前置；方法面 = initialize + tools/call + tools/list + ping）。 */
    private fun dispatch(
        requestLine: String,
        headers: Map<String, String>,
        body: String,
        token: String?,
    ): DispatchResult {
        // Bearer 鉴权（无 token 启动 = 免鉴权显式逃生口）。
        if (!token.isNullOrBlank()) {
            val auth = headers["authorization"] ?: ""
            if (auth != "Bearer $token") {
                GatewayMetrics.onAuthFailure()
                return DispatchResult("401 Unauthorized", rpcError(null, -32001, "鉴权失败（Bearer token 不匹配）"))
            }
        }
        GatewayMetrics.onRequest()
        val rpc = runCatching { gson.fromJson(body, JsonObject::class.java) }.getOrNull()
            ?: return DispatchResult("400 Bad Request", rpcError(null, -32700, "JSON 解析失败"))
        val id = rpc.get("id")
        val method = rpc.get("method")?.asString ?: return DispatchResult("400 Bad Request", rpcError(id, -32600, "缺 method"))

        // ②：initialize 是唯一建会话入口（其余方法可选带会话头——兼容既有单帧客户端）。
        if (method == "initialize") {
            // 投影海关：URL query 策略解析（仅连接建立期；后续请求一律忽略 URL
            // 参数只读会话绑定策略——Dart 版同语义）。非法策略 Fail-Fast -32602。
            val policy = try {
                ProjectionPolicy.fromQuery(parseQuery(requestLine))
            } catch (e: IllegalArgumentException) {
                return DispatchResult("400 Bad Request", rpcError(id, -32602, e.message ?: "非法投影策略"))
            }
            val sid = newSessionId()
            val session = GatewaySession(sid)
            session.policy = policy
            // single 切入即绑定（2026-10-24 裁决）：指向任意已挂载服务都无条件绑定
            // 本连接 activePrivateServerId = target（私有目标放行防火墙 + 海关豁免）。
            // private 私有叠加同理：绑定即信任边界，目标私有域全量进面（§投影策略规范）。
            if (policy?.type == ProjectionPolicyType.SINGLE || policy?.type == ProjectionPolicyType.PRIVATE) {
                session.activePrivateServerId = policy.serverId
            }
            sessions[sid] = session
            pruneSessions()
            return DispatchResult(
                "200 OK",
                rpcResult(id, initializePayload(rpc.get("params")?.asJsonObject)),
                sessionId = sid,
            )
        }

        // 会话解析：带 Mcp-Session-Id 且命中会话表 = 该会话上下文生效；
        // 未带或未知 = 无会话（纯公共面语义，不破坏既有单帧调用）。
        val session = headers["mcp-session-id"]?.takeIf { it.isNotEmpty() }?.let { sessions[it] }
        session?.lastActivity = System.currentTimeMillis()

        return when (method) {
            // 规范握手第二步（client→server 通知）：无 result 体，202 语义以 200 空 result 承载。
            "notifications/initialized" -> DispatchResult("200 OK", rpcResult(id, "{}"))
            "ping" -> DispatchResult("200 OK", rpcResult(id, gson.toJsonTree(mapOf("pong" to true)).toString()))
            "tools/list" -> DispatchResult("200 OK", rpcResult(id, gson.toJson(toolsListPayload(session))))
            "tools/call" -> handleToolsCall(id, rpc.get("params")?.asJsonObject, session)
            else -> DispatchResult("200 OK", rpcError(id, -32601, "未知方法: $method"))
        }
    }

    /**
     * 会话 id 生成（②）：时间戳 + 安全随机段——免鉴权模式下纯计数可被局域网
     * 枚举猜测（Dart 版 A12 同口径，成本极低）。时间戳保留供排障可读。
     */
    private fun newSessionId(): String {
        val rand = Integer.toUnsignedString(sidRandom.nextInt(), 16).padStart(8, '0')
        return "gw-${System.currentTimeMillis()}-$rand"
    }

    private companion object {
        val sidRandom = java.security.SecureRandom()

        /** 系统工具名（gateway__ 命名空间，设计 SSOT = host-tools-gateway-export.md）。 */
        const val SYSTEM_LIST_SERVERS = "gateway__list_servers"
        const val SYSTEM_SELECT_PRIVATE = "gateway__select_private"

        /** 会话表上限（②）：LRU 防泄漏——超限按最后活跃时间淘汰最旧会话。 */
        const val MAX_SESSIONS = 256

        /** 会话闲置回收阈值（②，Dart 版 idleTimeout 同值）：10 分钟无活动即回收。 */
        const val SESSION_IDLE_TIMEOUT_MS = 10 * 60 * 1000L
    }

    /**
     * 会话表卫生（②）：闲置回收 + 超限 LRU 淘汰。每次建会话后调用，
     * 免无界增长（长连 PC 客户端会反复 initialize）。
     */
    private fun pruneSessions() {
        val now = System.currentTimeMillis()
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.lastActivity > SESSION_IDLE_TIMEOUT_MS) it.remove()
        }
        while (sessions.size > MAX_SESSIONS) {
            val oldest = sessions.entries.minByOrNull { e -> e.value.lastActivity } ?: break
            sessions.remove(oldest.key)
        }
    }

    /**
     * initialize 应答（② conformance 适配批）：协议版本原样回显请求值（缺省 =
     * [goodhub.core.mcp.MCP_PROTOCOL_VERSION]）+ capabilities.tools + serverInfo。
     * 网关是聚合 Server（tools 能力恒在场；prompts/resources 未对外承载 = 不声明，
     * 标准客户端按 capabilities 裁剪，缺省即降级——与 ServerCapabilities.parse 容错口径一致）。
     */
    private fun initializePayload(params: JsonObject?): String {
        val requested = params?.get("protocolVersion")?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isString
        }?.asString
        val info = serverInfo ?: mapOf("name" to "goodhub-gateway", "version" to "unknown")
        return gson.toJson(
            mapOf(
                "protocolVersion" to (requested ?: goodhub.core.mcp.MCP_PROTOCOL_VERSION),
                "capabilities" to mapOf("tools" to mapOf("listChanged" to false)),
                "serverInfo" to info,
            ),
        )
    }

    /** tools/list 投影（海关 F1.9：PC 投影只回 shared；未接线 = 恒空诚实降级）。
     *  ②③：会话在场走会话级投影位（连接级私有绑定使私有域进面）。
     *  投影海关批：initialize 绑定了策略的会话走四级投影管道
     *  （海关→防火墙→策略过滤→命名；single 剥前缀直出），并附系统工具——
     *  single 下 `gateway__select_private` 隐藏（已绑定，无需切换），其余档列出。 */
    private fun toolsListPayload(session: GatewaySession?): Map<String, List<Map<String, Any?>>> {
        val tools: List<Map<String, Any?>> = if (projectionFacesProvider != null) {
            val faces = projectionFacesProvider.invoke()
            val projected = ProjectionFilter.project(session?.policy, faces, session?.activePrivateServerId)
            projected.map { e ->
                mapOf(
                    "name" to e.schema.name,
                    "description" to e.schema.description,
                    "inputSchema" to (e.schema.parametersSchema?.let {
                        runCatching { JsonParser.parseString(it) }.getOrNull() ?: JsonObject()
                    } ?: JsonObject()),
                )
            } + systemToolSchemas(session)
        } else {
            val schemas = sessionToolsProvider?.invoke(session?.id ?: "") ?: toolsProvider?.invoke() ?: emptyList()
            schemas.map { s ->
                val schema: Any = s.parametersSchema?.let {
                    runCatching { JsonParser.parseString(it) }.getOrNull() ?: JsonObject()
                } ?: JsonObject()
                mapOf("name" to s.name, "description" to s.description, "inputSchema" to schema)
            }
        }
        return mapOf("tools" to tools)
    }

    /** tools/call：Guarded 链执行 → PII 出站遮蔽 → ops 审计 → JSON-RPC 结果。
     *  ②③：会话在场走会话级执行器（连接级私有绑定持久——占槽跨请求生效）。
     *  投影海关批：系统工具（gateway__ 命名空间）网关内自应答不经执行链；
     *  single 策略投影即调用边界——投影集外调用 -32602 策略级拒绝。 */
    private fun handleToolsCall(id: com.google.gson.JsonElement?, params: JsonObject?, session: GatewaySession?): DispatchResult {
        val name = params?.get("name")?.asString
            ?: return DispatchResult("400 Bad Request", rpcError(id, -32602, "缺 tools/call name"))
        val arguments = params.get("arguments")
        val argsJson = arguments?.toString() ?: "{}"

        // 系统工具（网关连接级）：先于执行链拦截（不占插件执行面）。
        if (name == SYSTEM_LIST_SERVERS) { GatewayMetrics.onToolCall(); return gatewayListServers(id, session) }
        if (name == SYSTEM_SELECT_PRIVATE) { GatewayMetrics.onToolCall(); return gatewaySelectPrivate(id, argsJson, session) }
        GatewayMetrics.onToolCall()

        // single 投影即调用边界：投影集外（他服务前缀 / 未投影私有工具 / 未知名）
        // 策略级拒绝；裸名经入站补齐映射为执行器全名（目标域前缀）。
        var callName = name
        val policy0 = session?.policy
        if (policy0?.type == ProjectionPolicyType.SINGLE && projectionFacesProvider != null) {
            val entries = ProjectionFilter.project(policy0, projectionFacesProvider.invoke(), session?.activePrivateServerId)
            callName = ProjectionFilter.resolveInbound(name, policy0, entries)
                ?: return DispatchResult("200 OK", rpcError(id, -32602, "single 投影边界：工具 $name 不在本连接投影集内（目标域 ${policy0.serverId}）"))
        }

        val started = System.currentTimeMillis()
        // 每请求消费执行器提供位（插件挂载批：快照换代即下轮生效；null = 固定链）。
        // ②③：会话在场优先会话级执行器——该会话的私有绑定 + 豁免集随会话持久。
        val activeExecutor = session?.let { sessionExecutorProvider?.invoke(it.id) }
            ?: executorProvider?.invoke() ?: executor
        val result = runCatching { activeExecutor.execute(goodhub.core.tool.AssembledToolCall(id = name, name = callName, argumentsJson = argsJson)) }
        val elapsed = System.currentTimeMillis() - started

        // ③：use_server 占槽写回会话（连接级私有绑定，不改宿主槽位）。
        if (name == goodhub.core.tool.DiscoveryExecutor.USE_SERVER && result.getOrNull()?.isError == false && session != null) {
            session.activePrivateServerId = parseUseServerTarget(argsJson)
        }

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
                DispatchResult("200 OK", rpcResult(id, payload))
            },
            onFailure = { e ->
                GatewayMetrics.onToolError()
                audit(name, false, e.message)
                DispatchResult("200 OK", rpcError(id, -32000, "工具执行异常: ${e.message}"))
            },
        )
    }

    /**
     * use_server 目标解析（③）：server_id → 会话绑定目标。语义与
     * ChatRunExecutorFactory.parseUseServerTarget 同源（"all" → 显式公共
     * null；缺 server_id → 兜底显式公共 ""；其余 = 占槽 id）——网关在
     * mcpbridge 模块，跨模块引 internal 不可见，故同语义内联（单源注释互指）。
     */
    private fun parseUseServerTarget(argumentsJson: String): String? {
        val args = runCatching { gson.fromJson(argumentsJson, JsonObject::class.java) }.getOrNull() ?: return ""
        val v = args.get("server_id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        return when {
            v == goodhub.core.tool.DiscoveryExecutor.USE_SERVER_ALL -> null // 清空槽位 = 显式公共
            v == null -> "" // 缺 server_id：兜底显式公共
            else -> v
        }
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

    /** 请求行 URL query 解析（仅键值对；值可省略 = ""；%XX 与 '+' 标准 URL 解码）。 */
    private fun parseQuery(requestLine: String): Map<String, String?> {
        val path = requestLine.substringAfter(" ").substringBefore(" ")
        val q = path.substringAfter("?", missingDelimiterValue = "")
        if (q.isEmpty()) return emptyMap()
        fun dec(v: String) = java.net.URLDecoder.decode(v, "UTF-8")
        return q.split("&").filter { it.isNotEmpty() }.associate {
            dec(it.substringBefore("=")) to dec(it.substringAfter("=", missingDelimiterValue = ""))
        }
    }

    /** 系统工具目录 schema（gateway__ 命名空间；单点 owner = 本类）。 */
    private fun systemToolSchemas(session: GatewaySession?): List<Map<String, Any?>> {
        val schemas = mutableListOf<Map<String, Any?>>()
        schemas += mapOf(
            "name" to SYSTEM_LIST_SERVERS,
            "description" to "列出网关当前已挂载的全部 MCP 服务（id/隐私级别/来源/只读工具数；不含凭据与服务内容）",
            "inputSchema" to emptyMap<String, Any?>(),
        )
        if (session?.policy?.type != ProjectionPolicyType.SINGLE) {
            schemas += mapOf(
                "name" to SYSTEM_SELECT_PRIVATE,
                "description" to "切换本连接投影策略：single（剥前缀裸名只看一服务）/ private（联邦面+私有叠加）/ full（联邦面）；只改本连接，不改宿主状态",
                "inputSchema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "policy" to mapOf("type" to "string", "enum" to listOf("single", "private", "full"), "description" to "目标策略；pruned 仅连接建立期可用"),
                        "server" to mapOf("type" to "string", "description" to "single/private 的目标服务 id"),
                        "scope" to mapOf("type" to "string", "description" to "旧参数兼容别名（=policy，优先级低）"),
                    ),
                ),
            )
        }
        return schemas
    }

    /** `gateway__list_servers`：实时现算挂载清单（无目录源 = 空列表诚实降级）。 */
    private fun gatewayListServers(id: com.google.gson.JsonElement?, session: GatewaySession?): DispatchResult {
        val entries = serverCatalogProvider?.invoke() ?: emptyList()
        val servers = entries.map {
            mapOf(
                "server_id" to it.id,
                "tier" to if (it.private) "private" else "public",
                "source" to it.source,
                "shared_tools" to it.sharedTools,
                "current" to (it.id == session?.activePrivateServerId),
                "policy_target" to (session?.policy?.serverId == it.id),
            )
        }
        val text = gson.toJson(mapOf("servers" to servers))
        return DispatchResult(
            "200 OK",
            rpcResult(id, gson.toJson(mapOf("content" to listOf(mapOf("type" to "text", "text" to text)), "isError" to false))),
        )
    }

    /** `gateway__select_private`：只改本连接投影策略与绑定（MO6 不碰宿主槽位机）。 */
    private fun gatewaySelectPrivate(id: com.google.gson.JsonElement?, argsJson: String, session: GatewaySession?): DispatchResult {
        session ?: return DispatchResult("200 OK", rpcError(id, -32602, "无会话：请先 initialize 获取 Mcp-Session-Id"))
        val args = runCatching { gson.fromJson(argsJson, JsonObject::class.java) }.getOrNull() ?: JsonObject()
        val policyKey = args.get("policy")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: args.get("scope")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: return DispatchResult("200 OK", rpcError(id, -32602, "缺 policy 参数（single|private|full）"))
        val server = args.get("server")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val tag = args.get("tag")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val policy = ProjectionPolicy.parse(policyKey, server, tag)
        if (policyKey == "pruned" || policy?.type == ProjectionPolicyType.PRUNED) {
            // pruned 连接内拒绝（tag 只在建立期可用——可自纠话术指向 policy=single）。
            return DispatchResult(
                "200 OK",
                rpcError(id, -32602, "pruned 仅连接建立期可用（?policy=pruned&tag=…）：连接内切换请改用 policy=single（单一服务收敛）或 full（联邦面）"),
            )
        }
        policy ?: return DispatchResult("200 OK", rpcError(id, -32602, "非法策略: $policyKey（合法 = single|private|full，single/private 需配 server=）"))
        // private 限私有服务；single 允许任意已挂载服务（通用收敛语义）。
        if (policy.type == ProjectionPolicyType.PRIVATE) {
            val snapshot = projectionFacesProvider?.invoke()
            if (snapshot != null && policy.serverId !in snapshot.privateServerIds) {
                return DispatchResult("200 OK", rpcError(id, -32602, "policy=private 的目标须为私有服务：${policy.serverId} 不是私有域"))
            }
        }
        session.policy = policy
        if (policy.type == ProjectionPolicyType.SINGLE) session.activePrivateServerId = policy.serverId
        if (policy.type == ProjectionPolicyType.FULL) session.activePrivateServerId = null
        val note = gson.toJson(
            mapOf("ok" to true, "policy" to policy.type.name.lowercase(), "server" to policy.serverId, "note" to "本轮即可调用新投影集内工具"),
        )
        return DispatchResult(
            "200 OK",
            rpcResult(id, gson.toJson(mapOf("content" to listOf(mapOf("type" to "text", "text" to note)), "isError" to false))),
        )
    }
}

/** 系统工具 `gateway__list_servers` 目录条目（宿主装配层从挂载快照现算）。 */
data class ServerCatalogEntry(
    val id: String,
    /** true = 私有域（本地插件恒私有；远程端点按 tier）。 */
    val private: Boolean,
    /** shared 声明工具数（目录只给计数，不给工具内容）。 */
    val sharedTools: Int,
    /** 来源标注（local-plugin / endpoint 等；仅标注不作维度）。 */
    val source: String,
)

/**
 * 网关自观测计数器（可观测性批）：连接/请求/鉴权拒绝/工具调用单调累加，
 * 调试桥 `gateway_metrics` 动作读取——网关僵死类故障（12-21 accept 线程事故）
 * 不再只能靠外部 ping 兜底。进程级单例（网关生产恒单例；测试用 [reset] 隔离）。
 */
object GatewayMetrics {
    private val connections = java.util.concurrent.atomic.AtomicLong()
    private val requests = java.util.concurrent.atomic.AtomicLong()
    private val authFailures = java.util.concurrent.atomic.AtomicLong()
    private val toolCalls = java.util.concurrent.atomic.AtomicLong()
    private val toolErrors = java.util.concurrent.atomic.AtomicLong()

    fun onConnection() { connections.incrementAndGet() }
    fun onRequest() { requests.incrementAndGet() }
    fun onAuthFailure() { authFailures.incrementAndGet() }
    fun onToolCall() { toolCalls.incrementAndGet() }
    fun onToolError() { toolErrors.incrementAndGet() }

    fun snapshot(): Map<String, Long> = mapOf(
        "connections" to connections.get(),
        "requests" to requests.get(),
        "auth_failures" to authFailures.get(),
        "tool_calls" to toolCalls.get(),
        "tool_errors" to toolErrors.get(),
    )

    /** 测试隔离用（生产勿调）。 */
    fun reset() {
        connections.set(0); requests.set(0); authFailures.set(0); toolCalls.set(0); toolErrors.set(0)
    }
}

/**
 * 入站会话条目（sid → 连接级上下文；② conformance 适配批）。
 *
 * - [activePrivateServerId]：连接级私有绑定（`use_server` 占槽写回）。
 *   null = 未绑定（纯公共面）；`""` = 显式公共；id = 该私有域已占槽。
 * - [grants]：本会话工具豁免集（「记住该工具」跨请求持久，per-session 隔离——
 *   与 Dart 版安全上下文随连接派生同源，禁跨会话提权）。
 */
private class GatewaySession(val id: String) {
    @Volatile
    var activePrivateServerId: String? = null

    /** 投影海关：initialize 期绑定的策略（null = 未绑定，按 full 语义求值）。 */
    @Volatile
    var policy: ProjectionPolicy? = null

    @Volatile
    var lastActivity: Long = System.currentTimeMillis()

    val grants: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
}
