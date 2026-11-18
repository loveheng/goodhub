package goodhub.core.pii

/**
 * PII 遮蔽/还原门面（Dart `pii_fence.dart` 语义镜像，P1 大件抽纯末件；D2/D3/D5）。
 *
 * - 遮蔽失败必须拦截发送（禁止吞掉继续明文出站）——Dart 侧 mask 经 Worker
 *   Isolate + 超时守卫执行，本镜像为同步直驱（redactSync 纯函数单源）；
 * - 同值同号（D2）：分组书写的数字类取纯数字做 value，与连续书写一致；
 * - 流式还原（D5）：外发前缓冲，保证占位符完整后整体还原外发；模型幻觉
 *   占位符（映射表外）按字面量原样保留，不猜测还原。
 */

/** 遮蔽失败（Dart 侧 Isolate 异常/超时形态）——调用方必须拦截发送。 */
class PiiMaskException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/** 一次遮蔽运算的产出。 */
data class PiiRedactionOutput(
    /** 遮蔽后的文本。 */
    val text: String,
    /** 本次新登记的 value → placeholder（调用方并入会话映射）。 */
    val newEntries: Map<String, String>,
    /** 本次命中的 PII 片段总数（含复用既有映射的命中）。 */
    val maskedCount: Int,
)

/** 会话级 PII 映射与遮蔽/还原门面（D2：一次 Run 一个实例）。 */
class PiiRedactionSession {
    companion object {
        /** 快速门：四类 PII（手机号/身份证/银行卡=纯数字，邮箱=必有 @）的必要条件。 */
        val QUICK_GATE = Regex("[0-9@]")
    }

    private val valueToPlaceholder = mutableMapOf<String, String>()

    /** 当前映射快照（value → placeholder，如 `13800138000` → `[手机号1]`）。 */
    val mappings: Map<String, String> get() = valueToPlaceholder.toMap()

    /** 反向映射快照（placeholder → value，还原用）。 */
    val reverseMappings: Map<String, String>
        get() = valueToPlaceholder.entries.associate { it.value to it.key }

    /**
     * 遮蔽一段文本（同步直驱；已知值复用既有占位符同值同号，新值按类型计数器
     * 续号并登记）。Dart 侧为 Isolate 执行 + 3s 超时守卫，任何失败抛
     * [PiiMaskException]，不降级、不返回原文。
     */
    fun mask(text: String): PiiRedactionOutput {
        if (text.isEmpty()) {
            return PiiRedactionOutput("", emptyMap(), 0)
        }
        // 快速门：四类 PII 均含数字或 '@'（邮箱），二者皆无的文本零命中（纯性能短路）。
        if (!QUICK_GATE.containsMatchIn(text)) {
            return PiiRedactionOutput(text, emptyMap(), 0)
        }
        val out = redactSync(text, valueToPlaceholder)
        valueToPlaceholder.putAll(out.newEntries)
        return out
    }

    /**
     * 反向还原：把文本中的已知占位符替换回原值（同步纯替换）。
     *
     * 只替换映射表中存在的占位符；未知 `[类型N]` 字面量原样保留（模型幻觉
     * 占位符不猜测还原）。字面替换对 `[手机号1]` vs `[手机号10]` 天然无前缀误伤
     * （占位符含结尾 `]`）。
     */
    fun restore(text: String): String {
        if (text.isEmpty() || valueToPlaceholder.isEmpty()) return text
        var out = text
        for (e in valueToPlaceholder) {
            out = out.replace(e.value, e.key)
        }
        return out
    }

    /** 流式还原器：处理占位符被流式 delta 切开的场景（D5 还原面①）。 */
    fun streamRestorer(): PiiStreamRestorer = PiiStreamRestorer(this)
}

/** 流式反向还原：外发前缓冲，保证占位符完整后整体还原外发。 */
class PiiStreamRestorer(private val session: PiiRedactionSession) {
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
                buf.clear()
                buf.append(tail)
                return head
            }
            buf.clear()
            return head + tail
        }
        // tail 已含完整括号组：命中则还原，未命中为字面量；其后无更多 `[`，
        // 无未完占位符，可全量外发。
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

    /** tail 是否仍可能长成映射表中的某个占位符（占位符均以 `[` 开头 `]` 结尾）。 */
    private fun isViablePrefix(tail: String): Boolean =
        session.reverseMappings.keys.any { it.startsWith(tail) }
}

// ---------------------------------------------------------------------------
// 正则遮蔽纯函数（可在 Isolate 内执行：不触主 Isolate 状态）
// ---------------------------------------------------------------------------

