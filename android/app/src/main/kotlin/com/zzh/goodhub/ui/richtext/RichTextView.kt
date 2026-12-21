package com.zzh.goodhub.ui.richtext

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import androidx.compose.ui.text.withStyle

/**
 * 阅读轨富文本只读渲染（对位 lib/ui/rich_text_view.dart，M4-T3 / D12）。
 *
 * 输入 = 已解析块树 `List<RichBlock>`（parse 由调用点经 [RichTextCore] 完成，
 * 本组件只依赖 AST）。
 *
 * - 降级铁律沿用解析器口径：**宁可样式平，不可吞内容**——媒体块
 *   （Image/Audio/Video）降级为链接文本行（Indigo 数据指针色），不内嵌
 *   播放器不丢信息；
 * - 行内链接不可点击（点击 = 复制 URL 替代跳转，零新依赖）；
 * - todo 勾选只读呈现（☐/☑ 字形，无交互）。
 */
@Composable
fun RichTextView(blocks: List<RichBlock>) {
    Column(Modifier.padding(top = 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in blocks) {
            when (b) {
                is HeadingBlock -> HeadingRender(b)
                is ParagraphBlock -> ParagraphRender(b)
                is QuoteBlock -> QuoteRender(b)
                is ListBlock -> ListRender(b)
                is CodeBlock -> CodeRender(b.code, b.language)
                is MathBlock -> CodeRender("$${b.source}$$", null)
                is TableBlock -> TableRender(b)
                is DividerBlock -> DividerRender()
                is ImageBlock -> MediaLine("🖼 图片", b.alt, b.url)
                is AudioBlock -> MediaLine("🎧 音频", b.label, b.url)
                is VideoBlock -> MediaLine("🎬 视频", b.label, b.url)
            }
        }
    }
}

@Composable
private fun HeadingRender(b: HeadingBlock) {
    val t = LocalConsoleTokens.current
    val size = when (b.level) {
        1 -> 19.0
        2 -> 17.0
        3 -> 15.5
        else -> 14.5
    }
    Text(
        text = rememberInlineSpans(b.inline, t),
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        style = TextStyle(fontSize = size.sp, fontWeight = FontWeight.SemiBold),
    )
}

@Composable
private fun ParagraphRender(b: ParagraphBlock) {
    Text(
        text = rememberInlineSpans(b.inline, LocalConsoleTokens.current),
        modifier = Modifier.padding(vertical = 3.dp),
        style = TextStyle(
            fontSize = Fsz.reading,
            lineHeight = 15f.sp * 1.6f,
            letterSpacing = 0.02.em,
        ),
    )
}

@Composable
private fun QuoteRender(b: QuoteBlock) {
    val t = LocalConsoleTokens.current
    Row(
        Modifier
            .padding(vertical = 4.dp)
            .height(IntrinsicSize.Min),
    ) {
        Box(Modifier.fillMaxHeight().width(3.dp).background(t.hairline))
        Spacer(Modifier.width(8.dp))
        Column {
            for (c in b.children) {
                when (c) {
                    is HeadingBlock -> HeadingRender(c)
                    is ParagraphBlock -> ParagraphRender(c)
                    is QuoteBlock -> QuoteRender(c)
                    is ListBlock -> ListRender(c)
                    is CodeBlock -> CodeRender(c.code, c.language)
                    is MathBlock -> CodeRender("$${c.source}$$", null)
                    is TableBlock -> TableRender(c)
                    is DividerBlock -> DividerRender()
                    is ImageBlock -> MediaLine("🖼 图片", c.alt, c.url)
                    is AudioBlock -> MediaLine("🎧 音频", c.label, c.url)
                    is VideoBlock -> MediaLine("🎬 视频", c.label, c.url)
                }
            }
        }
    }
}

@Composable
private fun ListRender(b: ListBlock) {
    Column(Modifier.padding(vertical = 3.dp)) {
        for ((i, item) in b.items.withIndex()) {
            ListItemRender(item, if (b.ordered) "${i + 1}." else "•")
        }
    }
}

@Composable
private fun CodeRender(code: String, language: String?) {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(t.codeBg, RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(8.dp),
    ) {
        if (!language.isNullOrEmpty()) {
            Text(
                text = language,
                modifier = Modifier.padding(bottom = 4.dp),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.microSm,
                    color = t.terminalMuted,
                ),
            )
        }
        SelectionContainer {
            Text(
                text = code,
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.note),
            )
        }
    }
}

