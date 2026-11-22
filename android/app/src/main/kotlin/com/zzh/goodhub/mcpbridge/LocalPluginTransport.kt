package com.zzh.goodhub.mcpbridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import goodhub.core.mcp.McpNetworkException
import goodhub.core.mcp.McpRpcException
import goodhub.core.mcp.StreamTransportResponse
import goodhub.core.mcp.SyncTransportResponse
import goodhub.core.mcp.TransportMirror
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * AIDL 通道最小面（JVM 测试注入位；生产 = [AidlBinderOps] 经 `IMcpChannel.Stub`）。
 * 语义 = 契约仓 IMcpChannel：call 同步 JSON-RPC + answerReverse oneway 回程。
 */
interface McpChannelFace {
    fun call(requestJson: String): String
    fun answerReverse(responseJson: String)
}

/**
 * 平台 Binder 操作面（连接建立抽象；生产 = bindService + AIDL，JVM 测试 = fake）。
 * [bind] 异步：onEvent 注册事件回调面；onReady 连接就绪（registerCallback 已完成）；
 * onDisconnected = 对端死亡/系统断开/bindService 失败（传输层据此 markDead）。
 */
interface BinderOps {
    fun bind(
        onEvent: (String) -> Unit,
        onReady: (McpChannelFace) -> Unit,
        onDisconnected: () -> Unit,
    )

    fun unbind()
}

/**
 * 本地插件 Binder 传输（native-migration 插件挂载批；语义源 pre-p5-dart-archive
 * `BinderTransport.HostTransport` + `binder_transport.dart`，契约逐位镜像）。
 *
 * 镜像契约：
 * - 连接状态机 IDLE→CONNECTING→READY→DEAD + 挂起请求队列；首个 send 触发
 *   bind（BIND_AUTO_CREATE 由生产 BinderOps 承载），CONNECTING 期间请求入队
 *   不重复 bind；冷启动 5s 超时向上抛错（不静默吞）；DEAD→下次 send 自动 rebind；
 * - `>5s` 长任务 `_async` 占位（§1.2.2）：call 先回 `{"result":{"_async":true}}`，
 *   真实终帧经 onEvent 同 id 送达——send/sendStream 挂起等待终帧（120s idle
 *   兜底防悬挂），严禁把占位帧当结果上抛；
 * - onEvent 路由三分：`notifications/progress` → 在途 sendStream 按
 *   progressToken 过滤消费；带 id 带 method → 反向请求（reverseHandler 应答，
 *   经 answerReverse 回程；null handler = -32601 拒绝）；带 id 无 method →
 *   终帧唤醒等待方；其余无 id 通知 → [onServerNotification] 分发；
 * - 死亡收敛（D18/秒级）：markDead → 挂起队列秒级失败 + `_async` 终帧等待
 *   全部 McpNetworkException 收敛（拒绝 120s 干等）+ [onTransportDied] 通告；
 * - 断连自愈：DEAD 后指数退避重连（1s→60s 封顶；closedByOwner 终止）；
 * - 线程纪律：call 离主线程（§1.2.3 ANR 红线，本件自带执行池）；传输层失败
 *   抛 McpNetworkException/RuntimeException 上抛，**不伪装成 JSON-RPC error 帧**。
 */
