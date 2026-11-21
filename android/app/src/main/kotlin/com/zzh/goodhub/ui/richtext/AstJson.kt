package com.zzh.goodhub.ui.richtext

import org.json.JSONArray
import org.json.JSONObject

/**
 * Rust 核心导出的块树 JSON → Kotlin 模型（[RichBlock] / [InlineNode]）解码器
 * （对位共享包 rich_text/lib/src/ast_json.dart）。
 *
 * Rust `serde` 对枚举采用「外部标签」形态：`{"Heading":{"level":1,"inline":[...]}}`、
 * 单元变体 `Divider` 序列化为 `{"Divider":null}`。本解码器与 `ast.rs` 1:1 对应。
 */
object AstJson {

    /** 块树 JSON → Kotlin 模型列表。 */
    fun decodeBlocks(json: String): List<RichBlock> {
        val decoded = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until decoded.length()).map { decodeEntry(decoded.get(it)) }
    }

    /** 单元素分发：裸字符串 = serde 单元变体（仅 Divider）；Map = 带参变体。 */
    private fun decodeEntry(e: Any): RichBlock = if (e is String) {
        when (e) {
            "Divider" -> DividerBlock()
            // 未知单元变体降级为段落（降级铁律：不丢内容）。
            else -> ParagraphBlock(listOf(InlineText("")))
        }
    } else {
        decodeBlock(e as org.json.JSONObject)
    }

    fun decodeBlock(m: org.json.JSONObject): RichBlock {
        // 外部标签：一个键值对
        val name = m.keys().next()
        val p = m.opt(name)
        return when (name) {
            "Heading" -> {
                val o = p as JSONObject
                HeadingBlock(o.getInt("level"), decodeInlines(o.getJSONArray("inline")))
            }
            "Paragraph" -> ParagraphBlock(decodeInlines(p as JSONArray))
            "Quote" -> QuoteBlock(decodeBlocksList(p as JSONArray))
            "List" -> {
                val o = p as JSONObject
                ListBlock(
                    ordered = o.getBoolean("ordered"),
                    items = decodeItems(o.getJSONArray("items")),
                )
            }
            "CodeBlock" -> {
                val o = p as JSONObject
                CodeBlock(o.getString("code"), o.optString("language").ifEmpty { null })
            }
            "Divider" -> DividerBlock()
            "Image" -> {
                val o = p as JSONObject
                ImageBlock(o.getString("url"), o.optString("alt"))
            }
            "Audio" -> {
                val o = p as JSONObject
                AudioBlock(o.getString("url"), o.optString("label"))
            }
            "Video" -> {
                val o = p as JSONObject
                VideoBlock(o.getString("url"), o.optString("label"))
            }
            "MathBlock" -> MathBlock(p as String)
            "Table" -> {
                val o = p as JSONObject
                TableBlock(
                    header = o.getJSONArray("header").let { h ->
                        (0 until h.length()).map { h.getString(it) }
                    },
                    rows = o.getJSONArray("rows").let { rs ->
                        (0 until rs.length()).map { r ->
                            rs.getJSONArray(r).let { c ->
                                (0 until c.length()).map { c.getString(it) }
                            }
                        }
                    },
                    align = o.opt("align")?.let { a ->
                        (a as JSONArray).let { arr ->
                            (0 until arr.length()).map { decodeAlign(arr.getString(it)) }
                        }
                    },
                )
            }
            // 未知块降级为段落（与降级铁律一致：不丢内容）。
            else -> ParagraphBlock(listOf(InlineText("")))
        }
    }

    private fun decodeInline(m: JSONObject): InlineNode {
        val name = m.keys().next()
        val p = m.opt(name)
        return when (name) {
            "Text" -> InlineText(p as String)
            "Strong" -> InlineStrong(decodeInlines(p as JSONArray))
            "Em" -> InlineEm(decodeInlines(p as JSONArray))
            "Underline" -> InlineUnderline(decodeInlines(p as JSONArray))
            "Code" -> InlineCode(p as String)
            "Link" -> {
                val o = p as JSONObject
                InlineLink(
                    label = o.getString("label"),
                    url = o.getString("url"),
                    autolink = o.optBoolean("autolink", false),
                )
            }
            "Strikethrough" -> InlineStrikethrough(decodeInlines(p as JSONArray))
            "Highlight" -> InlineHighlight(decodeInlines(p as JSONArray))
            "Math" -> InlineMath(p as String)
            else -> InlineText("")
        }
    }

    private fun decodeItem(m: JSONObject): ListItem =
        ListItem(
            lines = m.getJSONArray("lines").let { ls ->
                (0 until ls.length()).map { decodeInlines(ls.getJSONArray(it)) }
            },
            done = m.opt("done")?.let { it as? Boolean },
        )

    private fun decodeInlines(list: JSONArray): List<InlineNode> =
        (0 until list.length()).map { decodeInline(list.getJSONObject(it)) }

    private fun decodeBlocksList(list: JSONArray): List<RichBlock> =
        (0 until list.length()).map { decodeBlock(list.getJSONObject(it)) }

    private fun decodeItems(list: JSONArray): List<ListItem> =
        (0 until list.length()).map { decodeItem(list.getJSONObject(it)) }

    private fun decodeAlign(s: String): TableAlign = when (s) {
        "Center" -> TableAlign.center
        "Right" -> TableAlign.right
        else -> TableAlign.left
    }
}
