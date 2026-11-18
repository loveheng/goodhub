package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3｜2 PII 围栏核向量候选（源 = pii_fence.dart 实测行为锚定；待人工过目固化）。 */
class PiiFenceVectorTest {

    /** 造一个校验位合法的 18 位身份证（前 17 位给定，末位按 GB11643 推算）。 */
    private fun validId(first17: String): String {
        val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
        val codes = "10X98765432"
        var sum = 0
        for (i in 0..16) sum += first17[i].digitToInt() * weights[i]
        return first17 + codes[sum % 11]
    }

    @Test
    fun maskPhoneEmailIdCard() {
        val id = validId("11010119900307443")
        assertTrue(PiiFence.validIdChecksum(id))
        val s = PiiFence.Session()
        val out = s.mask("手机 13800138000 邮箱 a@b.com 身份 $id")
        println("DIAG text=${out.text} count=${out.maskedCount}")
        assertTrue(out.maskedCount >= 3)
        assertTrue(out.text.contains("[手机号1]"))
        assertTrue(out.text.contains("[邮箱1]"))
        assertTrue(out.text.contains("[身份证1]"))
        val restored = s.restore(out.text)
        assertTrue(restored.contains("13800138000"))
        assertTrue(restored.contains("a@b.com"))
        assertTrue(restored.contains(id))
    }

    @Test
    fun bankCardMaskedByLuhn() {
        assertTrue(PiiFence.luhnValid("4111111111111111")) // 经典 Luhn 测试号
        val s = PiiFence.Session()
        val out = s.mask("卡号 4111111111111111")
        assertTrue(out.text.contains("[银行卡1]"))
    }

    @Test
    fun sameValueSamePlaceholderAcrossCalls() {
        val s = PiiFence.Session()
        s.mask("手机 13800138000")
        val second = s.mask("再次 13800138000")
        assertTrue(second.text.contains("[手机号1]")) // 同值同号（D2）
    }

    @Test
    fun groupedPhoneNormalizesToSameValue() {
        val s = PiiFence.Session()
        val a = s.mask("13800138000")
        val b = s.mask("138 0013 8000")
        assertEquals("[手机号1]", b.text) // 分组书写归一化纯数字 → 同值同号
        assertEquals(a.text, b.text)
    }

    @Test
    fun quickGateShortCircuitsNoDigitText() {
        val s = PiiFence.Session()
        val out = s.mask("纯中文无敏感信息")
        assertEquals(0, out.maskedCount)
        assertEquals("纯中文无敏感信息", out.text)
    }

    @Test
    fun invalidIdChecksumNotMasked() {
        val s = PiiFence.Session()
        val out = s.mask("110101199003074421") // 校验位错
        assertTrue(out.text.contains("110101199003074421")) // 放过不遮
    }

    @Test
    fun streamRestorerHoldsIncompletePlaceholder() {
        val s = PiiFence.Session()
        s.mask("手机 13800138000")
        val r = s.streamRestorer()
        // Dart 语义：安全前缀头即时外发（"结果 "），未完占位符尾扣留
        assertEquals("结果 ", r.push("结果 [手机"))
        assertEquals("13800138000 后续", r.push("号1] 后续")) // 头已随首笔外发
    }

    @Test
    fun hallucinatedPlaceholderKeptLiteral() {
        val s = PiiFence.Session()
        s.mask("手机 13800138000")
        // 模型幻觉占位符（映射表中不存在）原样保留，不猜测还原
        assertTrue(s.restore("[邮箱9]").contains("[邮箱9]"))
    }

    @Test
    fun flushReleasesHeldBuffer() {
        val s = PiiFence.Session()
        s.mask("手机 13800138000")
        val r = s.streamRestorer()
        val head = r.push("前缀 [手机") // 安全头即时外发
        assertEquals("前缀 " + "[手机", head + r.flush()) // 未完括号组按字面量收尾外发
    }
}
