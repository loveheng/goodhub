package com.zzh.goodhub.ui.richtext

/**
 * 富文本模型 AST（对位共享包 rich_text/lib/rich_text.dart 抽象层，Kotlin 端
 * P4 平移切片一）。降级铁律：**宁可样式平，不可吞内容**——不认识的块一律
 * 降级为段落，绝不丢弃任何字符。渲染器不进本层——Kotlin 渲染器（对位
 * RichTextView）为 goodhub 只读宿主形态。
 */

// ---------- 行内 ----------

/** 行内节点。 */
sealed class InlineNode

/** 纯文本。 */
data class InlineText(val text: String) : InlineNode()

/** 粗体（`**` 或 `__`）。 */
data class InlineStrong(val children: List<InlineNode>) : InlineNode()

/** 斜体（`*` 或 `_`）。 */
data class InlineEm(val children: List<InlineNode>) : InlineNode()

/** 下划线（`<u>` 标签；md 生态事实标准，解析/渲染/序列化三出口同源）。 */
data class InlineUnderline(val children: List<InlineNode>) : InlineNode()

/** 行内代码。 */
data class InlineCode(val code: String) : InlineNode()

/**
 * 链接（`[文字](url)`）。**默认不可点击**，仅以链接样式呈现。
 *
 * [autolink] = true 表示由自动链接（裸 `url` / `www.` / `mailto:`）识别而来：
 * label 即 url，序列化回裸 url。
 */
data class InlineLink(
    val label: String,
    val url: String,
    val autolink: Boolean = false,
) : InlineNode()

/** 删除线（~~text~~，GFM 官方扩展）。 */
data class InlineStrikethrough(val children: List<InlineNode>) : InlineNode()

/** 高亮（==text==，Pandoc/Obsidian 事实标准）。 */
data class InlineHighlight(val children: List<InlineNode>) : InlineNode()

/**
 * 行内数学（`$...$`，LaTeX 源码原样存储，内部标记不递归解析；渲染由消费端负责）。
 * [source] = 定界符内裸 LaTeX（不含 `$`）。
 */
data class InlineMath(val source: String) : InlineNode()

// ---------- 块级 ----------

/** 块节点。 */
sealed class RichBlock

/** 标题（level 1-6）。 */
data class HeadingBlock(val level: Int, val inline: List<InlineNode>) : RichBlock()

/** 段落。 */
data class ParagraphBlock(val inline: List<InlineNode>) : RichBlock()

/** 表格列对齐（GFM `:---` / `:--:` / `---:`）。 */
enum class TableAlign { left, center, right }

/**
 * 表格块（GFM 官方扩展）。单元格以**纯文本字面**存储，渲染层对单元格做
 * 行内解析，往返幂等且 UI 无残壳。
 */
data class TableBlock(
    val header: List<String>,
    val rows: List<List<String>>,
    val align: List<TableAlign>? = null,
) : RichBlock()

/** 引用块（内部递归解析，支持引用内多段）。 */
data class QuoteBlock(val children: List<RichBlock>) : RichBlock()

/**
 * 列表项。[done] 非 null 表示这是待办项（可勾选）。
 * [lines] 首行为 `- `/`1. `/`- [ ] ` 标记后的内容；后续元素为「续行」。
 */
data class ListItem(
    val lines: List<List<InlineNode>>,
    val done: Boolean? = null,
) {
    /** 首行内容（兼容旧单行调用；多行项请直接用 [lines]）。 */
    val inline: List<InlineNode>
        get() = if (lines.isEmpty()) listOf(InlineText("")) else lines[0]
}

/** 列表（有序 / 无序）。 */
data class ListBlock(val ordered: Boolean, val items: List<ListItem>) : RichBlock()

/** 代码块（围栏 ```）。 */
data class CodeBlock(val code: String, val language: String? = null) : RichBlock()

/** 分隔线。 */
class DividerBlock : RichBlock()

/** 行内图片块（整行 `![alt](url)`）。 */
data class ImageBlock(val url: String, val alt: String = "") : RichBlock()

/** 行内音频块（整行 `[label](url)` 且 url 后缀命中音频白名单）。 */
data class AudioBlock(val url: String, val label: String = "") : RichBlock()

/** 行内视频块（整行 `[label](url)` 且 url 后缀命中视频白名单）。 */
data class VideoBlock(val url: String, val label: String = "") : RichBlock()

/**
 * 块级数学公式（`$$...$$`，可跨多行；LaTeX 源码原样存储）。[source] = 开闭
 * `$$` 之间内容（可能含换行）；无闭合时解析层降级为段落（降级铁律：不丢内容）。
 */
data class MathBlock(val source: String) : RichBlock()

// ---------- 媒体 url 后缀分类 ----------

/** 媒体 url 后缀归类（rich-text-media.md §2 白名单两档）。 */
enum class MediaSuffix {
    /** 音频，可直接内嵌播放。 */
    audioPlayable,

    /** 音频但平台兼容性存疑（如 .amr）：呈现层降级为文件卡不进播放器。 */
    audioDegrade,

    /** 视频。 */
    video,

    /** 非媒体或未识别。 */
    unknown,
}

private val audioPlayableExt = setOf(".mp3", ".m4a", ".aac", ".wav", ".opus")
private val audioDegradeExt = setOf(".amr")
private val videoExt = setOf(".mp4", ".mov", ".webm", ".m3u8")

/** url → 后缀归类。剥 query 与 fragment、小写后与白名单比对；parse 与呈现层
 *  共用此单一事实源。 */
fun classifyMediaUrl(url: String): MediaSuffix {
    val path = url.substringBefore('?').substringBefore('#')
    val dot = path.lastIndexOf('.')
    if (dot < 0 || dot == path.length - 1) return MediaSuffix.unknown
    val ext = path.substring(dot).lowercase()
    return when {
        ext in audioPlayableExt -> MediaSuffix.audioPlayable
        ext in audioDegradeExt -> MediaSuffix.audioDegrade
        ext in videoExt -> MediaSuffix.video
        else -> MediaSuffix.unknown
    }
}
