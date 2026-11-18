package com.zzh.goodhub.mcpbridge

/**
 * PII 围栏核（语义源 lib/coordinator/pii_fence.dart，D3/D2/D5 契约逐位镜像；
 * native-migration P3｜2 宿主服务归位第四件切片二）。
 *
 * - 四类 PII 规则表（优先级序，先命中者占跨度）：邮箱 / 身份证（GB11643
 *   校验位）/ 手机号（连续 + 3-4-4 分组）/ 银行卡（连续 + 任意分组，Luhn）；
 * - 数字类字母数字邻位界定防假阳性；分组书写归一化纯数字（同值同号 D2）；
 * - 类型计数器续号：同值同号，新值按该类型已有最大编号 +1；
 * - 流式还原器：外发前缓冲保证占位符完整后整体还原（D5①），未完括号组
 *   扣留等后续 delta；未知 `[类型N]` 字面量原样保留（幻觉占位符不猜测）。
 */
object PiiFence {

    class PiiMaskException(message: String, cause: Throwable? = null) : Exception(message, cause)

    data class Output(val text: String, val newEntries: Map<String, String>, val maskedCount: Int)

    private data class Span(val start: Int, val end: Int, val value: String, val label: String) {
        fun overlaps(other: Span) = start < other.end && other.start < end
    }

    private data class Rule(val label: String, val pattern: Regex, val validate: ((String) -> Boolean)? = null, val normalize: ((String) -> String)? = null)

    private val digitSep = "[- \t\u3000]"
    private val notAlnum = "(?<![0-9A-Za-z])"
    private val notAlnumEnd = "(?![0-9A-Za-z])"

    private val stripSeparators = { v: String -> v.replace(Regex(digitSep), "") }

