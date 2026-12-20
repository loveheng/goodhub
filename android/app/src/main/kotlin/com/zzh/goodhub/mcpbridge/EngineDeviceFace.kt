package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.EngineStatus
import com.zzh.goodhub.engine.DataPlaneFrameReader
import com.zzh.goodhub.engine.EngineClient
import com.zzh.goodhub.engine.EngineControlFace
import com.zzh.goodhub.engine.GenerationParams
import com.zzh.goodhub.engine.SessionTicket
import goodhub.core.gate.EngineReadyGate
import java.io.File

/**
 * 端侧引擎生产面（引擎客户端接线批）：[DeviceLeg.DeviceEngineFace] +
 * [DeviceLoadCoordinator.EnableCapable] 的 AIDL 客户端实现——旧 Flutter 期
 * OnDeviceLlmEngine（lib/llm/on_device_engine.dart）的 Kotlin 对位。
 *
 * 编排契约（镜像旧链）：
 * - **generateStream**：就绪闸 → 会话票据 → startGenerate（epoch 复合键）→
 *   数据面读端（[DataPlaneFrameReader] TLV 解码线程）→ EOS 收口。拒绝分码
 *   分类：SESSION_LOADING/SESSION_EPOCH_MISMATCH/SESSION_MODEL_MISMATCH →
 *   有界等待/票据刷新后重试（M3 口径），仍败 = [DeviceLeg.EngineDiedException]
 *   （归因过滤白名单：生命周期事件禁持久化成坏后端记忆）；SERVICE_BUSY →
 *   EngineDied（策略 B 驳回 = 白话「引擎正忙」切云）；其余拒绝 = 显式
 *   [InferenceException] 上浮（禁静默吞）。
 * - **enable（冷装载协调）**：loadModel 受理 → 票据轮询就绪（[loadTimeoutMs]
 *   上界；超时/环境类失败 = 可自愈降级切云；资产缺失 = 终态显式报错）。
 * - **单流纪律**：同一时刻至多一条在途流（:engine 单执行槽保证 + 本件
 *   synchronized 收口）；读端生命周期随流走（EOS/EOF/异常即关 fd）。
 */
