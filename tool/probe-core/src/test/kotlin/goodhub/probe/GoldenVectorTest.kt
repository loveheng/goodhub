package goodhub.probe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 渲染规则与 Dart 侧 _render 同构（golden rules › snapshot）。 */
private fun render(events: List<AgentLoopEvent>): List<String> = events.map { e ->
    when (e) {
        is LoopTextDelta -> "text:${e.text}"
        LoopToolProgress -> "progress"
        is LoopToolCallStarted -> "started:${e.call.name}"
        is LoopToolCallFinished -> "finished:${e.call.name}|${e.result.content}|err=${e.result.isError}"
        is LoopFinished -> "done:turns=${e.turns},reason=${e.reason},text=${e.text}"
    }
}

/** stream_replay_vectors.json 十 case 的 Kotlin 镜像（期望值逐字转录）。 */
class GoldenVectorTest {
    private class ScriptedEngine(vararg rounds: List<EngineEvent>) : Engine {
        val script = rounds.toList()
        var calls = 0
        override fun round(round: Int): List<EngineEvent> {
            calls++
            return script[round]
        }
    }

    /** 可注入钩子的执行器：abort 钩子镜像 Dart beforeReturn；progress 钩子镜像 onExecute 发射。 */
    private class ScriptedExecutor(
        val results: List<ToolResult>,
        val abortOnIndex: Int? = null,
        val abortHook: (() -> Unit)? = null,
        val progressEmits: List<String>? = null,
        val progressHook: ((String) -> Unit)? = null,
        val throwMessage: String? = null,
    ) : ToolExecutor {
        var index = 0
        override fun execute(call: ToolCall): ToolResult {
            val i = index++
            if (i == 0) {
                progressEmits?.forEach { progressHook?.invoke(it) }
                if (abortOnIndex != null) abortHook?.invoke()
            }
            throwMessage?.let { throw Exception(it) }
            return results[i.coerceAtMost(results.size - 1)]
        }
    }

    private class Delegate : BlockDelegate {
        var manual: String? = null
        val reports = mutableListOf<Pair<String, Int>>()
        override fun onBreakerTripped(toolName: String, consecutiveFailures: Int): String? {
            reports.add(toolName to consecutiveFailures)
            return manual
        }
    }

    private fun toolRound(id: String, name: String) =
        listOf(EngineEvent.ToolCallFrame(id, name), EngineEvent.Done("toolCalls"))

    private fun textRound(s: String) = listOf(EngineEvent.TextFrame(s), EngineEvent.Done("stop"))

    @Test
    fun happy_tool_round() {
        val engine = ScriptedEngine(toolRound("call_1", "good__a"), textRound("完成"))
        val loop = AgentLoop(engine, ScriptedExecutor(listOf(ToolResult("r1", false))))
        assertEquals(
            listOf("started:good__a", "finished:good__a|r1|err=false", "text:完成", "done:turns=2,reason=stop,text=完成"),
            render(loop.run("s", "u")),
        )
        assertEquals(2, engine.calls)
    }

    @Test
    fun abort_mid_tool() {
        lateinit var loop: AgentLoop
        val engine = ScriptedEngine(toolRound("call_1", "good__a"))
        val executor = ScriptedExecutor(
            listOf(ToolResult("r1", false)),
            abortOnIndex = 0,
            abortHook = { loop.abort() },
        )
        loop = AgentLoop(engine, executor)
        assertEquals(
            listOf("started:good__a", "finished:good__a|r1|err=false", "done:turns=1,reason=stop,text="),
            render(loop.run("s", "u")),
        )
        assertEquals(1, engine.calls)
    }

    @Test
    fun reject_structured_backfill() {
        val engine = ScriptedEngine(toolRound("call_1", "good__a"), textRound("收到拒绝，不再调用"))
        val delegate = Delegate() // user_rejected isError=false 不进熔断
        val loop = AgentLoop(
            engine,
            ScriptedExecutor(listOf(ToolResult("""{"status":"user_rejected","reason":"用户拒绝"}""", false))),
            delegate,
        )
        assertEquals(
            listOf(
                "started:good__a",
                """finished:good__a|{"status":"user_rejected","reason":"用户拒绝"}|err=false""",
                "text:收到拒绝，不再调用",
                "done:turns=2,reason=stop,text=收到拒绝，不再调用",
            ),
            render(loop.run("s", "u")),
        )
        assertEquals(0, delegate.reports.size)
    }

