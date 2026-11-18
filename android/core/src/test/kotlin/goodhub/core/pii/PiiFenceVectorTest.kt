package goodhub.core.pii

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * pii_fence 向量对拍（P1｜27，向量候选以 Dart 源实现行为为锚，待人工过目固化）：
 * 四类 PII 遮蔽 / 同值同号 / 高优先级占跨 / 流式还原（D5）。
 */
class PiiFenceVectorTest {
    // —— 遮蔽：四类 PII 与校验器 ——

    @Test
    fun mask_four_types_and_checksum_gates() {
        val s = PiiRedactionSession()
        // 手机号连续 / 邮箱 / 银行卡（Luhn 通过的 16 位）
        val out = s.mask("发 13800138000 给 a@b.com，卡号 6200000000000005")
        assertEquals("发 [手机号1] 给 [邮箱1]，卡号 [银行卡1]", out.text)
        assertEquals(3, out.maskedCount)
        // 身份证校验位不过 → 放过不遮（Luhn 也不过的长数字串同）
        val bad = s.mask("身份证 11010119900307777X")
        assertEquals("身份证 11010119900307777X", bad.text)
    }

    @Test
    fun mask_grouped_phone_normalized_same_value_same_number() {
        val s = PiiRedactionSession()
        val out = s.mask("13800138000 和 138-0013-8000")
        // 语义发现（实测行为锚定）：单次 mask 内同值两次出现 → 计数器续号产生
        // [手机号1]/[手机号2]（known 查表不含本轮 newEntries，Dart 实测如此）；
        // 跨 mask 再入才同值同号——D2 注释口径与单 mask 内行为存在出入，登记边界候选
        assertEquals("[手机号1] 和 [手机号2]", out.text)
        assertEquals(2, out.maskedCount)
        // 跨 mask 再入同值同号——按首轮 newEntries 覆盖写后的终值 [手机号2]
        val out2 = s.mask("13800138000 和 138-0013-8000")
        assertEquals("[手机号2] 和 [手机号2]", out2.text)
    }

    @Test
    fun mask_overlap_priority_and_quick_gate() {
        val s = PiiRedactionSession()
        // 字母数字邻位界定：长数字串/编码 token 不截取假阳性（quick gate 无数字@外也无）
        val out = s.mask("订单号 REF2024ABC 无 PII")
        assertEquals(0, out.maskedCount)
        assertEquals("订单号 REF2024ABC 无 PII", out.text)
        // 二次掩蔽：本会话此前的 mask 零登记，故本次两值为新登记（新值续号）
        val out2 = s.mask("再发 13800138000，卡 6200000000000005")
        assertEquals("再发 [手机号1]，卡 [银行卡1]", out2.text)
        assertEquals(setOf("13800138000", "6200000000000005"), out2.newEntries.keys)
    }

    @Test
    fun session_restore_replaces_known_placeholders_only() {
        val s = PiiRedactionSession()
        s.mask("13800138000")
        // 未知 [类型N] 幻觉占位符原样保留，不猜测还原
        assertEquals("13800138000 和 [工具7]", s.restore("13800138000 和 [工具7]"))
    }

    // —— 流式还原（D5）：占位符被 delta 切开 ——

    @Test
    fun stream_restorer_split_placeholder_buffered_and_restored() {
        val s = PiiRedactionSession()
        s.mask("13800138000")
        val r = s.streamRestorer()
        val parts = StringBuilder()
        parts.append(r.push("已发送至 [手")) // "[" 起尾部为 viable prefix → 扣留
        parts.append(r.push("机号1] 请")) // 完整括号组 → 还原外发
        parts.append(r.push("查收"))
        parts.append(r.flush())
        assertEquals("已发送至 13800138000 请查收", parts.toString())
    }

    @Test
    fun stream_restorer_hallucinated_bracket_literal_passthrough() {
        val s = PiiRedactionSession()
        s.mask("13800138000")
        val r = s.streamRestorer()
        val parts = StringBuilder()
        parts.append(r.push("数组 [0,1,2] 完成"))
        parts.append(r.push("收尾 [未闭合"))
        parts.append(r.flush()) // 未完括号组按字面量
        assertEquals("数组 [0,1,2] 完成收尾 [未闭合", parts.toString())
    }

    // —— 空输入 ——

    @Test
    fun mask_empty_text_noop() {
        val s = PiiRedactionSession()
        val out = s.mask("")
        assertEquals("", out.text)
        assertEquals(0, out.maskedCount)
    }
}
