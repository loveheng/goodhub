package goodhub.core.ai

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import goodhub.core.mcp.ChatMessageData
import goodhub.core.mcp.McpRpcException
import goodhub.core.mcp.SamplingEngine
import goodhub.core.runtime.SupplyQuota
import java.util.concurrent.atomic.AtomicLong

/**
 * 对外 AI 能力原语统一受理链（语义源 pre-p5-dart-archive
 * `lib/coordinator/ai_complete_service.dart` + `ai_complete_wire.dart`，
 * ai-capability-export 移植批；契约 = 契约仓 McpContract.AI_*）。
 *
 * 职责（对位 Dart §6.1 净新增①②④ 宿主侧承载）：
 * - **ai/complete 受理链单源**：参数校验 → 文本预算（128KB 线）→ K22 配额
 *   （并发 acquire/release 恒配对 + 频次仅产出计入）→ D1 路由（设备主裁决，
 *   禁调用方强制）→ 隔离执行（两腿皆临时会话，K20）；
 * - **ai/cancel 幂等**：按 cancel_id 摘除在途；已完成/不存在静默确认；
 * - **K17 死亡清理 + QoS 抢占**：在途请求挂注册表，[callerDied] / 
 *   [preemptAllForHostUse] 协作式打断——产出即弃、不回程、不计频次；
 * - **sampling 适配壳核心（D2 收敛）**：[completeCore] 供 mcp 层
 *   `samplingRequestHandler(completeCore:)` 注入——sampling/ai/complete
 *   共享同一受理链，路由/限流/审计只写一遍（禁双推理路径）。
 *
 * 红线对齐：
 * - K20 隔离：两腿皆临时会话——prompt/产出不入 transcript/workspace/记忆；
 * - K11 协作式打断：打断未生效不得假设算力已腾出（打断仅置位 + 取消回调）；
 * - K22 配额事务：并发 acquire/release 恒配对（try/finally）；频次产出才计；
 * - 禁静默降级：端侧不可用不自动切云（D1 路由权归设备主）；云腿未承载
 *   responseFormat 时显式拒服务（S17b：结构化场景禁无约束降级档）。
 *
 * 失败语义：结构化十二码表（[AiWire] 常量，`error.code = -32000` +
 * `error.data.status`；`retry_after_ms` 仅提示非承诺）。
 *
 * v1 挂账（Dart 有而本批未移植，均有明确跟进位）：
 * - `_async` 多帧承载（progress phase 帧 + 同 id 终帧）——两路反向传输当前
 *   均为「单方法单回值」形状，无帧间 emit 通道；移植须先给 Binder/HTTP
 *   反向路径开 emit 口；
 * - SupplyTaskPool 联合态收编（allow_deferred 冷态入池回执）——随 emit 口同批；
 * - AppCapabilityRegistry 全量档案（连续违规冻结/前台探针）——本批以
 *   [AiCallerProfile] 端口承载 revoked/配额两轴，违规计数面挂账。
 */

/** ai/complete 家族线级常量（值冻结 = 契约仓 McpContract.AI_*，测试钉死——跨语言字面量禁漂移）。 */
object AiWire {
    const val METHOD_COMPLETE = "ai/complete"
    const val METHOD_CANCEL = "ai/cancel"
    const val FAILURE_RPC_CODE = -32000
    const val KEY_RETRY_AFTER_MS = "retry_after_ms"
    const val KEY_CANCEL_ID = "cancel_id"

    // —— 生成阶段四值（params._meta.phase；多帧承载挂账，常量先钉防漂移）——
    const val PHASE_STARTING_HOST = "STARTING_HOST"
    const val PHASE_LOADING_MODEL = "LOADING_MODEL"
    const val PHASE_QUEUING = "QUEUING"
    const val PHASE_GENERATING = "GENERATING"