    private val rules = listOf(
        Rule("邮箱", Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")),
        Rule("身份证", Regex("$notAlnum\\d{17}[0-9Xx]$notAlnumEnd"), validate = ::validIdChecksum),
        Rule("手机号", Regex("${notAlnum}1[3-9]\\d{9}$notAlnumEnd")),
        Rule("手机号", Regex("${notAlnum}1[3-9]\\d$digitSep\\d{4}$digitSep\\d{4}$notAlnumEnd"), normalize = stripSeparators),
        Rule("银行卡", Regex("$notAlnum\\d{13,19}$notAlnumEnd"), validate = ::luhnValid),
        Rule(
            "银行卡",
            Regex("$notAlnum(\\d{3,5}$digitSep){2,6}\\d{3,5}$notAlnumEnd"),
            validate = { v -> stripSeparators(v).let { it.length in 13..19 && luhnValid(it) } },
            normalize = stripSeparators,
        ),
    )

    private val placeholderPattern = Regex("^\\[(.+?)(\\d+)]$")

    /** GB 11643-1999 18 位身份证校验位。 */
    fun validIdChecksum(id: String): Boolean {
        val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
        val codes = "10X98765432"
        var sum = 0
        for (i in 0..16) sum += id[i].digitToInt() * weights[i]
        return codes[sum % 11] == id[17].uppercaseChar()
    }

    /** Luhn 算法（银行卡尾位校验）。 */
    fun luhnValid(digits: String): Boolean {
        var sum = 0
        var alt = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i].digitToInt()
            if (alt) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            alt = !alt
        }
        return sum % 10 == 0
    }

    /** 正则遮蔽纯函数（Isolate 内可执行）：返回遮蔽后文本与新增条目。 */
    fun redactSync(text: String, known: Map<String, String>): Output {
        val spans = mutableListOf<Span>()
        for (rule in rules) {
            for (m in rule.pattern.findAll(text)) {
                val raw = m.value
                if (rule.validate != null && !rule.validate!!(raw)) continue
                val value = rule.normalize?.invoke(raw) ?: raw
                val span = Span(m.range.first, m.range.last + 1, value, rule.label)
                if (spans.any { span.overlaps(it) }) continue // 高优先级规则已占
                spans.add(span)
            }
        }
        if (spans.isEmpty()) return Output(text, emptyMap(), 0)
        spans.sortBy { it.start }

        // 类型计数器续号：同值同号（D2），新值按该类型已有最大编号 +1。
        val counters = mutableMapOf<String, Int>()
        for (p in known.values) {
            placeholderPattern.find(p)?.let { m ->
                val label = m.groupValues[1]
                val n = m.groupValues[2].toInt()
                counters[label] = maxOf(counters[label] ?: 0, n)
            }
        }
        val newEntries = mutableMapOf<String, String>()
        val out = StringBuilder()
        var cursor = 0
        for (s in spans) {
            out.append(text.substring(cursor, s.start))
            val placeholder = known[s.value] ?: run {
                val n = (counters[s.label] ?: 0) + 1
                counters[s.label] = n
                val ph = "[${s.label}$n]"
                newEntries[s.value] = ph
                ph
            }
            out.append(placeholder)
            cursor = s.end
        }
        out.append(text.substring(cursor))
        return Output(out.toString(), newEntries, spans.size)
    }

    /** 遮蔽/还原会话（D2：一个实例 = 一次 Run 的映射集）。 */
    class Session {
        private val valueToPlaceholder = mutableMapOf<String, String>()

        val reverseMappings: Map<String, String>
            get() = valueToPlaceholder.entries.associate { it.value to it.key }

        /** 遮蔽一段文本；已知值复用既有占位符（同值同号）。失败抛 PiiMaskException，不降级。 */
        fun mask(text: String): Output {
            if (text.isEmpty()) return Output("", emptyMap(), 0)
            // 快速门：四类 PII 均含数字或 '@'，二者皆无的文本零命中（纯性能短路）。
            if (!Regex("[0-9@]").containsMatchIn(text)) {
                return Output(text, emptyMap(), 0)
            }
            val out = redactSync(text, valueToPlaceholder)
            valueToPlaceholder.putAll(out.newEntries)
            return out
        }

        /** 反向还原：只替换映射表中存在的占位符；未知 `[类型N]` 字面量原样保留。 */
        fun restore(text: String): String {
            if (text.isEmpty() || valueToPlaceholder.isEmpty()) return text
            var out = text
            for ((value, placeholder) in valueToPlaceholder) {
                out = out.replace(placeholder, value)
            }
            return out
        }

        fun streamRestorer() = StreamRestorer(this)
    }

    /** 流式反向还原：外发前缓冲，保证占位符完整后整体还原外发（D5①）。 */
    class StreamRestorer(private val session: Session) {
        private val buf = StringBuilder()

        /** 喂入一个 delta，返回此刻可安全外发的还原后文本（可能为空串）。 */
        fun push(delta: String): String {
            if (delta.isEmpty()) return ""
            buf.append(delta)
            val raw = buf.toString()
            val br = raw.lastIndexOf('[')
            if (br < 0) {
                buf.clear()
                return session.restore(raw)
            }
            val head = session.restore(raw.substring(0, br))
            val tail = raw.substring(br)
            val close = tail.indexOf(']')
            if (close < 0) {
                if (isViablePrefix(tail)) {
                    buf.clear().append(tail)
                    return head
                }
                buf.clear()
                return head + tail
            }
            // tail 已含完整括号组：命中则还原，未命中为字面量；其后无更多 `[`。
            buf.clear()
            val cand = tail.substring(0, close + 1)
            val rest = tail.substring(close + 1)
            val value = session.reverseMappings[cand]
            return head + (value ?: cand) + rest
        }

        /** 流收尾：不再有后续 delta，缓冲内全部外发（未完括号组按字面量）。 */
        fun flush(): String {
            val raw = buf.toString()
            buf.clear()
            return session.restore(raw)
        }

        private fun isViablePrefix(tail: String): Boolean =
            session.reverseMappings.keys.any { it.startsWith(tail) }
    }
}