class LocalPluginTransport(
    /** 区分多插件的标识（local:<pkg>_<serverId>，与宿主 transports Map 对齐）。 */
    val transportId: String,
    private val binderOps: BinderOps,
    /** 反向请求处理器（server→client 带 id 帧）；null = -32601 拒绝。 */
    var reverseHandler: ((method: String, id: String, params: JsonElement?) -> JsonObject?)? = null,
    /** server 主动通知分发位（无 id 非 progress 帧，如 notifications/resources/updated）。 */
    var onServerNotification: ((method: String, params: JsonElement?) -> Unit)? = null,
    /** 传输死亡通告（binderDied；运行时/连接层消费）。 */
    var onTransportDied: (() -> Unit)? = null,
    /** 冷启动超时（§9.1；CONNECTING 超时才抛错）。 */
    private val coldStartTimeoutMs: Long = 5_000,
    /** `_async` 终帧 idle 超时（义务①防悬挂兜底；宽松覆盖慢工具与进度流）。 */
    private val asyncTerminalTimeoutMs: Long = 120_000,
    /** 断连重连退避基值（注入位；测试用小值）。 */
    private val reconnectBaseDelayMs: Long = 1_000,
    private val executor: ExecutorService = Executors.newCachedThreadPool(),
) : TransportMirror {

    private enum class State { IDLE, CONNECTING, READY, DEAD }

    private class PendingCall(val body: String, val future: CompletableFuture<String>)

    private val lock = Any()
    private var state = State.IDLE
    private var channel: McpChannelFace? = null
    private val pending = ConcurrentLinkedQueue<PendingCall>()
    private val pendingTerminalLock = Any()
    private val pendingTerminal = LinkedHashMap<String, CompletableFuture<String>>()

    /** 在途 sendStream 监听器（终帧/死亡统一收敛；乱序迟到帧守卫丢弃）。 */
    private class StreamListener(val idKey: String?, val progressToken: String?) {
        val lines = mutableListOf<String>()
        val done = CountDownLatch(1)
        @Volatile var retired = false
    }

    private val streamListeners = CopyOnWriteArrayList<StreamListener>()

    @Volatile private var closedByOwner = false
    private var reconnectAttempt = 0

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "binder-transport-$transportId").apply { isDaemon = true }
    }

    // ---- 请求体解析（镜像 binder_transport.dart _requestIdOf/_progressTokenOf）----

    private fun parseObject(raw: String): JsonObject? = try {
        JsonParser.parseString(raw).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    }

    /** JSON-RPC id 规范化键（数字/字符串前缀分型，防 1 与 "1" 撞键）。 */
    private fun idKeyOf(el: JsonElement?): String? {
        if (el == null || el.isJsonNull || !el.isJsonPrimitive) return null
        val p = el.asJsonPrimitive
        return if (p.isBoolean) null else if (p.isNumber) "n:${p.asNumber}" else "s:${p.asString}"
    }

    private fun requestIdOf(body: String): String? = idKeyOf(parseObject(body)?.get("id"))

    private fun progressTokenOf(body: String): String? {
        val meta = parseObject(body)?.get("params")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("_meta")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val token = meta.get("progressToken") ?: return null
        return if (token.isJsonPrimitive && token.asJsonPrimitive.isString) token.asString else null
    }

    /** 是否 `_async` 占位终帧（§1.2.2：插件 call 内立即回的 {"result":{"_async":true}}）。 */
    private fun isAsyncPlaceholder(msg: JsonObject): Boolean {
        val result = msg.get("result") ?: return false
        return result.isJsonObject && result.asJsonObject.get("_async")?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
        }?.asBoolean == true
    }

    // ---- 传输面（TransportMirror；调用线程阻塞语义）----

    override fun send(body: String): SyncTransportResponse {
        val id = requestIdOf(body)
        // 先占位 completer（§1.2.2 竞态镜像）：必须在 submit 之前注册，规避
        // 「插件同步回 _async 后立刻异步推终帧」的窗口。
        val terminal = CompletableFuture<String>()
        if (id != null) {
            synchronized(pendingTerminalLock) { pendingTerminal[id] = terminal }
        }
        val first = try {
            submitAndWait(body)
        } catch (e: Throwable) {
            removePendingTerminal(id)
            throw e
        }
        val firstMsg = parseObject(first)
        if (firstMsg != null && isAsyncPlaceholder(firstMsg) && id != null) {
            // _async：保持等待，直到 onEvent 同 id 终帧送达（120s idle 兜底防悬挂）。
            return try {
                val real = terminal.get(asyncTerminalTimeoutMs, TimeUnit.MILLISECONDS)
                SyncTransportResponse(statusCode = 200, contentType = "application/json", body = real)
            } catch (_: TimeoutException) {
                throw McpNetworkException(
                    "binder _async 终帧超时（${asyncTerminalTimeoutMs / 1000}s 未收到同 id 终帧）",
                )
            } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause as? Exception) ?: RuntimeException(e.cause)
            } finally {
                removePendingTerminal(id)
            }
        }
        removePendingTerminal(id)
        return SyncTransportResponse(statusCode = 200, contentType = "application/json", body = first)
    }

    /**
     * 流式（callWithProgress 用）：progress / `_async` 终帧经事件回传。返回
     * `text/event-stream` 行集——progress 帧按到达序累积，终帧收尾（同步路径 =
     * 首响应即终帧单帧收尾）。协议层按 SSE 分帧解析（progress 即达语义由
     * 行序承载；live 推送归 [LocalPluginFace] 进度回调面）。
     */
    override fun sendStream(body: String): StreamTransportResponse {
        val id = requestIdOf(body)
        val progressToken = progressTokenOf(body)
        val listener = StreamListener(id, progressToken)
        streamListeners.add(listener) // 订阅先于发送（_async 终帧竞态镜像）
        try {
            val first = submitAndWait(body)
            val firstMsg = parseObject(first)
            if (firstMsg == null || !isAsyncPlaceholder(firstMsg)) {
                // 同步：初始响应即终帧，单 data 帧收尾。
                return StreamTransportResponse(
                    statusCode = 200,
                    contentType = "text/event-stream",
                    lines = listOf("data: $first", ""),
                )
            }
            // _async：等待终帧事件收尾（看门狗兜底防悬挂）。
            if (!listener.done.await(asyncTerminalTimeoutMs, TimeUnit.MILLISECONDS)) {
                throw McpNetworkException(
                    "binder _async 终帧超时（${asyncTerminalTimeoutMs / 1000}s 未收到同 id 终帧）",
                )
            }
            synchronized(listener.lines) {
                return StreamTransportResponse(statusCode = 200, contentType = "text/event-stream", lines = listener.lines.toList())
            }
        } finally {
            listener.retired = true
            streamListeners.remove(listener)
        }
    }

    override fun close() {
        closedByOwner = true
        scheduler.shutdownNow()
        binderOps.unbind()
        synchronized(lock) {
            channel = null
            state = State.IDLE
        }
        failPending(RuntimeException("transport closed"))
        failInFlightTerminals(McpNetworkException("binder transport closed: $transportId"))
    }

    private fun removePendingTerminal(id: String?) {
        if (id == null) return
        synchronized(pendingTerminalLock) { pendingTerminal.remove(id) }
    }

    private fun failInFlightTerminals(error: Exception) {
        val toFail = synchronized(pendingTerminalLock) {
            val values = pendingTerminal.values.toList()
            pendingTerminal.clear()
            values
        }
        for (c in toFail) {
            runCatching { if (!c.isDone) c.completeExceptionally(error) }
        }
    }

    // ---- 连接状态机（镜像 HostTransport）----

    private fun submitAndWait(body: String): String {
        val future = CompletableFuture<String>()
        synchronized(lock) {
            when (state) {
                State.READY -> {
                    val ch = channel ?: throw RuntimeException("no channel")
                    submitCall(ch, body, future)
                }
                State.IDLE, State.DEAD -> {
                    // 注意：不在前置 CONNECTING——状态迁移归 startBind 单源
                    // （预置会让 startBind 的在途守卫误判在途而跳过 bind，挂死队列）。
                    pending.add(PendingCall(body, future))
                    startBind()
                }
                State.CONNECTING -> pending.add(PendingCall(body, future))
            }
        }
        return try {
            future.get(coldStartTimeoutMs + asyncTerminalTimeoutMs + 10_000, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw McpNetworkException("binder call 超时（transportId=$transportId）")
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? RuntimeException) ?: RuntimeException(e.cause)
        }
    }

    private fun submitCall(ch: McpChannelFace, body: String, future: CompletableFuture<String>) {
        executor.execute {
            try {
                // call 离主线程（§1.2.3：主线程同步 call 超 5s 触发 ANR）。
                future.complete(ch.call(body))
            } catch (e: Exception) {
                future.completeExceptionally(e)
                if (e.javaClass.simpleName.contains("DeadObject")) markDead()
            }
        }
    }

    private fun flushPending() {
        while (true) {
            val p = pending.poll() ?: break
            val ch = synchronized(lock) { channel } ?: break
            submitCall(ch, p.body, p.future)
        }
    }

    private fun failPending(e: Throwable) {
        while (true) {
            val p = pending.poll() ?: break
            runCatching { p.future.completeExceptionally(e) }
        }
    }

    private fun startBind() {
        synchronized(lock) {
            if (state == State.READY || state == State.CONNECTING) return
            state = State.CONNECTING
        }
        // 冷启动超时（§9.1）：CONNECTING 超时才抛错（failPending），不静默吞。
        scheduler.schedule({
            synchronized(lock) {
                if (state == State.CONNECTING) {
                    state = State.DEAD
                }
            }
            failPending(RuntimeException("plugin cold-start timeout (${coldStartTimeoutMs}ms)"))
            scheduleReconnect()
        }, coldStartTimeoutMs, TimeUnit.MILLISECONDS)
        binderOps.bind(
            onEvent = { raw -> runCatching { onEvent(raw) }.onFailure { Log.w(TAG, "onEvent dispatch failed: $it") } },
            onReady = { ch ->
                synchronized(lock) {
                    channel = ch
                    state = State.READY
                    reconnectAttempt = 0
                }
                flushPending()
            },
            onDisconnected = { markDead() },
        )
    }

    /** 死亡收敛（秒级）：挂起队列失败 + 终帧等待收敛 + 死亡通告 + 退避重连。 */
    private fun markDead() {
        synchronized(lock) {
            state = State.DEAD
            channel = null
        }
        failPending(RuntimeException("plugin died (binderDied)"))
        failInFlightTerminals(
            McpNetworkException("binder transport 连接中断（SERVER_DIED）：$transportId"),
        )
        for (l in streamListeners) {
            l.retired = true
            l.done.countDown() // 唤醒 sendStream；lines 无终帧 → 上层按空流报错
        }
        runCatching { onTransportDied?.invoke() }
        scheduleReconnect()
    }

    /** 断连自愈（缺陷 D 第二面镜像）：DEAD 后指数退避重连（closedByOwner 终止）。 */
    private fun scheduleReconnect() {
        if (closedByOwner) return
        val delay = minOf(reconnectBaseDelayMs shl reconnectAttempt.coerceAtMost(6), 60_000L)
        reconnectAttempt++
        scheduler.schedule({
            val should = synchronized(lock) { state == State.DEAD && !closedByOwner }
            if (should) {
                Log.i(TAG, "reconnect attempt #$reconnectAttempt → $transportId")
                synchronized(lock) { state = State.IDLE }
                startBind()
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    // ---- 事件路由（onEvent 三分：progress / 反向请求 / 终帧；+ 无 id 通知）----

    /** 平台事件入口（生产 = IMcpCallback.onEvent 桥；测试直接调用）。 */
    fun onEvent(jsonRpcMessage: String) {
        val msg = parseObject(jsonRpcMessage) ?: return
        val method = msg.strOrNull("method")
        val id = msg.get("id")
        if (!method.isNullOrEmpty()) {
            if (method == "notifications/progress") {
                broadcast(msg)
                return
            }
            val idKey = idKeyOf(id)
            if (idKey != null) {
                // 反向请求（server→client，带 id）：处理并经 answerReverse 回程（§5 闭环）。
                handleReverseRequest(method, id, msg.get("params"))
                return
            }
            // 其他 server 主动通知帧（非 progress、无 id）分发（Binder 无 GET SSE，
            // 此即订阅失效感知唯一下行入口）。
            onServerNotification?.invoke(method, msg.get("params"))
            return
        }
        // 终帧（result/error，无 method）：唤醒等待中的 send / sendStream。
        val idKey = idKeyOf(id)
        if (idKey != null) {
            val terminal = synchronized(pendingTerminalLock) { pendingTerminal.remove(idKey) }
            runCatching { terminal?.complete(jsonRpcMessage) }
            broadcast(msg)
        }
    }

    /** 反向请求应答（§5 单帧路径；多帧会话钩子归 sampling 反向接线批）。 */
    private fun handleReverseRequest(method: String, id: JsonElement, params: JsonElement?) {
        val handler = reverseHandler
        val frame = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            add("id", id)
            if (handler == null) {
                add("error", JsonObject().apply {
                    addProperty("code", -32601)
                    addProperty("message", "宿主未启用反向请求处理: $method")
                })
            } else {
                try {
                    // id 传原始字符串形态（数字/字符串；消费方按插件原样关联）。
                    val rawId = if (id.isJsonPrimitive && id.asJsonPrimitive.isString) id.asString else id.toString()
                    add("result", handler(method, rawId, params) ?: JsonObject())
                } catch (e: McpRpcException) {
                    add("error", JsonObject().apply {
                        addProperty("code", e.code)
                        addProperty("message", e.message ?: "")
                        // 结构化失败语义（ai/complete 十二码）：data.status 与 HTTP 路同构。
                        (e.data as? JsonObject)?.let { add("data", it) }
                    })
                } catch (e: Exception) {
                    add("error", JsonObject().apply {
                        addProperty("code", -32603)
                        addProperty("message", "宿主反向请求处理失败: $e")
                    })
                }
            }
        }
        val ch = synchronized(lock) { channel } ?: return
        executor.execute {
            runCatching { ch.answerReverse(frame.toString()) }
                .onFailure { Log.w(TAG, "answerReverse failed: $it") }
        }
    }

    /** 事件扇出单点：progress 按 progressToken 过滤归属；终帧收尾对应 listener。 */
    /** 帧间下发通道（多帧 _async 承载批：emit 口批——phase 帧经 streamListeners
     *  按 progressToken 过滤下发；供 LocalPluginClientFactory 工厂接线 emit 用）。 */
    fun emitFrame(frame: JsonObject) = broadcast(frame)

    private fun broadcast(msg: JsonObject) {
        for (l in streamListeners) {
            if (l.retired) continue
            val m = msg.strOrNull("method")
            if (m == "notifications/progress") {
                val pToken = msg.get("params")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.strOrNull("progressToken")
                if (l.progressToken == null || pToken == l.progressToken) {
                    synchronized(l.lines) {
                        l.lines.add("data: $msg")
                        l.lines.add("") // 空行断帧（SSE 帧界：progress 逐帧独立）
                    }
                }
                continue
            }
            if (m == null && (l.idKey == null || idKeyOf(msg.get("id")) == l.idKey)) {
                synchronized(l.lines) {
                    l.lines.add("data: $msg")
                    l.lines.add("")
                }
                l.done.countDown()
            }
        }
    }

    private fun JsonObject.strOrNull(key: String): String? {
        val v = get(key) ?: return null
        return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
    }

    companion object {
        private const val TAG = "LocalPluginTransport"
    }
}

/**
 * 生产 BinderOps（bindService + AIDL 契约消费）：连接建立 + `registerCallback`
 * 前置于 onReady（§1.2.2）+ 死亡代理。call/answerReverse 调用线程 = 传输层执行池。
 */
class AidlBinderOps(
    private val context: Context,
    private val packageName: String,
    private val serviceClassName: String,
) : BinderOps {

    @Volatile private var conn: ServiceConnection? = null

    override fun bind(
        onEvent: (String) -> Unit,
        onReady: (McpChannelFace) -> Unit,
        onDisconnected: () -> Unit,
    ) {
        val callback = object : com.zzh.goodhub.mcp.IMcpCallback.Stub() {
            override fun onEvent(jsonRpcMessage: String?) {
                if (jsonRpcMessage != null) runCatching { onEvent(jsonRpcMessage) }
            }
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val ch = if (binder == null) {
                    null
                } else {
                    runCatching { com.zzh.goodhub.mcp.IMcpChannel.Stub.asInterface(binder) }.getOrNull()
                }
                if (ch == null) {
                    onDisconnected()
                    return
                }
                runCatching {
                    binder?.linkToDeath(IBinder.DeathRecipient { onDisconnected() }, 0)
                }
                runCatching { ch.registerCallback(callback) }
                    .onFailure { Log.w(TAG, "registerCallback failed: $it") }
                onReady(object : McpChannelFace {
                    override fun call(requestJson: String): String = ch.call(requestJson) ?: ""
                    override fun answerReverse(responseJson: String) {
                        ch.answerReverse(responseJson)
                    }
                })
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                // 系统正常断开（非崩溃）：markDead → 下次 send 自动重连。
                onDisconnected()
            }
        }
        this.conn = conn
        val ok = runCatching {
            context.bindService(
                Intent().setClassName(packageName, serviceClassName),
                conn, Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!ok) onDisconnected()
    }

    override fun unbind() {
        conn?.let { runCatching { context.unbindService(it) } }
        conn = null
    }

    private companion object {
        const val TAG = "AidlBinderOps"
    }
}

/** 生产客户端工厂（插件挂载批）：LocalPluginInfo → Binder 传输的 McpClientCore。 */
object LocalPluginClientFactory {
    fun binder(
        context: Context,
        /** Binder 路反向请求处理器供给（反向 sampling 接线批：per-serverKey 注入位；null = -32601）。 */
        reverseHandlerOf: ((info: goodhub.core.plugin.LocalPluginInfo) -> goodhub.core.mcp.SamplingRequestHandler?)? = null,
        /** K17 死亡联动（ai-capability-export 移植批）：传输死亡 → caller 在途作废。 */
        callerDiedOf: ((serverId: String) -> Unit)? = null,
    ): (info: goodhub.core.plugin.LocalPluginInfo) -> goodhub.core.mcp.McpClientCore =
        { info ->
            val transport = LocalPluginTransport(
                transportId = info.transportId,
                binderOps = AidlBinderOps(
                    context.applicationContext,
                    info.packageName,
                    info.serviceClassName,
                ),
                onTransportDied = callerDiedOf?.let { cb -> { cb(info.serverId) } },
            )
            // Binder 路反向应答（transport 拦截层——帧不经 core SSE 解析，回程走 answerReverse）。
            // 异常不在此吞：McpRpcException → error 帧由 transport 统一转（吞掉即丢结构化语义）。
            reverseHandlerOf?.invoke(info)?.let { h ->
                // 多帧 _async 承载（emit 口批）：恢复 id 传递（progressToken=请求
                // id）+ emit=broadcast 下行通道（phase 帧经 streamListeners 按
                // progressToken 过滤下发）。
                transport.reverseHandler = { method, _, params ->
                    h.handle(method, params) { frame -> transport.emitFrame(frame) }
                }
            }
            goodhub.core.mcp.McpClientCore(transport)
        }
}