@Composable
private fun TableRender(b: TableBlock) {
    val t = LocalConsoleTokens.current
    // 列宽自适应的简明形态：逐行 Row + 单元格 weight 均分（超宽交给外层
    // 横向滚动兜底——宁可样式平，不丢内容）。
    Column(
        Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .border(0.6.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        Row(Modifier.background(t.codeBg)) {
            for (c in b.header) {
                Text(
                    text = c,
                    modifier = Modifier.weight(1f).padding(6.dp),
                    style = TextStyle(fontSize = Fsz.note, fontWeight = FontWeight.SemiBold),
                )
            }
        }
        for (row in b.rows) {
            Row {
                for (c in row) {
                    Text(
                        text = c,
                        modifier = Modifier.weight(1f).padding(6.dp),
                        style = TextStyle(fontSize = Fsz.note),
                    )
                }
            }
        }
    }
}

@Composable
private fun DividerRender() {
    val t = LocalConsoleTokens.current
    Column(
        Modifier
            .padding(vertical = 6.dp)
            .fillMaxWidth()
            .height(0.7.dp)
            .background(t.hairline),
    ) {}
}

/** 媒体块降级呈现（M 阶段不内嵌播放器/图片——链接文本行不丢信息）。
 *  点击复制 URL（链接不可点、零新依赖，复制替代跳转）。 */
@Composable
private fun MediaLine(kind: String, label: String, url: String) {
    val t = LocalConsoleTokens.current
    val clipboard = LocalClipboardManager.current
    Row(
        Modifier
            .clickable { clipboard.setText(AnnotatedString(url)) }
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$kind ",
            style = TextStyle(fontSize = Fsz.body, color = t.terminalMuted),
        )
        Text(
            text = label.ifEmpty { url },
            style = TextStyle(
                fontSize = Fsz.mediaLabel,
                color = t.dataRef,
                textDecoration = TextDecoration.Underline,
            ),
        )
    }
}

@Composable
private fun ListItemRender(item: ListItem, marker: String) {
    val first = item.lines.firstOrNull() ?: listOf(InlineText(""))
    Column(Modifier.padding(vertical = 1.5.dp)) {
        Row {
            Text(
                text = when (item.done) {
                    null -> marker
                    true -> "☑"
                    false -> "☐"
                },
                modifier = Modifier.width(if (item.done != null) 22.dp else 18.dp),
                style = TextStyle(fontSize = Fsz.listPrimary),
            )
            Text(
                text = rememberInlineSpans(first, LocalConsoleTokens.current),
                modifier = Modifier.weight(1f),
                style = TextStyle(
                    fontSize = Fsz.reading,
                    textDecoration = if (item.done == true) TextDecoration.LineThrough else null,
                ),
            )
        }
        // 续行（≥2 空格缩进归属同项）：与首行同列缩进呈现。
        for (cont in item.lines.drop(1)) {
            Text(
                text = rememberInlineSpans(cont, LocalConsoleTokens.current),
                modifier = Modifier
                    .padding(start = if (item.done != null) 22.dp else 18.dp)
                    .fillMaxWidth(),
                style = TextStyle(fontSize = Fsz.reading),
            )
        }
    }
}

/** 行内模型记忆化（2026-12-20 滑动手感优化 B）：inlineSpans 为裸函数（每块每
 *  次重组重建 AnnotatedString）——remember(nodes, tokens) 锚定后同块重组/离组
 *  复归零构建直取缓存。 */
@Composable
private fun rememberInlineSpans(nodes: List<InlineNode>, t: goodhub.core.tokens.ConsoleTokens): AnnotatedString =
    remember(nodes, t) { inlineSpans(nodes, t) }

/** 行内节点 → AnnotatedString（样式 span 逐字对位 Dart 侧 _inline 口径）。 */
private fun inlineSpans(nodes: List<InlineNode>, t: goodhub.core.tokens.ConsoleTokens): AnnotatedString =
    buildAnnotatedString {
        fun walk(n: InlineNode) {
            when (n) {
                is InlineText -> append(n.text)
                is InlineStrong -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    n.children.forEach { walk(it) }
                }
                is InlineEm -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    n.children.forEach { walk(it) }
                }
                is InlineUnderline -> withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) {
                    n.children.forEach { walk(it) }
                }
                is InlineStrikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    n.children.forEach { walk(it) }
                }
                is InlineHighlight -> withStyle(SpanStyle(background = t.codeBg)) {
                    n.children.forEach { walk(it) }
                }
                is InlineCode -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.body,
                        background = t.codeBg,
                    ),
                ) { append(n.code) }
                is InlineMath -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.body,
                        background = t.codeBg,
                    ),
                ) { append("$${n.source}$") }
                is InlineLink -> withStyle(
                    SpanStyle(color = t.dataRef, textDecoration = TextDecoration.Underline),
                ) { append(n.label) }
            }
        }
        nodes.forEach { walk(it) }
    }