/** 正则遮蔽纯函数：[known] 为既有 value → placeholder 映射；返回遮蔽后文本与新增条目。 */
fun redactSync(text: String, known: Map<String, String>): PiiRedactionOutput {
    val spans = mutableListOf<PiiSpan>()
    for (rule in RULES) {
        for (m in rule.pattern.findAll(text)) {
            val matched = m.groupValues[0]
            if (rule.validate?.invoke(matched) == false) continue
            val value = rule.normalize?.invoke(matched) ?: matched
            val span = PiiSpan(m.range.first, m.range.last + 1, value, rule.label)
            if (spans.any { span.overlaps(it) }) continue // 高优先级规则已占
            spans.add(span)
        }
    }
    if (spans.isEmpty()) {
        return PiiRedactionOutput(text, emptyMap(), 0)
    }
    spans.sortBy { it.start }

    // 类型计数器续号：同值同号（D2），新值按该类型已有最大编号 +1。
    val counters = mutableMapOf<String, Int>()
    for (p in known.values) {
        val m = PLACEHOLDER_PATTERN.find(p) ?: continue
        val label = m.groupValues[1]
        val n = m.groupValues[2].toInt()
        if ((counters[label] ?: 0) < n) counters[label] = n
    }
    val newEntries = mutableMapOf<String, String>()
    val out = StringBuilder()
    var cursor = 0
    for (s in spans) {
        out.append(text.substring(cursor, s.start))
        out.append(known[s.value] ?: newPlaceholder(s.label, counters, newEntries, s.value))
        cursor = s.end
    }
    out.append(text.substring(cursor))
    return PiiRedactionOutput(out.toString(), newEntries, spans.size)
}

private fun newPlaceholder(
    label: String,
    counters: MutableMap<String, Int>,
    newEntries: MutableMap<String, String>,
    value: String,
): String {
    val n = (counters[label] ?: 0) + 1
    counters[label] = n
    val placeholder = "[$label$n]"
    newEntries[value] = placeholder
    return placeholder
}

private val PLACEHOLDER_PATTERN = Regex("""^\[(.+?)(\d+)]$""")

private class PiiSpan(val start: Int, val end: Int, val value: String, val label: String) {
    fun overlaps(other: PiiSpan): Boolean = start < other.end && other.start < end
}

private class PiiRule(
    val label: String,
    val pattern: Regex,
    /** 命中后的二次校验（身份证校验位 / 银行卡 Luhn）；false = 放过不遮。 */
    val validate: ((String) -> Boolean)? = null,
    /** 命中后的值归一化（默认原样）：分组书写的数字类取纯数字做 value（D2 一致性）。 */
    val normalize: ((String) -> String)? = null,
)

/** D3 基础四类（优先级序：先命中者占跨度的规则胜出）。数字类规则以字母数字邻位界定（避免从长数字串/编码 token 中截取假阳性）；分组书写归一化（2026-10-11 T7 调参拍板）：换行不作分隔符（竖排短数字列不误并）。 */
private val RULES = listOf(
    PiiRule(
        label = "邮箱",
        pattern = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
    ),
    PiiRule(
        label = "身份证",
        pattern = Regex("(?<![0-9A-Za-z])\\d{17}[0-9Xx](?![0-9A-Za-z])"),
        validate = ::validIdChecksum,
    ),
    PiiRule(
        label = "手机号",
        pattern = Regex("(?<![0-9A-Za-z])1[3-9]\\d{9}(?![0-9A-Za-z])"),
    ),
    PiiRule(
        label = "手机号",
        pattern = Regex(
            "(?<![0-9A-Za-z])1[3-9]\\d[- \\t\u3000]\\d{4}[- \\t\u3000]\\d{4}" +
                "(?![0-9A-Za-z])",
        ),
        normalize = ::stripDigitSeparators,
    ),
    PiiRule(
        label = "银行卡",
        pattern = Regex("(?<![0-9A-Za-z])\\d{13,19}(?![0-9A-Za-z])"),
        validate = ::luhnValid,
    ),
    PiiRule(
        label = "银行卡",
        pattern = Regex(
            "(?<![0-9A-Za-z])(\\d{3,5}[- \\t\u3000]){2,6}\\d{3,5}(?![0-9A-Za-z])",
        ),
        validate = { v ->
            val digits = stripDigitSeparators(v)
            digits.length in 13..19 && luhnValid(digits)
        },
        normalize = ::stripDigitSeparators,
    ),
)

private fun stripDigitSeparators(v: String): String = v.replace(Regex("[- \t\u3000]"), "")

/** GB 11643-1999 18 位身份证校验位。 */
private fun validIdChecksum(id: String): Boolean {
    val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    val codes = charArrayOf('1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2')
    var sum = 0
    for (i in 0..16) sum += id[i].digitToInt() * weights[i]
    return codes[sum % 11] == id[17].uppercaseChar()
}

/** Luhn 算法（银行卡尾位校验）。 */
private fun luhnValid(digits: String): Boolean {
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
