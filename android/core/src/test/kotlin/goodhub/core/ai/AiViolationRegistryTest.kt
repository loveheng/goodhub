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

    // —— 批五：解冻面（唯一恢复出口=设置页治理面板）——

    @Test
    fun `解冻清冻结与计数并同步持久化挂位`() {
        val persisted = mutableListOf<Set<String>>()
        val reg = AiViolationRegistry(
            threshold = 2,
            onFrozenChanged = { persisted.add(it) },
        )
        reg.noteViolation("A")
        reg.noteViolation("A")
        assertTrue(reg.isRevoked("A"))
        assertTrue(persisted.last().contains("A")) // 冻结即写回挂位
        reg.unfreeze("A")
        assertFalse(reg.isRevoked("A")) // 解冻：受理链 gate 即时生效
        assertEquals(0, reg.violationCount("A")) // 计数归零
        assertFalse(persisted.last().contains("A")) // 解冻写回同步
    }

    @Test
    fun `启动恢复初始冻结集（重启不清）`() {
        val reg = AiViolationRegistry(initialFrozen = setOf("A", "B"))
        assertTrue(reg.isRevoked("A"))
        assertTrue(reg.isRevoked("B"))
        assertEquals(setOf("A", "B"), reg.frozenCallers())
        // 恢复后解冻走同一路径。
        reg.unfreeze("B")
        assertTrue(reg.isRevoked("A"))
        assertFalse(reg.isRevoked("B"))
    }

    @Test
    fun `frozenCallers 快照渲染面`() {
        val reg = AiViolationRegistry(threshold = 1)
        assertTrue(reg.frozenCallers().isEmpty())
        reg.noteViolation("A")
        assertEquals(setOf("A"), reg.frozenCallers())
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
