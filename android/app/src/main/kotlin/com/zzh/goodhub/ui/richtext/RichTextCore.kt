package com.zzh.goodhub.ui.richtext

/**
 * rich_text Rust 核心绑定 + parse 主入口（对位 MarkdownSubsetParser.parse +
 * src/ffi.dart，native-migration P4 解析器切片四）。
 *
 * 块级解析委托给 Rust 核心（方案 B 单一事实源，与 Dart 侧同一 librich_text_uniffi.so）；
 * R3 引用链接与 \r\n 归一化留在 Kotlin 侧预处理（同 Dart 口径）。
 */
object RichTextCore {

    private external fun parseToJsonNative(input: ByteArray): String?

    private var loaded = false
        @Synchronized get

    @Synchronized
    private fun ensureLoaded() {
        if (!loaded) {
            System.loadLibrary("rich_text_core")
            loaded = true
        }
    }

    /** Markdown 子集 → 块树 JSON（Rust 核心）。 */
    private fun parseToJson(markdown: String): String? {
        ensureLoaded()
        return parseToJsonNative(markdown.toByteArray(Charsets.UTF_8))
    }

    /** Markdown 子集 → 块树（R3 预处理 + Rust 核心 + JSON 解码）。 */
    fun parse(markdown: String): List<RichBlock> {
        val lines = markdown.replace(Regex("\r\n?"), "\n").split('\n')

        // R3 第一遍：收集引用定义 `[id]: url`（id 大小写不敏感），定义行作 meta 剥离。
        val defRe = Regex("^\\s*\\[([^\\]]+)\\]:\\s*(\\S+)")
        val refDefs = mutableMapOf<String, String>()
        val body = mutableListOf<String>()
        for (line in lines) {
            val m = defRe.find(line)
            if (m != null) {
                refDefs[m.groupValues[1].lowercase()] = m.groupValues[2]
            } else {
                body.add(line)
            }
        }

        // R3 第二遍：已识别的 `[text][id]` 重写为 `[text](url)`；孤立 `[text][id]`
        // （id 无定义）留字面——R1 护城河由动作层标注，解析器不静默吞。
        val joined = body.joinToString("\n")
        val resolved = if (refDefs.isEmpty()) {
            joined
        } else {
            Regex("\\[([^\\]]*)\\]\\[([^\\]]*)\\]").replace(joined) { m ->
                val url = refDefs[m.groupValues[2].lowercase()]
                if (url == null) m.value else "[${m.groupValues[1]}]($url)"
            }
        }

        // 块级解析委托给 Rust 核心；JSON 解码失败 = 终态降级为空（防御 Rust
        // panic 桥面）。语义对位 Dart decodeBlocks 的 jsonDecode 防御。
        val json = parseToJson(resolved) ?: return emptyList()
        return AstJson.decodeBlocks(json)
    }
}
