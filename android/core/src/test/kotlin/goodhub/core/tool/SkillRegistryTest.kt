package goodhub.core.tool

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 三级 Skill 系统向量（批六：SkillRegistry 生产实现——Dart skill_registry.dart
 * 契约镜像）：注册预算硬校验 / 激活语义（onDemand 限定 + 幂等）/
 * composeSystemPrompt 三级分层组装 + 可激活清单。
 */
class SkillRegistryTest {

    private fun skill(
        name: String,
        scope: SkillScope,
        content: String = "正文",
        serverId: String? = null,
    ) = Skill(name, scope, "描述：$name", content, SkillSource.cow, serverId)

    @Test
    fun `Global 超预算注册拒绝`() {
        val reg = SkillRegistry()
        reg.register(skill("small", SkillScope.global, "短文本"))
        assertThrows(IllegalArgumentException::class.java) {
            reg.register(skill("big", SkillScope.global, "a".repeat(301)))
        }
    }

    @Test
    fun `重名注册拒绝`() {
        val reg = SkillRegistry()
        reg.register(skill("dup", SkillScope.onDemand))
        assertThrows(IllegalArgumentException::class.java) {
            reg.register(skill("dup", SkillScope.onDemand))
        }
    }

    @Test
    fun `activate 仅 onDemand 可激活且幂等`() {
        val reg = SkillRegistry()
        reg.register(skill("od", SkillScope.onDemand))
        reg.register(skill("gl", SkillScope.global))
        assertTrue(reg.activate("od")) // 幂等：再次激活仍 true
        assertTrue(reg.activate("od"))
        assertFalse(reg.activate("gl")) // 非 onDemand 不可激活
        assertFalse(reg.activate("unknown")) // 未知 → false
        assertEquals(setOf("od"), reg.activated)
    }

    @Test
    fun `composeSystemPrompt 三级分层注入`() {
        val reg = SkillRegistry()
        reg.register(skill("g1", SkillScope.global, content = "全局常驻"))
        reg.register(skill("pub1", SkillScope.appScoped, content = "公共规约", serverId = "srv-pub"))
        reg.register(skill("priv1", SkillScope.appScoped, content = "私有规约", serverId = "srv-priv"))
        reg.register(skill("od1", SkillScope.onDemand, content = "按需正文"))
        reg.activate("od1")

        val out = reg.composeSystemPrompt(
            base = "BASE",
            publicServerIds = listOf("srv-pub"),
            activePrivateSlotId = "srv-priv",
        )
        assertTrue(out.startsWith("BASE")) // base 前置
        assertTrue(out.contains("### Skill: g1\n全局常驻"))
        assertTrue(out.contains("### Skill: pub1（[srv-pub]）\n公共规约"))
        assertTrue(out.contains("### Skill: priv1（[srv-priv]）\n私有规约"))
        assertTrue(out.contains("### Skill: od1（已激活）\n按需正文"))
        assertTrue(out.contains("## 宿主 Skills"))
    }

    @Test
    fun `未激活 On-Demand 进可激活清单`() {
        val reg = SkillRegistry()
        reg.register(skill("od1", SkillScope.onDemand, content = "正文"))
        reg.register(skill("od2", SkillScope.onDemand, content = "正文"))
        reg.activate("od1")
        val out = reg.composeSystemPrompt("BASE")
        assertTrue(out.contains("可激活（activate_skill）"))
        assertTrue(out.contains("- od2: 描述：od2"))
        assertFalse(out.contains("od2（已激活）"))
    }

    @Test
    fun `空注册表恒返回 base 原文`() {
        assertEquals("BASE", SkillRegistry().composeSystemPrompt("BASE"))
    }

    @Test
    fun `activationToolSchema 形状钉死`() {
        val s = SkillRegistry().activationToolSchema()
        assertEquals("activate_skill", s.get("name").asString)
        assertTrue(s.get("description").asString.contains("激活"))
        assertEquals("object", s.getAsJsonObject("parametersSchema").get("type").asString)
    }
}