    @Test
    fun watchdog_breaker_manual_takeover() {
        val engine = ScriptedEngine(toolRound("call_1", "good__a"), toolRound("call_2", "good__a"), textRound("已接管"))
        val delegate = Delegate().apply { manual = "人工接管结果" }
        val loop = AgentLoop(
            engine,
            ScriptedExecutor(listOf(ToolResult("boom-1", true), ToolResult("boom-2", true))),
            delegate,
            breakerThreshold = 2,
        )
        assertEquals(
            listOf(
                "started:good__a",
                "finished:good__a|boom-1|err=true",
                "started:good__a",
                "finished:good__a|人工接管结果|err=false",
                "text:已接管",
                "done:turns=3,reason=stop,text=已接管",
            ),
            render(loop.run("s", "u")),
        )
        assertEquals(1, delegate.reports.size)
    }

    @Test
    fun pure_text_single_round() {
        val loop = AgentLoop(ScriptedEngine(textRound("你好")), ScriptedExecutor(emptyList()))
        assertEquals(
            listOf("text:你好", "done:turns=1,reason=stop,text=你好"),
            render(loop.run("s", "u")),
        )
    }

    @Test
    fun tool_executor_throw_continue() {
        val engine = ScriptedEngine(toolRound("call_1", "f"), textRound("done"))
        val executor = ScriptedExecutor(emptyList(), throwMessage = "炸了")
        val loop = AgentLoop(engine, executor)
        assertEquals(
            listOf(
                "started:f",
                "finished:f|工具执行失败: Exception: 炸了|err=true",
                "text:done",
                "done:turns=2,reason=stop,text=done",
            ),
            render(loop.run("s", "u")),
        )
    }

    @Test
    fun step_wall_max_turns() {
        val engine = ScriptedEngine(toolRound("c1", "f"), toolRound("c2", "f"), toolRound("c3", "f"))
        val loop = AgentLoop(engine, ScriptedExecutor(listOf(ToolResult("r1", false))), maxTurns = 2)
        assertFailsWith<InferenceException> { loop.run("s", "u") }
        assertEquals(2, engine.calls)
    }

    @Test
    fun progress_bridge_name_filter() {
        val engine = ScriptedEngine(toolRound("c1", "slow_tool"), textRound("完成"))
        lateinit var loop: AgentLoop
        val executor = ScriptedExecutor(
            listOf(ToolResult("r1", false)),
            progressEmits = listOf("slow_tool", "slow_tool", "other_tool"),
            progressHook = { loop.emitToolProgress(it) },
        )
        loop = AgentLoop(engine, executor)
        assertEquals(
            listOf(
                "started:slow_tool",
                "progress",
                "progress",
                "finished:slow_tool|r1|err=false",
                "text:完成",
                "done:turns=2,reason=stop,text=完成",
            ),
            render(loop.run("s", "u")),
        )
    }

    @Test
    fun abort_tool_boundary_two_rounds() {
        lateinit var loop: AgentLoop
        val engine = ScriptedEngine(toolRound("c1", "f"), toolRound("c2", "f"))
        val executor = ScriptedExecutor(
            listOf(ToolResult("r1", false)),
            abortOnIndex = 0,
            abortHook = { loop.abort() },
        )
        loop = AgentLoop(engine, executor)
        assertEquals(
            listOf("started:f", "finished:f|r1|err=false", "done:turns=1,reason=stop,text="),
            render(loop.run("s", "u")),
        )
        assertTrue(engine.calls == 1, "c2 轮不再发起")
    }

    @Test
    fun abort_mid_engine_stream() {
        val loop = AgentLoop(
            ScriptedEngine(
                listOf(
                    EngineEvent.TextFrame("部分"),
                    EngineEvent.AbortMarker,
                    EngineEvent.TextFrame("不该出现的尾巴"),
                    EngineEvent.Done("stop"),
                ),
            ),
            ScriptedExecutor(emptyList()),
        )
        assertEquals(
            listOf("text:部分", "done:turns=1,reason=stop,text=部分"),
            render(loop.run("s", "u")),
        )
    }
}
