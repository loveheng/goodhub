package goodhub.core.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 违规计数冻结向量（批四：AppCapabilityRegistry 最小闭环切片）——
 * 连续 BUDGET_EXCEEDED 达阈值冻结（UNAUTHORIZED），成功调用重置「连续」。
 */
class AiViolationRegistryTest {

    @Test
    fun `连续违规达阈值即冻结`() {
        val reg = AiViolationRegistry(threshold = 3)
        reg.noteViolation("caller-A")
        reg.noteViolation("caller-A")
        assertFalse(reg.isRevoked("caller-A")) // 2 次 < 3 未冻结
        reg.noteViolation("caller-A")
        assertTrue(reg.isRevoked("caller-A"))
        assertEquals(3, reg.violationCount("caller-A"))
    }

    @Test
    fun `caller 间计数隔离`() {
        val reg = AiViolationRegistry(threshold = 2)
        reg.noteViolation("A")
        assertFalse(reg.isRevoked("A"))
        reg.noteViolation("B")
        reg.noteViolation("B")
        assertTrue(reg.isRevoked("B"))
        assertFalse(reg.isRevoked("A"))
    }

    @Test
    fun `冻结后不再累计`() {
        val reg = AiViolationRegistry(threshold = 2)
        reg.noteViolation("A")
        reg.noteViolation("A")
        assertEquals(2, reg.violationCount("A"))
        reg.noteViolation("A") // 已冻结：计数封顶不再累计
        assertEquals(2, reg.violationCount("A"))
    }

    @Test
    fun `成功调用重置连续违规`() {
        val reg = AiViolationRegistry(threshold = 3)
        reg.noteViolation("A")
        reg.noteViolation("A")
        reg.reset("A") // 中间成功 → 连续性打断
        assertEquals(0, reg.violationCount("A"))
        assertFalse(reg.isRevoked("A"))
        reg.noteViolation("A")
        reg.noteViolation("A")
        reg.noteViolation("A")
        assertTrue(reg.isRevoked("A"))
    }
}
