package goodhub.core.tool

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2｜3c Skill 激活元工具向量候选（源 = skill_activation_executor.dart 实测行为锚定；待人工过目固化）。 */
class SkillActivationExecutorVectorTest {

    private val inner = ToolExecutor { ToolExecutionResult(content = "inner", isError = false) }

    private class FakeAudit : OpsAuditPort {
        val calls = mutableListOf<Pair<Boolean, String?>>()
        override fun audit(ok: Boolean, error: String?) { calls.add(ok to error) }
    }

    private fun fixture(active: Set<String>): Triple<SkillActivationExecutor, FakeAudit, MutableSet<String>> {
        val activated = mutableSetOf<String>()
        val audit = FakeAudit()
        val ex = SkillActivationExecutor(
            inner = inner,
            registry = SkillRegistryMirror { name ->
                (name in active).also { if (it) activated.add(name) }
            },
            opsLog = audit,
        )
        return Triple(ex, audit, activated)
    }

    @Test
    fun nonToolNamePassesThrough() {
        val (ex, _, _) = fixture(setOf("s1"))
        assertEquals("inner", ex.execute(AssembledToolCall("id", "other", "{}")).content)
    }

    @Test
    fun successfulActivation() {
        val (ex, audit, activated) = fixture(setOf("s1"))
        val r = ex.execute(AssembledToolCall("id", "activate_skill", """{"name":"s1"}"""))
        assertEquals("Skill「s1」已激活，本会话后续轮次生效。", r.content)
        assertTrue(!r.isError)
        assertEquals(listOf(true to null as String?), audit.calls) // 审计单条 ok
        assertTrue("s1" in activated)
    }

    @Test
    fun unknownSkillIsErrorBackfill() {
        val (ex, audit, _) = fixture(emptySet())
        val r = ex.execute(AssembledToolCall("id", "activate_skill", """{"name":"ghost"}"""))
        assertTrue(r.isError) // C-2 同轨：isError 回填不抛不挂起
        assertTrue(r.content.contains("未知或不可激活的 Skill: ghost"))
        assertEquals(listOf<Pair<Boolean, String?>>(false to "未知或不可激活的 Skill: ghost"), audit.calls)
    }

    @Test
    fun missingNameIsError() {
        val (ex, audit, _) = fixture(setOf("s1"))
        val r = ex.execute(AssembledToolCall("id", "activate_skill", "{}"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("缺少 name 参数"))
        assertEquals(listOf<Pair<Boolean, String?>>(false to "缺少 name 参数"), audit.calls)
    }

    @Test
    fun malformedJsonIsErrorWithAudit() {
        val (ex, audit, _) = fixture(setOf("s1"))
        val r = ex.execute(AssembledToolCall("id", "activate_skill", "{bad"))
        assertTrue(r.isError)
        assertTrue(r.content.contains("入参 JSON 损坏"))
        assertTrue(audit.calls.first().first == false)
    }
}
