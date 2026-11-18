package com.zzh.goodhub.ui.primitives

/**
 * 流式安全切点引擎（对位 lib/ui/components/streaming_rich_text.dart 行分类与
 * 切点规则段，stream-perf §4/§5；纯 Kotlin 零 UI 依赖，供等价性 fuzz 单测）。
 *
 * 正确性核心：切点只取行边界且前缀扫描状态干净，保证
 * `parse(前缀) + parse(尾部)` 逐块 ≡ `parse(全文)`；跨行块（代码围栏、数学块
 * `$$`、引用续行、列表续行、开放表格）一律禁切。SSOT 仍是共享包 parser
 * （Kotlin 侧 MarkdownSubsetParser �位后由增量≡全量 fuzz 兜底捕获漂移）。
 */
object SafeCut {

    /** 行分类（切点判定输入；与 parser 的 isBlockStart/责任链语义镜像）。 */
    enum class LineClass {
        /** 空行（块分隔）。 */
        empty,

        /** 引用行（`^\s*>\s?`）。 */
        quote,

        /** 列表项（bullet / ordered）。 */
        listItem,

        /**
         * 裸待办行（`[ ] x` / `[x] x`）——**不是硬块起始**：parser 的
         * isBlockStart 不含 todo，开放段落会吸收它；仅当主循环轮到该行
         * （前块已闭合）时才成列表。切点判定按「非块起始」处理。
         */
        todoItem,

        /** 硬块起始（围栏 / 分隔线 / 标题 / 整行图 / 整行媒体链接 / 数学块开头行）。 */
        blockStart,

        /** 表格起始（行含 `|` 且下一行是分隔线——两行前瞻）。 */
        tableStart,

        /** 缩进续行（≥2 空格、非块起始、非表格起始、非新列表项）。 */
        continuation,

        /** 普通文本行。 */
        other,
    }

    /** 行元信息：分类 + 是否含 `|`（开放表格按列数吸收后续行的判据）。 */
    data class LineMeta(val cls: LineClass, val hasPipe: Boolean)

    private val fenceRe = Regex("^```(\\w*)\\s*$")
    private val dividerRe = Regex("^\\s*(?:---|\\*\\*\\*|___)\\s*$")
    private val headingRe = Regex("^(#{1,6})\\s+(.*)$")
    private val quoteRe = Regex("^\\s*>\\s?")
    private val bulletRe = Regex("^\\s*[-*+]\\s+(.*)$")
    private val orderedRe = Regex("^\\s*\\d+[.)]\\s+(.*)$")
    private val todoRe = Regex("^\\[([ xX])\\]\\s+(.*)$")
    private val imageLineRe = Regex("^!\\[([^\\]]*)\\]\\(([^)]*)\\)\\s*$")
    private val linkLineRe = Regex("^\\[([^\\]]*)\\]\\(([^)]*)\\)\\s*$")

    /** 引用定义全文探测（multiLine `^` = 逐行锚定，与 parser �遍收集等价：
     *  定义可被文中任意位置引用，出现即闩锁全量模式、禁一切切点）。 */
    private val refDefAnywhereRe = Regex("(^|\\n)\\s*\\[([^\\]]+)\\]:\\s*(\\S+)")

    private const val DOLLAR = "$$"

    /** 数学块开头行判定（与 MathBlockSyntax.canParse 同口径）。 */
    private fun isMathOpener(line: String) = line.trim().startsWith(DOLLAR)

    /** 单行是否含「闭合 `$$`」（裸 `$$` 独立行，或行内 `$$…$$` 且闭合后仅空白）。 */
    private fun mathHasClosing(line: String): Boolean {
        val t = line.trim()
        if (t == DOLLAR) return true
        val first = line.indexOf(DOLLAR)
        if (first < 0) return false
        val close = line.indexOf(DOLLAR, first + 2)
        if (close < 0) return false
        return line.substring(close + 2).trim().isEmpty()
    }

