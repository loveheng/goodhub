package goodhub.core.mcp

import com.google.gson.JsonParser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P2｜2 基础件向量候选（源 = lib/core/network/backoff.dart /
 * server_endpoints.dart / connection_health.dart 实测行为锚定；待人工过目固化）。
 */
class BackoffEndpointHealthVectorTest {

    // —— ExponentialBackoff：增长曲线 + 封顶 + shouldRetry（jitter=0 确定性）——
    @Test
    fun backoffGrowthCurve() {
        val b = ExponentialBackoff(initial = Duration.ofSeconds(1), jitter = 0.0)
        assertEquals(1000L, b.delayFor(0).toMillis())
        assertEquals(2000L, b.delayFor(1).toMillis())
        assertEquals(4000L, b.delayFor(2).toMillis())
    }

    @Test
    fun backoffCapAndRetryQuota() {
        val b = ExponentialBackoff(initial = Duration.ofSeconds(1), max = Duration.ofSeconds(8), jitter = 0.0, maxAttempts = 3)
        assertEquals(8000L, b.delayFor(3).toMillis()) // 封顶
        assertEquals(8000L, b.delayFor(10).toMillis())
        assertTrue(b.shouldRetry(2))
        assertTrue(!b.shouldRetry(3))
        assertTrue(ExponentialBackoff(maxAttempts = null).shouldRetry(100)) // null = 无限
    }

    @Test
    fun backoffNegativeAttemptClamped() {
        val b = ExponentialBackoff(jitter = 0.0)
        assertEquals(1000L, b.delayFor(-1).toMillis())
    }

    // —— ServerEndpoint：JSON 形状 + 缺省兜底 + ephemeralKey 不落盘 ——
    @Test
    fun endpointJsonRoundtrip() {
        val e = ServerEndpoint(id = "srv_1", name = "n", endpoint = "http://x/mcp", hasKey = true, isDefault = true)
        val j = e.toJson()
        assertEquals("srv_1", j.get("id").asString)
        assertTrue(j.get("hasKey").asBoolean)
        assertEquals("private", j.get("tier").asString) // 缺省 private（沉默即安全）
        val back = ServerEndpoint.fromJson(j)
        assertEquals(e.copy(ephemeralKey = null), back)
    }

    @Test
    fun endpointTierUnknownFallsBackPrivate() {
        val e = ServerEndpoint.fromJson(JsonParser.parseString("""{"id":"a","endpoint":"http://x","tier":"weird"}"""))
        assertEquals(ServerPrivacyTier.PRIVATE, e.tier) // 非法值兜底，不抛
    }

    @Test
    fun endpointEphemeralKeyNeverSerialized() {
        val e = ServerEndpoint.ephemeral(endpoint = "http://x/mcp", ephemeralKey = "sk-secret")
        assertTrue(!e.toJson().toString().contains("sk-secret")) // 明文凭证不落盘（§8.1-9）
        assertEquals("ephemeral", e.id)
    }

    // —— ConnectionHealthState：状态机单调 + 忙时免判 ——
    @Test
    fun healthStateMachineTransitions() {
        val h = ConnectionHealthState(maxConsecutiveFailures = 2)
        val seen = mutableListOf<ConnectionState>()
        h.on { seen.add(it) }
        h.tickSuccess()
        assertEquals(ConnectionState.ONLINE, h.state) // unknown → 首探成功 online
        h.tickSuccessTimedOut(busyExempt = false)
        assertEquals(ConnectionState.DEGRADED, h.state) // 单次失败 degraded
        h.tickSuccessTimedOut(busyExempt = false)
        assertEquals(ConnectionState.OFFLINE, h.state) // 连续 2 次 offline
        h.tickSuccess()
        assertEquals(ConnectionState.ONLINE, h.state) // 恢复即回 online
        assertEquals(listOf(ConnectionState.ONLINE, ConnectionState.DEGRADED, ConnectionState.OFFLINE, ConnectionState.ONLINE), seen)
    }

    @Test
    fun healthBusyExemptSkipsCount() {
        var alive = true
        val h = ConnectionHealthState(maxConsecutiveFailures = 2, isAlive = { alive })
        h.tickSuccess()
        // 超时但有在途推进（忙）→ 不计数
        h.tickSuccessTimedOut(busyExempt = true)
        assertEquals(ConnectionState.ONLINE, h.state)
        // 空闲超时 → 计数（真不可达保留 offline 判定能力）
        alive = false
        h.tickSuccessTimedOut(busyExempt = true)
        assertEquals(ConnectionState.DEGRADED, h.state)
        h.tickSuccessTimedOut(busyExempt = true)
        assertEquals(ConnectionState.OFFLINE, h.state)
    }

    @Test
    fun healthSameStateNoReEmit() {
        val h = ConnectionHealthState()
        val seen = mutableListOf<ConnectionState>()
        h.on { seen.add(it) }
        h.tickSuccess()
        h.tickSuccess() // 已 online 不重发
        assertEquals(1, seen.size)
        assertNull(null)
    }
}