    // —— 结构化失败十二码（error.data.status）——
    const val FAIL_MODEL_COLD = "MODEL_COLD"
    const val FAIL_RESOURCE_BUSY = "RESOURCE_BUSY"
    const val FAIL_HOST_OFFLINE = "HOST_OFFLINE"
    const val FAIL_HOST_TERMINATED = "HOST_TERMINATED"
    const val FAIL_BUDGET_EXCEEDED = "BUDGET_EXCEEDED"
    const val FAIL_UNAUTHORIZED = "UNAUTHORIZED"
    const val FAIL_RATE_LIMIT = "RATE_LIMIT"
    const val FAIL_CALLER_NOT_IN_FOREGROUND = "CALLER_NOT_IN_FOREGROUND"
    const val FAIL_USER_REJECTED = "USER_REJECTED"
    const val FAIL_ENGINE_FAILED = "ENGINE_FAILED"
    const val FAIL_DEVICE_THROTTLED = "DEVICE_THROTTLED"
    const val FAIL_PREEMPTED_BY_HOST = "PREEMPTED_BY_HOST"
}

/** 输入预算线（超线诚实降级 BUDGET_EXCEEDED——禁静默截断产废文；mcp-blob:// 留二期）。 */
const val K_AI_INPUT_MAX_BYTES = 128 * 1024

/** QoS 抢占 / 并发满载的建议退避缺省（毫秒；仅提示非承诺）。 */
const val K_AI_DEFAULT_RETRY_AFTER_MS = 3000L

/** 结构化失败（受理链唯一异常出口；[status] = 十二码之一）。 */
class AiCompleteFailure(
    val status: String,
    message: String,
    val retryAfterMs: Long? = null,
) : Exception(message)

/** ai/complete config 声明字段（契约 api.md §8.1；未声明字段取宿主默认）。 */
data class AiCompleteConfig(
    val maxTokens: Int? = null,
    val temperature: Double? = null,
    val responseFormat: String? = null,
) {
    /** maxTokens 缺省宿主默认（Dart cfg.effectiveMaxTokens 同构 512）。 */
    val effectiveMaxTokens: Int get() = maxTokens ?: 512

    companion object {
        /** params.config 解析（宽松：非 object/非声明字段取默认；maxTokens ≤0 无效）。 */
        fun fromParams(raw: JsonElement?): AiCompleteConfig {
            if (raw == null || !raw.isJsonObject) return AiCompleteConfig()
            val o = raw.asJsonObject
            val max = o.get("maxTokens")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asNumber
            val temp = o.get("temperature")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asNumber
            val rf = o.get("responseFormat")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            return AiCompleteConfig(
                maxTokens = max?.toInt()?.takeIf { it > 0 },
                temperature = temp?.toDouble(),
                responseFormat = rf,
            )
        }
    }
}

/** D1 路由腿（设备主裁决；调用方无权强制）。 */
enum class AiRouteLeg { ON_DEVICE, CLOUD }

/** 端侧可用性三态（Dart OnDeviceCapabilityAvailability 同构）。 */
enum class AiAvailability { READY, COLD, UNAVAILABLE }

/**
 * per-caller 能力档案端口（v1 两轴：revoked = 冻结；quota = per-caller 配额。
 * 违规计数/前台探针挂账——全量档案面归 AppCapabilityRegistry 移植批）。
 */
data class AiCallerProfile(
    val revoked: Boolean = false,
    val quota: SupplyQuota? = null,
)

/**
 * 端侧推理腿最小端口（:app 装配期注入引擎面；临时会话语义由实现保证）。
 * null 腿 = 端侧未装配（缺省路由回云腿）。
 */
interface AiOnDeviceLeg {
    val availability: AiAvailability

    /** 单发推理：返回完整正文（临时会话——无历史、无记忆注入）。 */
    fun complete(instruction: String, input: String, config: AiCompleteConfig): String
}

/** 硬件探针快照（HardwareGuard 端侧腿前置拦截；null 字段 = 未知放行）。 */
data class AiHardwareProbe(val thermalStatus: Int?, val batteryPct: Int?, val isCharging: Boolean?)

/**
 * 在途条目（ai/cancel / K17 死亡 / QoS 抢占的寻址单元）。
 */
class AiInFlight internal constructor(
    /** 寻址键（注册表主键；Binder 路为原始请求 id，HTTP 路为宿主生成键）。 */
    val key: String,
    val callerKey: String,
    /** 原语取消钩子（订阅建立后注入；null = 尚未订阅）。 */
    internal var cancel: (() -> Unit)? = null,
) {
    /** 终态已定（终帧已发 / 已作废）——竞态防御位。 */
    internal var ended = false

    /** QoS 抢占（终帧已在抢占时刻发出，迟到的产出丢弃）。 */
    internal var preempted = false
}