    private fun isSeparatorLine(line: String): Boolean {
        val t = line.trim()
        if (!t.contains('|')) return false
        val noPipes = t.replace("|", "")
        if ('-' !in noPipes) return false
        return Regex("^[\\s:\\-]+$").matches(noPipes)
    }

    /** 行分类（[lines] 供表格两行前瞻；[isMediaUrl] = rich_text 包
     *  classifyMediaUrl 的注入位，Kotlin 解析器落位前默认恒非媒体）。 */
    fun classify(
        line: String,
        k: Int,
        lines: List<Pair<Int, String>>,
        isMediaUrl: (String) -> Boolean = { false },
    ): LineMeta {
        val hasPipe = line.contains('|')
        if (line.trim().isEmpty()) return LineMeta(LineClass.empty, hasPipe)
        // 数学块开头行先于表格裁决（parser 注册表：Math 在 Table 前）——
        // `$$ a | b` 是数学块而非表格行。
        if (isMathOpener(line)) return LineMeta(LineClass.blockStart, hasPipe)
        if (k + 1 < lines.size && hasPipe && isSeparatorLine(lines[k + 1].second)) {
            return LineMeta(LineClass.tableStart, hasPipe)
        }
        if (quoteRe.containsMatchIn(line)) return LineMeta(LineClass.quote, hasPipe)
        if (bulletRe.containsMatchIn(line) || orderedRe.containsMatchIn(line)) {
            return LineMeta(LineClass.listItem, hasPipe)
        }
        if (todoRe.containsMatchIn(line)) return LineMeta(LineClass.todoItem, hasPipe)
        if (fenceRe.containsMatchIn(line) ||
            dividerRe.containsMatchIn(line) ||
            headingRe.containsMatchIn(line) ||
            imageLineRe.containsMatchIn(line) ||
            (linkLineRe.containsMatchIn(line) &&
                isMediaUrl(linkLineRe.find(line)!!.groupValues[2]))
        ) {
            return LineMeta(LineClass.blockStart, hasPipe)
        }
        if (line.startsWith("  ")) return LineMeta(LineClass.continuation, hasPipe)
        return LineMeta(LineClass.other, hasPipe)
    }

    /** 切点准入（切点后第一行 = [meta]，切点前末行 = [prev]）。
     *  调用方保证：① 前缀扫描状态干净（不在未闭合围栏 / 数学块内）；
     *  ② 切点行已完结（`\n` 终止）；③ [lookaheadComplete]：表格起始切点的
     *  前瞻行（分隔线）是否已完结。 */
    fun cutAllowed(meta: LineMeta, prev: LineMeta?, lookaheadComplete: Boolean): Boolean {
        // 开放表格按列数吸收一切含 `|` 的后续行——尾行与前缀末行同含 `|`
        // 一律禁切，先于分类规则裁决。
        if (meta.hasPipe && (prev?.hasPipe ?: false)) return false
        return when (meta.cls) {
            // 空行恒分隔（调用方保证其已完结）。
            LineClass.empty -> true
            // 引用续行：前缀末行也是引用行 → 引用块跨行吸收，禁切。
            LineClass.quote -> prev?.cls != LineClass.quote
            // 列表续行：前缀末行被列表吸收（列表项 / 缩进续行 / 裸待办）→ 禁切。
            LineClass.listItem -> prev?.cls != LineClass.listItem &&
                prev?.cls != LineClass.continuation && prev?.cls != LineClass.todoItem
            // 裸待办不是硬块起始：开放段落会吸收它——保守一律禁切。
            LineClass.todoItem -> false
            LineClass.blockStart -> true
            // 表格起始资格取决于下一行分隔线；该行未完结时资格可被撤销，
            // 故要求前瞻行已完结。
            LineClass.tableStart -> lookaheadComplete
            // 与任何非空前缀末行之间都有段落合并/延续风险，禁切。
            LineClass.continuation, LineClass.other -> false
        }
    }

