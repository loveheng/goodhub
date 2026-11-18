package goodhub.probe

/**
 * P0 抽纯可行性探针：AgentLoop 事件流语义的 pure JVM Kotlin 镜像
 * （设计稿 native-migration.md §3 P0｜10）。
 *
 * 语义源 = test/golden/stream_replay_vectors.json 十 case。探针为最小可运行
 * 闭环：引擎脚本/执行器为同步注入面（真实现为 Flow/coroutines，属 P1）。
 */
sealed interface AgentLoopEvent
data class LoopTextDelta(val text: String) : AgentLoopEvent
object LoopToolProgress : AgentLoopEvent
data class LoopToolCallStarted(val call: ToolCall) : AgentLoopEvent
data class LoopToolCallFinished(val call: ToolCall, val result: ToolResult) : AgentLoopEvent
data class LoopFinished(val text: String, val turns: Int, val reason: String) : AgentLoopEvent

data class ToolCall(val id: String, val name: String)
data class ToolResult(val content: String, val isError: Boolean)

/** 引擎单轮事件：toolCall 帧或文本帧；done 结算一轮。 */
sealed interface EngineEvent {
    data class ToolCallFrame(val id: String, val name: String) : EngineEvent
    data class TextFrame(val text: String) : EngineEvent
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
) {
    private var aborted = false
    private var activeCall: ToolCall? = null
    private lateinit var events: MutableList<AgentLoopEvent>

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
                    is EngineEvent.ToolCallFrame -> {
                        val call = ToolCall(e.id, e.name)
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
