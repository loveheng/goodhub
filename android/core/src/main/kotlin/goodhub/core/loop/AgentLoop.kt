package goodhub.core.loop

/**
 * AgentLoop 事件流语义的 pure JVM Kotlin 正式实现（P1 首链，设计稿
 * native-migration.md §3 P1）。
 *
 * 语义源 = :core 测试资源 golden/stream_replay_vectors.json（单副本向量，P5 后
 * 归原生侧；原仓根 test/golden/ 随 Dart 面退役删除）。本件由 P0 探针
 * tool/probe-core 镜像转正而来；禁 Flutter/Android
 * 穿透，引擎/执行器为同步注入面（coroutines/Flow 化随后续链推进）。
 */
sealed interface AgentLoopEvent
data class LoopTextDelta(val text: String) : AgentLoopEvent
/** 思考轨 delta（展示 only；不进气泡正文与 transcript）。 */
data class LoopThinkingDelta(val text: String) : AgentLoopEvent
object LoopToolProgress : AgentLoopEvent
data class LoopToolCallStarted(val call: ToolCall) : AgentLoopEvent
data class LoopToolCallFinished(val call: ToolCall, val result: ToolResult) : AgentLoopEvent
data class LoopFinished(val text: String, val turns: Int, val reason: String) : AgentLoopEvent

/** 模型工具调用（架构债 #29 补线加性扩约：argumentsJson 供执行链消费，缺省 "{}" 兼容存量构造面）。 */
data class ToolCall(val id: String, val name: String, val argumentsJson: String = "{}")
data class ToolResult(val content: String, val isError: Boolean)

/** 引擎单轮事件：toolCall 帧或文本帧；done 结算一轮。 */
sealed interface EngineEvent {
    /** argumentsJson：聚合结算帧携带全量入参（分片聚合由引擎适配层收口，每调用恰一帧）。 */
    data class ToolCallFrame(val id: String, val name: String, val argumentsJson: String = "{}") : EngineEvent
    data class TextFrame(val text: String) : EngineEvent
    /** 思考轨帧（reasoning_content；展示 only，不进 transcript——D8 契约）。 */
    data class ThinkingFrame(val text: String) : EngineEvent
    data class Done(val reason: String) : EngineEvent
    /** 流中标记：触发 abort，其后事件照常产生、由 loop 丢弃。 */
    object AbortMarker : EngineEvent
}

fun interface Engine {
    fun round(round: Int): List<EngineEvent>
}

fun interface ToolExecutor {
    fun execute(call: ToolCall): ToolResult
}

interface BlockDelegate {
    /** null = 缺省 SkipOnce；非 null = ManualResult 回填。 */
    fun onBreakerTripped(toolName: String, consecutiveFailures: Int): String?
}

class InferenceException(message: String) : RuntimeException(message)

class AgentLoop(
    private val engine: Engine,
    private val executor: ToolExecutor,
    private val blockDelegate: BlockDelegate? = null,
    private val breakerThreshold: Int = 3,
    private val maxTurns: Int = 8,
    /** 轮内结果回调（2026-11-21 真机验收③修）：执行点即时回填（含 breaker 回填终态），
     *  禁消费方等 run 返回后重放事件再补挂——多轮同步 Loop 下 transcript 会缺 ToolResult。 */
    private val onToolResult: ((call: ToolCall, result: ToolResult) -> Unit)? = null,
) {
    private var aborted = false
    private var activeCall: ToolCall? = null
    private lateinit var events: MutableList<AgentLoopEvent>

    /** 异常中断时已产出的事件（镜像 Dart 流式语义：异常前已发射的事件不回收）。 */
    val lastEvents: List<AgentLoopEvent>
        get() = if (::events.isInitialized) events.toList() else emptyList()

    fun abort() {
        aborted = true
    }

    /** 进度帧（镜像 Dart emitToolProgress）：名字与活跃调用不匹配的帧丢弃。 */
    fun emitToolProgress(name: String) {
        if (activeCall?.name == name) events.add(LoopToolProgress)
    }

    fun run(systemPrompt: String, userPrompt: String): List<AgentLoopEvent> {
        val out = mutableListOf<AgentLoopEvent>()
        events = out
        val text = StringBuilder()
        var turns = 0
        var consecutiveFailures = 0
        fun finalize() = out.add(LoopFinished(text.toString(), turns, "stop"))

        while (true) {
            if (aborted) {
                finalize()
                return out
            }
            if (turns >= maxTurns) {
                throw InferenceException("maxTurns($maxTurns) 耗尽仍要求工具")
            }
            var requiresTool = false
            for (e in engine.round(turns)) {
                if (aborted) break // 中止后的引擎事件照常产生、由 loop 丢弃
                when (e) {
                    is EngineEvent.TextFrame -> {
                        text.append(e.text)
                        out.add(LoopTextDelta(e.text))
                    }
                    is EngineEvent.ThinkingFrame -> out.add(LoopThinkingDelta(e.text))
                    is EngineEvent.ToolCallFrame -> {
                        val call = ToolCall(e.id, e.name, e.argumentsJson)
                        events.add(LoopToolCallStarted(call))
                        activeCall = call
                        val result = try {
                            executor.execute(call)
                        } catch (ex: Exception) {
                            // 镜像 Dart 包装前缀（golden rules › executor_throw，[P0-8/1] 同轮固化）
                            ToolResult("工具执行失败: Exception: ${ex.message}", isError = true)
                        }
                        consecutiveFailures = if (result.isError) consecutiveFailures + 1 else 0
                        var backfill = result
                        if (consecutiveFailures >= breakerThreshold) {
                            val manual = blockDelegate?.onBreakerTripped(call.name, consecutiveFailures)
                            if (manual != null) backfill = ToolResult(manual, isError = false)
                        }
                        events.add(LoopToolCallFinished(call, backfill))
                        onToolResult?.invoke(call, backfill)
                        activeCall = null
                    }
                    is EngineEvent.Done -> requiresTool = e.reason == "toolCalls"
                    is EngineEvent.AbortMarker -> abort()
                }
            }
            turns++
            if (aborted || requiresTool.not()) {
                finalize()
                return out
            }
        }
    }
}