    /** 前缀扫描状态（围栏 / 数学块；两个 walk 共用以防语义漂移）。 */
    class ScanState {
        var inFence = false
        var inMath = false

        /** 消费一行，推进状态（与 parser 块级语义镜像）。 */
        fun advance(line: String) {
            if (inFence) {
                if (fenceRe.containsMatchIn(line)) inFence = false
                return
            }
            if (fenceRe.containsMatchIn(line)) {
                inFence = true
                return
            }
            if (inMath) {
                if (mathHasClosing(line)) inMath = false
                return
            }
            if (isMathOpener(line)) {
                // 裸 `$$` 或行内未闭合 → 跨行等待闭合；`$$x$$` 开闭同行 → 状态干净。
                if (!(line.trim() != DOLLAR && mathHasClosing(line))) inMath = true
            }
        }

        val clean: Boolean get() = !inFence && !inMath
    }

    /** 行切分（保留行起始偏移；`\n` 结尾时末行为空幻尾行——只可作解析输入，
     *  不可作切点）。 */
    fun splitLines(text: String): List<Pair<Int, String>> {
        val out = mutableListOf<Pair<Int, String>>()
        var start = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                out.add(start to text.substring(start, i))
                start = i + 1
            }
        }
        out.add(start to text.substring(start))
        return out
    }

    /** 从 [from]（行边界）起以干净状态扫描到文末，返回最大安全切点偏移（无则 null）。
     *  前置不变量：[from] 必须是干净状态的行边界。 */
    fun largestSafeCut(
        text: String,
        from: Int,
        isMediaUrl: (String) -> Boolean = { false },
    ): Int? {
        if (refDefAnywhereRe.containsMatchIn(text)) return null
        val base = from
        val region = text.substring(base)
        val lines = splitLines(region)
        val n = lines.size
        val state = ScanState()
        var cut: Int? = null
        var prev: LineMeta? = null
        for (k in 0 until n) {
            val content = lines[k].second
            val meta = classify(content, k, lines, isMediaUrl)
            // 候选切点 = 下一行起始偏移。准入门槛：① k ≥ 1（首行是 from 自身）；
            // ② k < n-1——切点行必须已完结（`\n` 终止）；③ 前缀扫描状态干净。
            if (k >= 1 && k < n - 1 && state.clean) {
                if (cutAllowed(meta, prev, lookaheadComplete = k + 1 < n - 1)) {
                    cut = base + lines[k].first
                }
            }
            // 状态推进在切点判定之后：围栏/数学块归属前缀扫描状态。
            state.advance(content)
            prev = meta
        }
        return cut
    }

    /** 单切点安全性判定（自包含，从文档头扫描；stream-perf §5）。
     *  [cut] 必须为行边界偏移；返回 true 时保证
     *  `parse(text[0..cut)) + parse(text[cut..))` 逐块 ≡ `parse(text)`。 */
    fun isSafeCut(
        text: String,
        cut: Int,
        isMediaUrl: (String) -> Boolean = { false },
    ): Boolean {
        if (cut <= 0 || cut >= text.length) return false
        if (refDefAnywhereRe.containsMatchIn(text)) return false
        val lines = splitLines(text)
        val j = lines.indexOfFirst { it.first == cut }
        if (j <= 0) return false // 非行边界 / 文档头
        // 切点行必须已完结（k < n-1）；幻尾行一并排除。
        if (j >= lines.size - 1) return false
        val state = ScanState()
        for (k in 0 until j) {
            state.advance(lines[k].second)
        }
        if (!state.clean) return false
        return cutAllowed(
            classify(lines[j].second, j, lines, isMediaUrl),
            classify(lines[j - 1].second, j - 1, lines, isMediaUrl),
            lookaheadComplete = j + 1 < lines.size - 1,
        )
    }
}
