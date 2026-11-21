package goodhub.core.loop

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.test.Test

/**
 * 轮内结果回调向量钉（2026-11-21 真机验收③修）：onToolResult 必须在执行点即时携带
 * 终态结果（含 breaker 回填）触发——禁消费方等 run 返回后重放事件再补挂 transcript
 * （多轮同步 Loop 下中间轮 send 前缺 ToolResult = 模型看不到工具结果）。
 */
class AgentLoopToolResultCallbackTest {

    /** 引擎脚本：第 1 轮发工具调用，第 2 轮纯文本收尾——记录回调相对轮次的触发时机。 */
    private val twoRoundEngine = Engine { round ->
        if (round == 0) listOf(
            EngineEvent.ToolCallFrame("call_1", "dummy__reverseDemo", "{\"prompt\":\"hi\"}"),
            EngineEvent.Done("toolCalls"),
        )
        else listOf(EngineEvent.TextFrame("round2"), EngineEvent.Done("stop"))
    }

    @Test
    fun `onToolResult 在轮内执行点即时触发`() {
        val seen = mutableListOf<Pair<Int, String>>() // roundIndex:content
        var currentRound = -1
        val loop = AgentLoop(
            engine = Engine { r ->
                currentRound = r
                twoRoundEngine.round(r)
            },
            executor = { ToolResult("sampling result: ok", isError = false) },
            onToolResult = { _, r -> seen.add(currentRound to r.content) },
        )
        loop.run("sys", "user")
        // 回调发生在工具执行轮（round 0）内，而非 run 返回后——时机即契约。
        assertEquals(listOf(0 to "sampling result: ok"), seen)
    }

    @Test
    fun `onToolResult 携带 breaker 回填终态`() {
        val seen = mutableListOf<ToolResult>()
        val loop = AgentLoop(
            engine = Engine {
                listOf(
                    EngineEvent.ToolCallFrame("call_1", "dummy__x", "{}"),
                    EngineEvent.Done("stop"),
                )
            },
            executor = { ToolResult("boom", isError = true) },
            blockDelegate = object : BlockDelegate {
                override fun onBreakerTripped(toolName: String, consecutiveFailures: Int): String? = "手动回填"
            },
            breakerThreshold = 1,
            onToolResult = { _, r -> seen.add(r) },
        )
        loop.run("sys", "user")
        assertEquals(1, seen.size)
        assertEquals("手动回填", seen[0].content)
        assertTrue(!seen[0].isError)
    }

    @Test
    fun `onToolResult 缺省 null 不影响既有语义`() {
        val loop = AgentLoop(
            engine = Engine { listOf(EngineEvent.TextFrame("t"), EngineEvent.Done("stop")) },
            executor = { ToolResult("x", isError = false) },
        )
        val out = loop.run("sys", "user")
        assertEquals("done:turns=1,reason=stop,text=t", out.last().let { e ->
            (e as? LoopFinished)?.let { "done:turns=${it.turns},reason=${it.reason},text=${it.text}" }
        })
    }
}
