package goodhub.core.loop

import com.google.gson.Gson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.fail
import kotlin.test.Test

/**
 * golden 向量单副本驱动（P1｜4）：与 Dart 侧 test/golden/golden_stream_replay_test.dart
 * 同构的重放执行器，共用同一份向量 JSON（仓根 test/golden/stream_replay_vectors.json，
 * 唯一物理副本）——禁硬编码镜像。
 * 铁律：向量 expect 为只读契约——红=实现漂移或转录错误，修实现或走语义评审，禁改向量迁就。
 */
class StreamReplayVectorTest {
    private val cases: List<Map<String, *>> by lazy {
        // P5 后单副本落 :core 测试资源（Dart 面退役，仓根 test/golden 已随 P5 删除）。
        val stream = java.util.Objects.requireNonNull(
            StreamReplayVectorTest::class.java.getResourceAsStream("/golden/stream_replay_vectors.json"),
        ) { "向量 JSON 缺失：core/src/test/resources/golden/stream_replay_vectors.json" }
        val root = Gson().fromJson(stream.reader(), Map::class.java) as Map<String, *>
        @Suppress("UNCHECKED_CAST")
        root["cases"] as List<Map<String, *>>
    }

    private fun str(x: Any?) = x as String?
    private fun num(x: Any?) = (x as Number?)?.toInt()

    private fun render(events: List<AgentLoopEvent>): List<String> = events.map { e ->
        when (e) {
            is LoopTextDelta -> "text:${e.text}"
            is LoopThinkingDelta -> "thinking:${e.text}" // 思考轨帧（D8：展示 only，不进正文流）
            LoopToolProgress -> "progress"
            is LoopToolCallStarted -> "started:${e.call.name}"
            is LoopToolCallFinished -> "finished:${e.call.name}|${e.result.content}|err=${e.result.isError}"
            is LoopFinished -> "done:turns=${e.turns},reason=${e.reason},text=${e.text}"
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun runCase(c: Map<String, *>): Pair<List<String>, Int> {
        val script = c["engineScript"] as List<List<Map<String, *>>>
        var calls = 0
        val engine = Engine { _ ->
            val idx = calls++
            if (idx >= script.size) fail("多出的一轮推理（第 ${idx + 1} 轮）——时序与脚本不符")
            script[idx].mapNotNull { e ->
                when {
                    e["abort"] == true -> EngineEvent.AbortMarker
                    e["toolCall"] is Map<*, *> -> {
                        val tc = e["toolCall"] as Map<String, *>
                        EngineEvent.ToolCallFrame(str(tc["id"])!!, str(tc["name"])!!)
                    }
                    e["text"] is String -> EngineEvent.TextFrame(e["text"] as String)
                    else -> EngineEvent.Done(e["done"] as String)
                }
            }
        }
        val results = c["executorResults"] as List<Map<String, *>>
        lateinit var loop: AgentLoop
        var execIndex = 0
        val throwMessage = str(c["executorThrowMessage"])
        val emitProgress = c["executorEmitProgress"] as List<Map<String, *>>? ?: emptyList()
        val abortIndex = num(c["abortAfterToolExecutionIndex"])
        val executor = ToolExecutor { call ->
            val i = execIndex++
            emitProgress.filter { num(it["executeIndex"]) == i }
                .forEach { loop.emitToolProgress(str(it["name"])!!) }
            if (i == 0) throwMessage?.let { throw Exception(it) }
            if (i == abortIndex) loop.abort()
            val r = results[if (i < results.size) i else results.size - 1]
            ToolResult(str(r["content"])!!, (r["isError"] as Boolean? ?: false))
        }
        var reports = 0
        val delegate = object : BlockDelegate {
            override fun onBreakerTripped(toolName: String, consecutiveFailures: Int): String? {
                reports++
                return str(c["manualResultForBreaker"])
            }
        }
        loop = AgentLoop(
            engine = engine,
            executor = executor,
            blockDelegate = delegate,
            breakerThreshold = num(c["breakerThreshold"]) ?: 3,
            maxTurns = num(c["maxTurns"]) ?: 8,
        )
        val events: List<AgentLoopEvent> = try {
            loop.run(systemPrompt = "s", userPrompt = "u")
        } catch (ex: InferenceException) {
            if (c["expectException"] == null) throw ex
            // 镜像 Dart 流式语义：异常前已发射的事件计入快照
            loop.lastEvents
        }
        val expect = c["expect"] as Map<String, *>
        assertEquals((expect["snapshot"] as List<String>), render(events))
        assertEquals(num(expect["engineCalls"]), calls)
        num(expect["breakerReports"])?.let { assertEquals(it, reports, "熔断触发次数须与源测试断言逐字段一致") }
        return render(events) to calls
    }

    @Test
    fun replay_all_cases() {
        assertTrue(cases.isNotEmpty(), "向量集不可为空")
        for (c in cases) runCase(c)
    }
}
