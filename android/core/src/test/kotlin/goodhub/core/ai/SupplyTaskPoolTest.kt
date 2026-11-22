package goodhub.core.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SupplyTaskPool 联合态向量（批四：allow_deferred 冷态入池回执——Dart
 * supply_task_pool.dart 契约镜像：M4 配额 / M5 身份绑定 / 状态机 / 回执形状）。
 */
class SupplyTaskPoolTest {

    private fun pool(now: Long = 1000L) = SupplyTaskPool(nowMs = { now })

    @Test
    fun `submit 入池并产出 deferred 回执`() {
        val p = pool(now = 1000L)
        val e = p.submit("caller-A", "总结", "正文", expiryMs = 10_000L)!!
        assertEquals("queued", e.status.name)
        val receipt = SupplyTaskPool.deferredReceipt(e, now = 1000L)
        assertEquals("deferred", receipt["execution_mode"])
        assertEquals("queued", receipt["status"])
        assertEquals(10_000L, receipt["expiry_ms"])
        assertNotNull(receipt["task_id"])
    }

    @Test
    fun `claim 后交付 queued 跨 running 到 delivered`() {
        val p = pool(now = 1000L)
        val e = p.submit("caller-A", "总结", "正文")!!
        val claimed = p.claim("caller-A")!!
        assertEquals("running", claimed.status.name)
        assertTrue(p.markDelivered("caller-A", claimed.taskId, "产物文本"))
        val view = p.statusOf("caller-A").first()
        assertEquals("delivered", view.status.name)
        assertEquals("产物文本", view.result)
    }

    @Test
    fun `per-caller 配额拒绝且互不牵连`() {
        val p = pool(now = 1000L)
        repeat(SupplyTaskPool.MAX_PER_CALLER) { p.submit("A", "i", "in") }
        assertNull(p.submit("A", "i", "in")) // caller-A queued full
        assertNotNull(p.submit("B", "i", "in")) // caller-B 不受牵连
    }

    @Test
    fun `cancel 与过期清账`() {
        val p = pool(now = 1000L)
        val e = p.submit("A", "i", "in", expiryMs = 500L)!!
        assertTrue(p.cancel("A", e.taskId))
        assertEquals("expired", p.statusOf("A").first().status.name)
        // 过期清账：expired 不再可认领。
        assertNull(p.claim("A"))
    }

    @Test
    fun `失败回池累计毒丸计数`() {
        val p = pool(now = 1000L)
        val e = p.submit("A", "i", "in")!!
        p.claim("A")
        assertTrue(p.noteFailure("A", e.taskId, "boom"))
        val view = p.statusOf("A").first()
        assertEquals("queued", view.status.name) // 失败回池
        assertEquals(1, view.retries)
    }

    @Test
    fun `claimNext 无 caller 过滤认领最旧 queued`() {
        val p = pool(now = 1000L)
        p.submit("A", "i", "in")
        p.submit("B", "i", "in")
        val first = p.claimNext()!!
        assertEquals("A", first.callerKey) // 最旧优先
        assertEquals("running", first.status.name)
        val second = p.claimNext()!!
        assertEquals("B", second.callerKey)
    }

    @Test
    fun `requeue 连续 3 次转毒丸死信`() {
        val p = pool(now = 1000L)
        val e = p.submit("A", "i", "in")!!
        assertTrue(p.requeue(e.taskId, "r1")) // 1 回池
        assertTrue(p.requeue(e.taskId, "r2")) // 2 回池
        assertFalse(p.requeue(e.taskId, "r3")) // 3 次 → 死信
        val view = p.statusOf("A").first()
        assertEquals("failedExhausted", view.status.name)
        assertEquals(3, view.retries)
        assertTrue(view.failReason!!.contains("毒丸"))
    }
}
