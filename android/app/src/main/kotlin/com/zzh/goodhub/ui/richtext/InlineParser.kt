package com.zzh.goodhub.ui.richtext

/**
 * 行内解析器（对位 MarkdownSubsetParser 的 parseInline 机器面：_extractCode/
 * _extractMath/_inlinePattern/_inlineNodeFromMatch/_mergeText/_unescape）。
 * 分支顺序/分组号与 Dart 侧严格镜像——插分支必两轮同步（lesson：分组号漂移由
 * 等价性 fuzz 兜底捕获）。
 */
object InlineParser {

    /** 行内合并正则（分组号：1 转义 / 2 自动链接 / 3,4 粗斜体 / 5,6 粗体 /
     *  7,8 斜体 / 9 下划线 / 10 删除线 / 11 高亮 / 12,13 链接）。
     *  行内码（`code`）不在此正则内——走 [extractCode] 预处理双扫描（防回溯）。 */
    val inlinePattern: Regex = Regex(
        "\\\\([\\\\`*_\\[$])" +
            "|(https?://[^\\s<>()]+|www\\.[^\\s<>()]+|mailto:[^\\s<>()]+)" +
            "|(\\*\\*)(.+?)\\*\\*" +
            "|(\\*\\*|__)(.+?)\\5" +
            "|(\\*|_)(.+?)\\7" +
            "|<u>(.+?)</u>" +
            "|\\~\\~(.+?)\\~\\~" +
            "|==([^\\s=]+(?:\\s+[^\\s=]+)*)==" +
            "|!?\\[([^\\]]*)\\]\\(([^)]*)\\)",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    private val unescapeRe = Regex("\\\\([\\\\`*_\\[\\]])")

    /** 行内解析事件：要么是一段行内码/数学，要么是一处正则命中。 */
    private data class Event(
        val start: Int,
        val end: Int,
        val code: String? = null,
        val math: String? = null,
        val match: MatchResult? = null,
    )

    /** 行内码双扫描：先定位连续反引号定界符，再找同长度闭合——线性时间无回溯。
     *  返回 (start, end, content)，end 为闭合 run 之后。 */
    fun extractCode(text: String): List<Triple<Int, Int, String>> {
        val out = mutableListOf<Triple<Int, Int, String>>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '`') {
                i++
                continue
            }
            var k = 0
            while (i + k < text.length && text[i + k] == '`') k++
            val openStart = i
            i += k
            var j = i
            var found = false
            while (j < text.length) {
                if (text[j] == '`') {
                    var m = 0
                    while (j + m < text.length && text[j + m] == '`') m++
                    if (m == k) {
                        out.add(Triple(openStart, j + k, text.substring(openStart + k, j)))
                        i = j + k
                        found = true
                        break
                    }
                    j += m
                    continue
                }
                j++
            }
            if (!found) i = openStart + k
        }
        return out
    }

    private fun isDigit(c: Char) = c in '0'..'9'

    /** 行内数学双扫描：定位行内 `$...$`（单行、内容不含 `$`、非 `$$` 块级），
     *  线性时间无回溯，镜像 [extractCode]。边缘规则排除货币歧义：
     *  开口前为数字（`5$x`）/ 后为空白或数字、闭合前为空白 / 后为数字 → 非数学；
     *  `\$` 转义与 `$$` 块级均跳过；行内数学不跨行。 */
    fun extractMath(text: String): List<Triple<Int, Int, String>> {
        val out = mutableListOf<Triple<Int, Int, String>>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '$') {
                i++
                continue
            }
            // 转义 \$ 与块级 $$ 跳过
            if (i > 0 && text[i - 1] == '\\') {
                i++
                continue
            }
            if (i + 1 < text.length && text[i + 1] == '$') {
                i += 2
                continue
            }
            // 开口边缘规则：末尾 / 后为空白或数字 → 非数学
            if (i + 1 >= text.length) {
                i++
                continue
            }
            val after = text[i + 1]
            if (after == ' ' || after == '\t' || after == '\n' || isDigit(after)) {
                i++
                continue
            }
            // 开口前为数字 → 非数学（5$x）
            if (i > 0 && isDigit(text[i - 1])) {
                i++
                continue
            }
            val openStart = i
            val innerStart = i + 1
            var j = innerStart
            var found = false
            while (j < text.length) {
                val c = text[j]
                if (c == '\n') break // 行内数学不跨行
                if (c == '\\') {
                    j += 2 // 跳过转义序列（如公式内 \$）
                    continue
                }
                if (c == '$') {
                    val beforeOk = j > innerStart && text[j - 1] != ' ' && text[j - 1] != '\t'
                    val afterOk = j + 1 >= text.length || !isDigit(text[j + 1])
                    if (beforeOk && afterOk) {
                        out.add(Triple(openStart, j + 1, text.substring(innerStart, j)))
                        i = j + 1
                        found = true
                        break
                    }
                    break // 闭合不满足边缘规则：放弃本处，避免吞掉后续合法公式
                }
                j++
            }
            if (!found) i = openStart + 1
        }
        return out
    }

    /** 行内正则命中 → [InlineNode]（分组号对应 [inlinePattern]）。 */
    fun inlineNodeFromMatch(m: MatchResult): InlineNode {
        val g = m.groupValues
        return when {
            g[1].isNotEmpty() -> InlineText(g[1]) // 转义
            g[2].isNotEmpty() -> InlineLink(label = g[2], url = g[2], autolink = true)
            g[4].isNotEmpty() -> InlineStrong(listOf(InlineEm(parseInline(g[4]))))
            g[6].isNotEmpty() -> InlineStrong(parseInline(g[6]))
            g[8].isNotEmpty() -> InlineEm(parseInline(g[8]))
            g[9].isNotEmpty() -> InlineUnderline(parseInline(g[9]))
            g[10].isNotEmpty() -> InlineStrikethrough(parseInline(g[10]))
            g[11].isNotEmpty() -> InlineHighlight(parseInline(g[11]))
            g[12].isNotEmpty() -> InlineLink(label = unescape(g[12]), url = g[13])
            else -> InlineText(m.value)
        }
    }

    /** Markdown 行内 → [InlineNode] 列表（纯函数，可单测）。 */
    fun parseInline(text: String): List<InlineNode> {
        if (text.isEmpty()) return listOf(InlineText(""))

        val codeSpans = extractCode(text)
        val mathSpans = extractMath(text)
        fun overlapsCode(s: Int, e: Int) = codeSpans.any { s < it.second && it.first < e }
        fun overlapsMath(s: Int, e: Int) = mathSpans.any { s < it.second && it.first < e }

        // 事件化：行内码、行内数学表达式、正则命中按文档序排布，互不重叠
        //（命中与码/数学区间重叠则丢弃该命中，数学/码优先于普通标记）。
        val events = mutableListOf<Event>()
        for (c in codeSpans) {
            events.add(Event(c.first, c.second, code = c.third))
        }
        for (m in mathSpans) {
            if (overlapsCode(m.first, m.second)) continue
            events.add(Event(m.first, m.second, math = m.third))
        }
        for (m in inlinePattern.findAll(text)) {
            if (overlapsCode(m.range.first, m.range.last + 1)) continue
            if (overlapsMath(m.range.first, m.range.last + 1)) continue
            events.add(Event(m.range.first, m.range.last + 1, match = m))
        }
        events.sortBy { it.start }

        val out = mutableListOf<InlineNode>()
        var pos = 0
        for (ev in events) {
            if (ev.start > pos) out.add(InlineText(text.substring(pos, ev.start)))
            if (ev.math != null) {
                out.add(InlineMath(ev.math))
            } else if (ev.code != null) {
                out.add(InlineCode(ev.code))
            } else {
                out.add(inlineNodeFromMatch(ev.match!!))
            }
            pos = ev.end
        }
        if (pos < text.length) out.add(InlineText(text.substring(pos)))
        return if (out.isEmpty()) listOf(InlineText(text)) else mergeText(out)
    }

    /** 合并相邻 [InlineText]（转义会产生碎片节点，合并为规范形）。 */
    fun mergeText(nodes: List<InlineNode>): List<InlineNode> {
        val out = mutableListOf<InlineNode>()
        for (n in nodes) {
            val last = out.lastOrNull()
            if (n is InlineText && last is InlineText) {
                out[out.size - 1] = InlineText(last.text + n.text)
            } else {
                out.add(n)
            }
        }
        return out
    }

    fun unescape(s: String): String = s.replace(unescapeRe) { m -> m.groupValues[1] }
}