class EngineDeviceFace(
    /** 控制面供给（null = 未连接；生产 = EngineClient.engineControl）。 */
    private val controlOf: () -> EngineControlFace?,
    /** 就绪闸（与 EngineClient 同实例——装配面注入）。 */
    private val readyGate: EngineReadyGate,
    /** 模型根目录（filesDir/models，ModelRegistry 身份单源）。 */
    private val modelsRoot: File,
    /** 选中端侧模型解析（ModelRegistry.readSelection 注入位）。 */
    private val modelResolver: () -> RouteProbes.ModelOption?,
    /** 生成收尾回调挂/摘位（生产 = EngineClient.onGenerateFinished 装配）。 */
    private val registerFinished: ((callback: ((requestId: String, finishReason: Int) -> Unit)?) -> Unit),
    /** 引擎死亡事件挂/摘位（onEngineDied/onIpcDeadlock/onProcessDied 合流）。 */
    private val registerDied: ((callback: (() -> Unit)?) -> Unit),
    /** 前台态（GenerationParams.foreground 注入：单执行槽策略 B 判据）。 */
    private val isForeground: () -> Boolean = { true },
    /** 装载就绪轮询上界（meta loadTimeoutSec 缺省口径）。 */
    private val loadTimeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS,
    /** 流内间隙上界（无 token 推进的死亡判定）。 */
    private val streamGapTimeoutMs: Long = 60_000L,
    /** 单流总上界（防御死循环）。 */
    private val streamTotalTimeoutMs: Long = 300_000L,
    /** SESSION_LOADING 受理等待上界。 */
    private val epochWaitTimeoutMs: Long = 30_000L,
    /** 就绪闸等待上界（生产 = EngineClient.READY_WAIT_MS；测试注入短值）。 */
    private val readyWaitMs: Long = EngineClient.READY_WAIT_MS,
    /** 等闸失败重连钩子（TTL 驱逐 noteGone 后无人重放 noteReady——重放 bind 走
     * onServiceConnected → initEngine → noteReady 恢复；null = 不重连）。 */
    private val reconnect: (() -> Unit)? = null,
    /** 时钟注入面（测试）。 */
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
) : DeviceLeg.DeviceEngineFace, DeviceLoadCoordinator.EnableCapable {

    override val engineName: String = "端侧引擎"

    /** 请求 id 实例级序数（单实例纪律：生产单 face；测试面可预测）。 */
    private val requestSeq = java.util.concurrent.atomic.AtomicLong(0)

    @Volatile
    private var lastUnavailable: String? = null

    @Volatile
    private var lastFailure: String? = null

    @Volatile
    private var activeRequestId: String? = null

    @Volatile
    private var lastTicket: SessionTicket? = null

    /** 驻留票据 modelId 取证口（RouteProbes residentMatched 消费）。 */
    fun residentTicketModelId(): String? = lastTicket?.modelId

    override fun unavailableReason(): String? = lastUnavailable

    override fun lastFailureReason(): String? = lastFailure

    // —— DeviceLeg.DeviceEngineFace ——

    @Synchronized
    override fun generateStream(promptJson: String, maxTokens: Int): List<String> {
        lastUnavailable = null
        lastFailure = null
        // ① 就绪闸（bind 时序竞态收口）：未就绪 = 端侧不可用（空产出 + 归因，
        // DeviceLeg 按 EngineDied 切云）。等闸失败先重放 bind 再等一轮（同 enable
        // 口径：TTL 驱逐后 gate 不重试永不恢复）。
        if (readyGate.waitReady(readyWaitMs) == null && reconnect != null) {
            reconnect.invoke()
        }
        if (readyGate.waitReady(readyWaitMs) == null) {
            return unavailable("端侧引擎未就绪（连接或握手超时）")
        }
        val control = controlOf() ?: return unavailable("端侧引擎未连接")
        // ② 会话票据（checkSession 唯一状态查询面）。
        val ticket = control.checkSession() ?: return unavailable("会话状态不可达（票据解码失败）")
        lastTicket = ticket
        if (ticket.status != EngineStatus.ready) {
            return unavailable("引擎会话未就绪（${ticket.status.name}${loadErrorSuffix(ticket)}）")
        }
        // ③ startGenerate（拒绝分码分类 + 有界重试）。
        val requestId = "chat-${requestSeq.incrementAndGet()}"
        try {
            startGenerateWithRetry(control, ticket, requestId, promptJson, maxTokens)
        } catch (e: Exception) {
            lastFailure = e.message
            throw e
        }
        // ④ 数据面收流（EOS = 流生命周期唯一事实源；finished/死亡为兜底信号）。
        return collectStream(control, requestId)
    }

    /** startGenerate 拒绝分码处置（M3：epoch/loading 单独分码 + 有界重试）。 */
    private fun startGenerateWithRetry(
        control: EngineControlFace,
        ticketIn: SessionTicket,
        requestId: String,
        promptJson: String,
        maxTokens: Int,
    ) {
        var ticket = ticketIn
        val modelDirName = modelResolver()?.dirName
        var attempt = 0
        while (true) {
            try {
                activeRequestId = requestId
                control.startGenerate(
                    requestId = requestId,
                    promptJson = promptJson,
                    params = GenerationParams(
                        maxTokens = maxTokens,
                        temperature = GenerationParams.DEFAULT_TEMPERATURE,
                        topP = GenerationParams.DEFAULT_TOP_P,
                        stopSequences = emptyList(),
                        foreground = isForeground(),
                    ),
                    expectInstanceId = ticket.instanceId,
                    expectSeq = ticket.seq,
                    expectModelId = modelDirName ?: "",
                )
                return
            } catch (e: UnsupportedOperationException) {
                val msg = e.message ?: ""
                attempt++
                val fresh = control.checkSession() ?: ticket
                lastTicket = fresh
                when {
                    msg.startsWith("SESSION_LOADING") -> {
                        // 受理态：有界等待装载完成后重试（禁死等）。
                        if (attempt > MAX_START_ATTEMPTS ||
                            !awaitSessionReady(control, fresh, epochWaitTimeoutMs)
                        ) {
                            throw DeviceLeg.EngineDiedException(
                                "session_loading: bounded wait exhausted",
                            )
                        }
                    }
                    msg.startsWith("SESSION_EPOCH_MISMATCH") ||
                        msg.startsWith("SESSION_MODEL_MISMATCH") -> {
                        // 镜像过期/资产变更：刷新票据后重试；仍非就绪 =
                        // 生命周期事件语义（归因过滤白名单，切云不记账）。
                        if (attempt > MAX_START_ATTEMPTS || fresh.status != EngineStatus.ready) {
                            throw DeviceLeg.EngineDiedException(
                                "session_epoch_mismatch: not ready after refresh " +
                                    "(${fresh.status.name})",
                            )
                        }
                        ticket = fresh
                    }
                    msg.startsWith(SERVICE_BUSY_PREFIX) -> {
                        // 策略 B 驳回/打断未生效：快速失败切云（白话化归 DeviceLeg）。
                        throw DeviceLeg.EngineDiedException("engine busy: $msg")
                    }
                    else -> {
                        // 其余拒绝（数据面未建等）：显式失败上浮，禁静默吞。
                        throw InferenceException("端侧生成被拒绝：$msg")
                    }
                }
            }
        }
    }

    /** 数据面收流（读线程 + EOS/finished/死亡/超时四沿收口；全部状态经 lock 收口）。 */
    private fun collectStream(control: EngineControlFace, requestId: String): List<String> {
        val stream = control.openDataStream()
        val reader = DataPlaneFrameReader()
        val lock = Any()
        val deltas = mutableListOf<String>()
        var eos = false
        var eofWithoutEos = false
        var protocolError: Exception? = null
        var finished = false
        var finishedReason = -1
        var died = false

        registerFinished { req, reason ->
            synchronized(lock) {
                if (req == requestId) {
                    finished = true
                    finishedReason = reason
                }
            }
        }
        registerDied { synchronized(lock) { died = true } }

        val readerThread = Thread({
            val buf = ByteArray(READ_BUF_BYTES)
            try {
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) {
                        synchronized(lock) { eofWithoutEos = !eos }
                        break
                    }
                    if (n == 0) continue
                    val frames = reader.feed(buf.copyOf(n))
                    var sawEos = false
                    synchronized(lock) {
                        for (f in frames) {
                            when (f) {
                                is DataPlaneFrameReader.Frame.Token -> deltas.add(f.text)
                                DataPlaneFrameReader.Frame.Eos -> sawEos = true
                                else -> {}
                            }
                        }
                        if (sawEos) eos = true
                    }
                    if (sawEos) break
                }
            } catch (e: Exception) {
                synchronized(lock) { protocolError = e }
            } finally {
                runCatching { stream.close() }
            }
        }, "engine-data-reader").apply {
            isDaemon = true
            start()
        }

        try {
            val start = nowMs()
            var lastActivity = start
            var lastDeltaCount = 0
            val totalDeadline = start + streamTotalTimeoutMs
            while (true) {
                var snapshotDone = false
                var snapshotReason = -1
                synchronized(lock) {
                    if (eos) snapshotDone = true
                    if (eofWithoutEos) throw DeviceLeg.EngineDiedException("data plane eof without eos")
                    protocolError?.let {
                        throw DeviceLeg.EngineDiedException("data plane read failed: $it")
                    }
                    if (finished) {
                        snapshotDone = true
                        snapshotReason = finishedReason
                    }
                    if (died) throw DeviceLeg.EngineDiedException("engine died during stream")
                }
                if (snapshotDone) {
                    if (snapshotReason >= 0) {
                        // finished 是控制面兜底信号（EOS 才是唯一事实源）：EOS
                        // 丢失场景按流收口防悬挂，DEGRADE 留痕。
                        System.err.println(
                            "[DEGRADE] engine-device-face: finished without EOS " +
                                "(reason=$snapshotReason)",
                        )
                    }
                    break
                }
                val now = nowMs()
                if (now - lastActivity > streamGapTimeoutMs) {
                    throw DeviceLeg.EngineDiedException(
                        "data plane gap timeout (${streamGapTimeoutMs}ms)",
                    )
                }
                if (now > totalDeadline) {
                    throw DeviceLeg.EngineDiedException(
                        "stream total timeout (${streamTotalTimeoutMs}ms)",
                    )
                }
                synchronized(lock) {
                    // token 推进 = 活体信号（间隙时钟重置）。
                    if (deltas.size != lastDeltaCount) {
                        lastDeltaCount = deltas.size
                        lastActivity = now
                    }
                }
                sleepMs(POLL_INTERVAL_MS)
            }
        } finally {
            registerFinished(null)
            registerDied(null)
            activeRequestId = null
            runCatching { stream.close() }
            runCatching { readerThread.join(1000) }
        }
        return synchronized(lock) { deltas.toList() }
    }

    override fun cancelActive() {
        activeRequestId?.let { id -> controlOf()?.cancelGenerate(id) }
    }

    // —— DeviceLoadCoordinator.EnableCapable ——

    override val loadState: DeviceLoadCoordinator.LoadState
        get() = when (val t = controlOf()?.checkSession().also { if (it != null) lastTicket = it }
            ?: lastTicket) {
            null -> DeviceLoadCoordinator.LoadState.idle
            else -> when (t.status) {
                EngineStatus.ready -> DeviceLoadCoordinator.LoadState.ready
                EngineStatus.loading, EngineStatus.reloading ->
                    DeviceLoadCoordinator.LoadState.loading
                else -> DeviceLoadCoordinator.LoadState.idle
            }
        }

    @Synchronized
    override fun enable() {
        val model = modelResolver()
            ?: throw DeviceLoadCoordinator.OnDeviceLoadException(
                "端侧模型未导入（资源中心 → 端侧模型）", degraded = false, retryable = false,
            )
        // 等闸失败先重放 bind（幂等重连 → initEngine → noteReady）再等一轮——
        // TTL 驱逐 noteGone 后 gate 永不自行恢复，此重试是端侧存活的唯一通道。
        if (readyGate.waitReady(readyWaitMs) == null && reconnect != null) {
            reconnect.invoke()
        }
        if (readyGate.waitReady(readyWaitMs) == null) {
            throw DeviceLoadCoordinator.OnDeviceLoadException(
                "端侧引擎未连接", degraded = true, retryable = true,
            )
        }
        val control = controlOf()
            ?: throw DeviceLoadCoordinator.OnDeviceLoadException(
                "端侧引擎未连接", degraded = true, retryable = true,
            )
        val ticket = control.checkSession()
        if (ticket != null) lastTicket = ticket
        if (ticket?.status == EngineStatus.ready && modelMatches(ticket.modelId, model.dirName)) {
            return // 幂等：同资产已驻留，零重载续答
        }
        val ordinal = try {
            control.loadModel(File(modelsRoot, model.dirName).absolutePath, model.dirName, "")
        } catch (e: Exception) {
            throw DeviceLoadCoordinator.OnDeviceLoadException(
                "装载调用失败: $e", degraded = true, retryable = true,
            )
        }
        val status = EngineStatus.values().getOrNull(ordinal)
        when (status) {
            EngineStatus.ready -> return // 受理时已就绪（幂等返回）
            EngineStatus.loading, EngineStatus.reloading -> {}
            // 终态资产缺失：真·未导入/校验不过——显式报错不切云。
            EngineStatus.assetMissing -> throw DeviceLoadCoordinator.OnDeviceLoadException(
                "模型资产缺失（未导入或校验不过）", degraded = false, retryable = false,
            )
            // 设备不支持（CMA 不可用/驱动缺失）：环境变更非本端 Bug，可自愈类切云。
            EngineStatus.unsupportedDevice -> throw DeviceLoadCoordinator.OnDeviceLoadException(
                "设备当前不支持该模型（重装运行库或重启后重试）", degraded = true, retryable = true,
            )
            else -> throw DeviceLoadCoordinator.OnDeviceLoadException(
                "装载未受理（${status?.name ?: "未知状态"}）",
                degraded = true, retryable = true,
            )
        }
        // 装载轮询：票据 ready + 资产身份匹配双判据；loadError 上行即真因优先。
        val deadline = nowMs() + loadTimeoutMs
        while (nowMs() < deadline) {
            sleepMs(LOAD_POLL_INTERVAL_MS)
            val t = controlOf()?.checkSession() ?: continue
            lastTicket = t
            if (t.loadError.isNotEmpty()) {
                throw DeviceLoadCoordinator.OnDeviceLoadException(
                    t.loadError, degraded = true, retryable = true,
                )
            }
            if (t.status == EngineStatus.ready && modelMatches(t.modelId, model.dirName)) return
        }
        throw DeviceLoadCoordinator.OnDeviceLoadException(
            "装载超时（${loadTimeoutMs / 1000}s）", degraded = true, retryable = true,
        )
    }

    /** SESSION_LOADING 受理等待（同实例就绪即解除；禁死等）。 */
    private fun awaitSessionReady(
        control: EngineControlFace,
        base: SessionTicket,
        timeoutMs: Long,
    ): Boolean {
        val deadline = nowMs() + timeoutMs
        while (nowMs() < deadline) {
            sleepMs(LOAD_POLL_INTERVAL_MS)
            val t = control.checkSession() ?: continue
            lastTicket = t
            if (t.status == EngineStatus.ready && t.instanceId == base.instanceId) return true
        }
        return false
    }

    private fun unavailable(reason: String): List<String> {
        lastUnavailable = reason
        lastFailure = reason
        return emptyList()
    }

    private fun loadErrorSuffix(t: SessionTicket): String =
        if (t.loadError.isEmpty()) "" else "：${t.loadError}"

    companion object {
        /** 装载上界缺省（meta loadTimeoutSec 缺席口径 = 90s；装配面可按资产放宽）。 */
        const val DEFAULT_LOAD_TIMEOUT_MS = 90_000L

        /** SESSION_* 之外的忙驳回前缀（:engine ServiceBusyException 对位——AIDL RuntimeException 类型不保真，以 message 前缀机器判别）。 */
        const val SERVICE_BUSY_PREFIX = "SERVICE_BUSY:"

        /** startGenerate 拒绝重试上界（loading/epoch 两类共用）。 */
        const val MAX_START_ATTEMPTS = 2

        private const val READ_BUF_BYTES = 8192
        private const val POLL_INTERVAL_MS = 50L
        private const val LOAD_POLL_INTERVAL_MS = 250L

        /** 资产身份匹配（票据 modelId = dirName 或 dirName@digest 前缀形态）。 */
        fun modelMatches(ticketModelId: String, dirName: String): Boolean =
            ticketModelId == dirName || ticketModelId.startsWith("$dirName@")
    }
}