/**
 * 对外 AI 能力统一受理链。装配点经 [configure]/[ensureConfigured] 注入两腿与
 * 治理件；未装配时实例以空腿存在（所有请求 HOST_OFFLINE——未装配即未达，
 * 禁伪造能力）。进程级单例：在途表与配额跨面共享，双实例即取消/抢占寻址分裂。
 */
class AiCompleteService internal constructor(
    private val onDevice: AiOnDeviceLeg?,
    private val cloudEngine: SamplingEngine?,
    private val quota: SupplyQuota?,
    private val routeResolver: (() -> AiRouteLeg)?,
    private val hardwareProbe: (() -> AiHardwareProbe?)?,
    /** per-caller 档案口（null = 未接线，走装配配额；缺档案回退装配配额）。 */
    private val profileOf: ((callerKey: String) -> AiCallerProfile?)?,
    private val nowMs: () -> Long,
    /** 供给任务池（批四：allow_deferred 冷态入池回执；null = 不收编，冷态即错误）。 */
    private val taskPool: SupplyTaskPool? = null,
    /** 违规计数冻结注册表（批五解冻面：null = 内建默认；生产 = 装配面注入带
     *  持久化挂位的实例——设置页治理面板与受理链同源）。 */
    violationRegistry: AiViolationRegistry? = null,
) {
    private val inflight = mutableMapOf<String, AiInFlight>()
    private val seq = AtomicLong(0)
    /** per-caller 违规计数冻结（批四：连续 BUDGET_EXCEEDED 达阈值冻结——UNAUTHORIZED）。 */
    private val violations = violationRegistry ?: AiViolationRegistry()

    /** 解冻（批五：唯一恢复出口=设置页治理面板——清冻结 + 计数归零）。 */
    fun unfreezeCaller(callerKey: String) = violations.unfreeze(callerKey)

    /** 冻结集合快照（设置页治理面板渲染面）。 */
    fun frozenCallers(): Set<String> = violations.frozenCallers()

    /** 观测面：在途请求数（测试/QoS 断言用）。 */
    val inflightCount: Int get() = synchronized(inflight) { inflight.size }

    // ---- 线级入口（两路反向帧汇点消费：Binder reverseHandler / HTTP onServerRequest） ----

    /**
     * ai/complete + ai/cancel 分派（同步单回值形状）。返回 result 帧载荷；
     * 失败抛 [McpRpcException]（-32000 + data.status 十二码——回程层统一转
     * error 帧）。非 AI method 返回 null（调用方回落既有反向钩子）。
     */
    /** 线级入口（两路反向帧汇点消费：Binder reverseHandler / HTTP onServerRequest）。
     *  [emit] = 帧间下发通道（多帧 _async 承载批：非 null 且请求带 progressToken
     *  时走异步分支——ack 帧即返、phase 帧下发、同 id 终帧；null = 同步单帧形状）。 */
    fun accept(
        method: String,
        params: JsonElement?,
        callerKeyFallback: String,
        emit: ((JsonObject) -> Unit)? = null,
    ): JsonObject? {
        if (method == AiWire.METHOD_COMPLETE) {
            return acceptComplete(params, callerKeyFallback, emit)
        }
        if (method == AiWire.METHOD_CANCEL) {
            return acceptCancel(params)
        }
        return null
    }

    /** v1 同步受理（多帧 _async 承载挂账——见类头注）。 */
    private fun acceptComplete(params: JsonElement?, callerKeyFallback: String, emit: ((JsonObject) -> Unit)?): JsonObject {
        val callerKey = callerKeyFallback.ifEmpty { "unknown" }
        val p = if (params != null && params.isJsonObject) params.asJsonObject else JsonObject()

        // ① 参数校验（契约 api.md §8.1）。
        val instruction = p.get("instruction")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        if (instruction.isNullOrBlank()) {
            throw McpRpcException(-32602, "缺少 instruction（任务指令）")
        }
        val input = p.get("input")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: throw McpRpcException(-32602, "缺少 input（待处理文本）")
        val cfg = AiCompleteConfig.fromParams(p.get("config"))

        // 多帧 _async 承载（emit 口批）：请求带 progressToken 且调用方有下行通道
        // → ack 即返 + 后台受理 + phase 帧下发 + 同 id 终帧（Dart ai_complete_service
        // _async 语义镜像）；否则同步单帧形状。
        val progressToken = extractProgressToken(p)
        if (emit != null && progressToken != null) {
            emitPhase(emit, progressToken, AiWire.PHASE_STARTING_HOST, 0)
            Thread {
                val out = runCatching {
                    execute(
                        instruction = instruction,
                        input = input,
                        cfg = cfg,
                        callerKey = callerKey,
                        onPhase = { phase, progress -> emitPhase(emit, progressToken, phase, progress) },
                    )
                }
                out.fold(
                    onSuccess = { r ->
                        emit(
                            JsonObject().apply {
                                addProperty("jsonrpc", "2.0")
                                add("id", progressToken)
                                add("result", JsonObject().apply {
                                    addProperty("content_type", "text")
                                    addProperty("text", r.text)
                                    addProperty("model", r.model)
                                })
                            },
                        )
                    },
                    onFailure = { e ->
                        val rpc = e as? McpRpcException
                        emit(
                            JsonObject().apply {
                                addProperty("jsonrpc", "2.0")
                                add("id", progressToken)
                                add("error", JsonObject().apply {
                                    addProperty("code", rpc?.code ?: -32603)
                                    addProperty("message", e.message ?: "")
                                })
                            },
                        )
                    },
                )
            }.apply { isDaemon = true }.start()
            return JsonObject().apply { addProperty("_async", true) } // ack 即返
        }

        // 联合态收编（契约 0.5.0 §8.7）：allow_deferred 缺省 false = 冷态同步错误
        //（零等待通道不装载）；true = 冷态入池回执（deferred 即「不等」语义）。
        val allowDeferred = p.get("allow_deferred")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        val out = execute(
            instruction = instruction,
            input = input,
            cfg = cfg,
            callerKey = callerKey,
            allowDeferred = allowDeferred,
        )
        return JsonObject().apply {
            addProperty("content_type", "text")
            addProperty("text", out.text)
            addProperty("model", out.model)
        }
    }

    /** params._meta.progressToken 提取（Dart isAsyncCapable 镜像：非空字符串或数字）。 */
    private fun extractProgressToken(p: JsonObject): JsonElement? =
        p.get("_meta")?.takeIf { it.isJsonObject }?.asJsonObject?.get("progressToken")
            ?.takeIf { it.isJsonPrimitive && (it.asJsonPrimitive.isString && it.asString.isNotEmpty() || it.asJsonPrimitive.isNumber) }

    /** phase 帧下发（Dart emitPhase 镜像：notifications/progress + _meta.phase）。 */
    private fun emitPhase(emit: (JsonObject) -> Unit, progressToken: JsonElement, phase: String, progress: Int) {
        emit(
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("method", "notifications/progress")
                add("params", JsonObject().apply {
                    add("progressToken", progressToken)
                    addProperty("progress", progress)
                    add("_meta", JsonObject().apply {
                        addProperty("phase", phase)
                    })
                })
            },
        )
    }

    /** ai/cancel（幂等）：命中在途 → 协作式取消并摘除；未命中/已终态 → 静默确认。 */
    private fun acceptCancel(params: JsonElement?): JsonObject {
        val p = if (params != null && params.isJsonObject) params.asJsonObject else JsonObject()
        val cancelId = p.get(AiWire.KEY_CANCEL_ID)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        if (cancelId.isNullOrEmpty()) {
            throw McpRpcException(-32602, "缺少 ${AiWire.KEY_CANCEL_ID}（被取消的请求 id）")
        }
        cancelInFlight(cancelId)
        return JsonObject()
    }

    /** 摘除并协作式取消单条在途（cancel 与死亡共用；不发终帧——调用方本地收口）。 */
    private fun cancelInFlight(cancelId: String) {
        val entry = synchronized(inflight) { inflight.remove(cancelId) } ?: return
        synchronized(entry) {
            if (entry.ended) return
            entry.ended = true
        }
        runCatching { entry.cancel?.invoke() }
            .onFailure { System.err.println("[DEGRADE] ai/cancel($cancelId): $it") }
    }

    /**
     * K17 死亡清理：调用方（callerKey）死亡 → 该 caller 全部在途协作式打断 +
     * 作废（产出即弃、不回程、不计频次）。挂点 = 传输层死亡通告。
     */
    fun callerDied(callerKey: String) {
        val entries = synchronized(inflight) {
            inflight.values.filter { it.callerKey == callerKey }.map { it.key }
        }
        for (key in entries) cancelInFlight(key)
    }

    /**
     * QoS 抢占：宿主自用会话进入时，对全部在途外部任务发协作式打断——立即回
     * PREEMPTED_BY_HOST 终态，迟到的产出丢弃（打断未生效不得假设算力已腾出，
     * K11 红线由引擎侧终态自收；禁重启引擎腾算力）。挂点 = 宿主端侧生成入口。
     */
    fun preemptAllForHostUse() {
        val entries = synchronized(inflight) { inflight.values.toList() }
        for (entry in entries) {
            // 抢占即摘除（迟到的产出丢弃，登记表不留残条——与 cancel 同一收口）。
            synchronized(inflight) { inflight.remove(entry.key) }
            synchronized(entry) {
                if (entry.ended) return@synchronized
                entry.ended = true
                entry.preempted = true
            }
            runCatching { entry.cancel?.invoke() }
                .onFailure { System.err.println("[DEGRADE] ai-preempt(${entry.key}): $it") }
        }
    }

    /**
     * sampling 适配壳核心（mcp 层经 `samplingRequestHandler(completeCore:)`
     * 注入——mcp 域禁反向依赖 ai 包，故以纯值函数跨界）。路由/配额/隔离与
     * ai/complete 同一份链（D2：禁双推理路径）。
     */
    fun completeCore(instruction: String, input: String, maxTokens: Int? = null, temperature: Double? = null): CoreCompletion {
        val out = execute(
            instruction = instruction,
            input = input,
            cfg = AiCompleteConfig(maxTokens = maxTokens, temperature = temperature),
            callerKey = "sampling-shell",
        )
        return CoreCompletion(text = out.text, model = out.model)
    }

    /** 受理链执行产出。 */
    data class CoreCompletion(val text: String, val model: String)

    // ---- 统一核心（ai/complete 受理 + sampling 适配壳共用；D2 收敛单源） ----

    private fun execute(
        instruction: String,
        input: String,
        cfg: AiCompleteConfig,
        callerKey: String,
        onPhase: ((String, Int) -> Unit)? = null,
        allowDeferred: Boolean = false,
    ): CoreCompletion {
        // ⓪ per-caller 档案 gate（v1 两轴）：冻结 = UNAUTHORIZED；档案配额覆盖装配配额。
        val profile = profileOf?.invoke(callerKey)
        if (profile?.revoked == true || violations.isRevoked(callerKey)) {
            throw aiFailure(AiWire.FAIL_UNAUTHORIZED, "本应用的 AI 借用权限已被冻结（连续内容违规）——可在 GoodHub 设置中申请解冻")
        }
        val effectiveQuota = profile?.quota ?: quota

        // ① 文本预算（128KB 线；UTF-8 字节口径）。超线 = 调用方侧违规（计数→冻结）。
        if (input.toByteArray(Charsets.UTF_8).size > K_AI_INPUT_MAX_BYTES) {
            violations.noteViolation(callerKey)
            throw aiFailure(
                AiWire.FAIL_BUDGET_EXCEEDED,
                "输入超 128KB 预算线（诚实降级：超线请求禁静默截断产废文）——请分段处理",
            )
        }

        // ② K22 配额：并发占用 → 频次预检（产出前）→ 产出才计入 → finally 释放。
        if (effectiveQuota != null && !effectiveQuota.acquire()) {
            throw aiFailure(
                AiWire.FAIL_RESOURCE_BUSY,
                "宿主受理槽占满（并发上限 ${effectiveQuota.maxConcurrent}），稍后重试",
                retryAfterMs = K_AI_DEFAULT_RETRY_AFTER_MS,
            )
        }
        try {
            onPhase?.invoke(AiWire.PHASE_QUEUING, 1)
            if (effectiveQuota != null) {
                val denial = effectiveQuota.checkFrequency(nowMs())
                if (denial != null) {
                    throw aiFailure(AiWire.FAIL_RATE_LIMIT, "调用方频次超限（滑动窗口次数制）", retryAfterMs = denial)
                }
            }

            // ③ D1 路由（设备主裁决；调用方无权强制）。
            val leg = routeResolver?.invoke() ?: defaultRoute()

            // ④ HardwareGuard（端侧腿前置拦截；探针不可用 = 放行——「未知 ≠ 已知有害」，
            // 真保护由 :engine 运行时护栏链兜底）。
            val out = if (leg == AiRouteLeg.ON_DEVICE) {
                onPhase?.invoke(AiWire.PHASE_LOADING_MODEL, 2)
                hardwareGuard()
                val device = onDevice ?: throw aiFailure(AiWire.FAIL_HOST_OFFLINE, "宿主端侧推理未装配")
                // 联合态收编（契约 0.5.0 §8.7）：冷态 + 显式 opt-in → 原子入池回执
                // （deferred 本身即「不等」语义；先于 fast-fail 与冷装载判定）。
                // callerKey 必填已由受理链保证（M5：无法寻址交付不受理）。
                if (device.availability == AiAvailability.COLD && allowDeferred && taskPool != null) {
                    val entry = taskPool.submit(callerKey, instruction, input)
                    if (entry != null) {
                        return CoreCompletion(
                            text = com.google.gson.Gson().toJson(
                                SupplyTaskPool.deferredReceipt(entry, nowMs()),
                            ),
                            model = "goodhub-on-device",
                        )
                    }
                    // 入池失败（per-caller/全局配额满等）回落同步错误语义（调用方自处）。
                }
                onPhase?.invoke(AiWire.PHASE_GENERATING, 3)
                runLeg(device.availability, "goodhub-on-device") { device.complete(instruction, input, cfg) }
            } else {
                onPhase?.invoke(AiWire.PHASE_GENERATING, 3)
                runCloud(instruction, input, cfg)
            }
            // K22 频次：仅实际产出计入（受理段失败/双腿皆缺不达此处，不计）。
            effectiveQuota?.countOutput(nowMs())
            // 违规计数：成功产出清零连续违规（「连续」= 中间无成功）。
            violations.reset(callerKey)
            return out
        } finally {
            effectiveQuota?.release()
        }
    }

    /** 缺省路由：端侧优先（零成本零云延迟），端腿未装配回云腿；双腿皆缺 = HOST_OFFLINE。 */
    private fun defaultRoute(): AiRouteLeg = when {
        onDevice != null -> AiRouteLeg.ON_DEVICE
        cloudEngine != null -> AiRouteLeg.CLOUD
        else -> throw aiFailure(AiWire.FAIL_HOST_OFFLINE, "宿主推理能力未装配（端侧/云端双腿皆缺）")
    }

    private fun hardwareGuard() {
        val probe = hardwareProbe ?: return
        val p = try {
            probe() ?: return
        } catch (e: Exception) {
            System.err.println("[DEGRADE] ai-hardware-guard probe: $e")
            return
        }
        val thermal = p.thermalStatus
        if (thermal != null && thermal >= 3) {
            throw aiFailure(AiWire.FAIL_DEVICE_THROTTLED, "设备温控 SEVERE+（硬件自保熔断，稍后重试）")
        }
        val battery = p.batteryPct
        if (battery != null && battery in 0..19 && p.isCharging == false) {
            throw aiFailure(AiWire.FAIL_DEVICE_THROTTLED, "电量低且未充电（硬件自保熔断，充电后重试）")
        }
    }

    /** 腿执行公共壳：冷态 fast-fail（零等待通道不装载，S16 懒加载边界）+ UNAVAILABLE 归引擎失败。 */
    private fun runLeg(availability: AiAvailability, model: String, block: () -> String): CoreCompletion {
        if (availability == AiAvailability.UNAVAILABLE) {
            throw aiFailure(AiWire.FAIL_ENGINE_FAILED, "端侧引擎不可用（装载终态失败）")
        }
        if (availability == AiAvailability.COLD) {
            // 状态预判（设计稿 §3.7 同步原子坍缩）：零等待调用方 + 非就绪 → 一 RTT
            // 结构化 fast-fail，零排队消耗（后台冷装载不被自动满足；异步形态挂账）。
            throw aiFailure(AiWire.FAIL_MODEL_COLD, "端侧引擎冷态（零等待通道不装载）——请转异步形态等冷启动")
        }
        val text = block()
        if (text.isBlank()) throw aiFailure(AiWire.FAIL_ENGINE_FAILED, "端侧产出为空")
        return CoreCompletion(text = text, model = model)
    }

    /**
     * 云腿执行（BYOK）。**响应式承载体**：v1 云腿未承载约束解码，responseFormat
     * 声明即显式拒服务（S17b 红线：结构化场景禁无约束降级档——无约束产物必然
     * 解析失败，禁静默产出废文）。
     */
    private fun runCloud(instruction: String, input: String, cfg: AiCompleteConfig): CoreCompletion {
        val cloud = cloudEngine ?: throw aiFailure(AiWire.FAIL_HOST_OFFLINE, "宿主云端推理未装配（BYOK 未配置）")
        if (cfg.responseFormat != null) {
            throw aiFailure(
                AiWire.FAIL_ENGINE_FAILED,
                "云端腿 v1 未承载约束解码（responseFormat）——结构化场景请走端侧路由（设备主裁决）或去除 responseFormat 声明",
            )
        }
        val messages = listOf<ChatMessageData>(
            goodhub.core.mcp.SystemChatMessage(instruction),
            goodhub.core.mcp.UserChatMessage(input),
        )
        val buf = StringBuilder()
        try {
            for (chunk in cloud.sendText(messages, cfg.effectiveMaxTokens)) buf.append(chunk)
        } catch (e: McpRpcException) {
            throw e
        } catch (e: Exception) {
            throw aiFailure(AiWire.FAIL_ENGINE_FAILED, "云端推理失败: $e")
        }
        val text = buf.toString().trim()
        if (text.isEmpty()) throw aiFailure(AiWire.FAIL_ENGINE_FAILED, "云端产出为空")
        return CoreCompletion(text = text, model = "goodhub-cloud")
    }

    /** in-flight 注册（可打断腿用；key 冲突 = 生成键去重，v1 同步路径不注册）。 */
    internal fun registerInFlight(callerKey: String, requestId: String?): AiInFlight {
        val key = requestId ?: "ai_${seq.incrementAndGet()}"
        val entry = AiInFlight(key, callerKey)
        synchronized(inflight) { inflight[key] = entry }
        return entry
    }

    /** 结构化 McpRpcException（受理链唯一异常出口）。 */
    private fun aiFailure(status: String, message: String, retryAfterMs: Long? = null): McpRpcException {
        val data = JsonObject().apply {
            addProperty("status", status)
            retryAfterMs?.let { addProperty(AiWire.KEY_RETRY_AFTER_MS, it) }
        }
        return McpRpcException(AiWire.FAILURE_RPC_CODE, message, data)
    }

    companion object {
        @Volatile
        private var _instance: AiCompleteService? = null

        /** 进程级单例（反向请求接线经 [configure] 注入能力）。 */
        val instance: AiCompleteService
            get() = _instance ?: AiCompleteService(
                onDevice = null, cloudEngine = null, quota = null,
                routeResolver = null, hardwareProbe = null, profileOf = null, nowMs = { System.currentTimeMillis() },
            ).also { _instance = it }

        /** 装配点注入（幂等覆盖：装配只发生在启动期，运行中重配属异常路径）。 */
        fun configure(
            onDevice: AiOnDeviceLeg?,
            cloudEngine: SamplingEngine?,
            quota: SupplyQuota?,
            routeResolver: (() -> AiRouteLeg)? = null,
            hardwareProbe: (() -> AiHardwareProbe?)? = null,
            profileOf: ((callerKey: String) -> AiCallerProfile?)? = null,
            nowMs: () -> Long = { System.currentTimeMillis() },
            taskPool: SupplyTaskPool? = null,
            violationRegistry: AiViolationRegistry? = null,
        ) {
            _instance = AiCompleteService(
                onDevice, cloudEngine, quota, routeResolver, hardwareProbe, profileOf, nowMs, taskPool, violationRegistry,
            )
        }

        /** 测试复位。 */
        internal fun resetForTest() {
            _instance = null
        }
    }
}
