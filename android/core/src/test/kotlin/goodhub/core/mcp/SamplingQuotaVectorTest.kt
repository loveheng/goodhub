package goodhub.core.mcp

import com.google.gson.JsonParser
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * sampling 配额族向量候选（P2｜1，源 = lib/mcp/sampling.dart 实测行为锚定；
 * 待人工过目固化）。
 */
class SamplingQuotaVectorTest {
    private val t0: Instant = Instant.ofEpochMilli(1_000_000_000_000)

    private fun quota(vararg poolCaps: Pair<String, Int>) =
        SamplingQuota(maxPerWindow = 2, window = Duration.ofMinutes(60), caps = poolCaps.toMap())

    @Test
    fun tryConsumeWindowExhaustion() {
        val q = quota()
        assertNull(q.tryConsume("s", t0))
        assertNull(q.tryConsume("s", t0.plusSeconds(1)))
        // 窗口内第三次 → 拒绝，建议等首发过期
        val denial = q.tryConsume("s", t0.plusSeconds(2))
        assertNotNull(denial)
        assertTrue(denial > Duration.ZERO)
    }

    @Test
    fun tryConsumeWindowSlide() {
        val q = quota()
        assertNull(q.tryConsume("s", t0))
        assertNull(q.tryConsume("s", t0.plusSeconds(1)))
        // 首条滑出窗口后腾出额度
        assertNull(q.tryConsume("s", t0.plus(Duration.ofMinutes(61))))
    }

    @Test
    fun poolWhitelistGuardsForgery() {
        val q = quota("instant" to 60)
        // 未登记 pool → 归默认池与 serverKey 共享额度
        assertNull(q.tryConsume("s", t0, pool = "fake"))
        assertNull(q.tryConsume("s", t0, pool = "fake"))
        val denial = q.tryConsume("s", t0, pool = "fake")
        assertNotNull(denial) // 伪造 pool 名未绕过默认池限额
        // 登记档位独立分池
        assertTrue(q.tryConsume("s", t0, pool = "instant") == null)
    }

    @Test
    fun peekDoesNotConsume() {
        val q = quota()
        assertNull(q.tryConsume("s", t0))
        assertNull(q.peek("s", t0.plusSeconds(1))) // 未满，预检通过
        assertNull(q.tryConsume("s", t0.plusSeconds(1)))
        assertNotNull(q.peek("s", t0.plusSeconds(2))) // 满了
        assertEquals(2, q.snapshotHits(t0.plusSeconds(2))["s"]?.size) // 预检未多扣
    }

    @Test
    fun snapshotRestoreRoundtrip() {
        val q = quota()
        q.tryConsume("s", t0)
        q.tryConsume("s", t0.plusSeconds(1))
        val snap = q.snapshotHits(t0.plusSeconds(1))
        val restored = quota()
        restored.restoreHits(snap)
        // 恢复后额度延续：第三次拒绝
        assertNotNull(restored.tryConsume("s", t0.plusSeconds(2)))
    }

    // —— samplingRequestHandler：参数违规/未知方法/配额超限 ——
    private fun handler(q: SamplingQuota = quota(), core: SamplingCompleteCore? = null) =
        samplingRequestHandler(
            engine = object : SamplingEngine {
                override val name = "test-engine"
                override fun sendText(messages: List<ChatMessageData>, maxTokens: Int) = listOf("hi")
            },
            quota = q,
            serverKey = "s",
            completeCore = core,
            now = { t0 },
        )

    @Test
    fun handlerUnknownMethod() {
        val e = kotlin.test.assertFailsWith<McpRpcException> {
            handler().handle("sampling/other", null, null)
        }
        assertEquals(-32601, e.code)
    }

    @Test
    fun handlerMissingMessages() {
        val e = kotlin.test.assertFailsWith<McpRpcException> {
            handler().handle("sampling/createMessage", JsonParser.parseString("{}"), null)
        }
        assertEquals(-32602, e.code)
    }

    @Test
    fun handlerQuotaDeniedCarriesRetryHint() {
        val q = quota()
        q.tryConsume("s", t0)
        q.tryConsume("s", t0)
        val e = kotlin.test.assertFailsWith<McpRpcException> {
            handler(q).handle(
                "sampling/createMessage",
                JsonParser.parseString("""{"messages":[{"role":"user","content":{"type":"text","text":"hi"}}]}"""),
                null,
            )
        }
        assertEquals(-32000, e.code)
        assertNotNull(e.data)
    }

    @Test
    fun handlerMaxTokensClamp() {
        var capturedMax = 0
        val h = samplingRequestHandler(
            engine = object : SamplingEngine {
                override val name = "e"
                override fun sendText(messages: List<ChatMessageData>, maxTokens: Int): List<String> {
                    capturedMax = maxTokens
                    return listOf("ok")
                }
            },
            quota = quota(),
            serverKey = "s",
            now = { t0 },
        )
        h.handle(
            "sampling/createMessage",
            JsonParser.parseString("""{"maxTokens":99999,"messages":[{"role":"user","content":{"type":"text","text":"hi"}}]}"""),
            null,
        )
        assertEquals(SAMPLING_MAX_TOKENS_CAP, capturedMax) // D3 宿主 clamp
    }

    @Test
    fun handlerCompleteCoreShell() {
        val h = samplingRequestHandler(
            engine = object : SamplingEngine {
                override val name = "direct"
                override fun sendText(messages: List<ChatMessageData>, maxTokens: Int) = listOf("should-not-run")
            },
            quota = quota(),
            serverKey = "s",
            completeCore = { instruction, input, _ ->
                assertTrue(input.startsWith("[user]"))
                SamplingCompleteCore.CompleteCoreResult(text = "via-core", model = "main")
            },
            now = { t0 },
        )
        val result = h.handle(
            "sampling/createMessage",
            JsonParser.parseString("""{"messages":[{"role":"user","content":{"type":"text","text":"hi"}}]}"""),
            null,
        )
        assertEquals("via-core", result?.get("content")?.asJsonObject?.get("text")?.asString)
        assertEquals("main", result?.get("model")?.asString)
    }
}
