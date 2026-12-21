package com.zzh.goodhub.ui.richtext

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.zzh.goodhub.ui.primitives.SafeCut

/**
 * 流式块缓存（P1 核心，stream-perf §4；对位 lib/ui/components/streaming_rich_text.dart
 * StreamingBlockCache）：稳定前缀（AST 只增不减）+ 活跃尾部（每次喂入重解析）。
 * 不变量：`stableBlocks + tailBlocks` ≡ 全文 `parse`（SafeCut 等价性门禁保证）。
 */
class StreamingBlockCache(private val parser: (String) -> List<RichBlock> = RichTextCore::parse) {

    private var stableBlocks: List<RichBlock> = emptyList()
    private var tailBlocks: List<RichBlock> = emptyList()
    private var stableLen = 0
    private var hasRefDefs = false

    /** 稳定前缀块（widget 侧缓存其渲染产物）。 */
    val stable: List<RichBlock> get() = stableBlocks

    /** 活跃尾部块（每次喂入重算）。 */
    val tail: List<RichBlock> get() = tailBlocks

    /** 稳定前缀文本长度（归一化坐标；widget 侧据此失效渲染缓存）。 */
    val stableLength: Int get() = stableLen

    /** 当前完整块视图（稳定前缀 + 活跃尾部）。 */
    val blocks: List<RichBlock> get() = stableBlocks + tailBlocks

    /** 喂入当前全量文本（流式追加语义；只增长，收缩时防御性全量重置）。 */
    fun ingest(raw: String) {
        // 与 parser 内部同口径的换行归一化（切点坐标在归一化文本上维护）。
        val text = raw.replace("\r\n", "\n").replace("\r", "\n")
        // 不变量防御：稳定长度必须落在行边界且不越界（TrackText 只增不减，
        // 此处仅兜底异常输入）。
        if (text.length < stableLen ||
            (stableLen > 0 && text.getOrNull(stableLen - 1) != '\n')
        ) {
            reset()
        }
        if (!hasRefDefs && text.contains(Regex("(^|\n)\\s*\\[[^\\]]+\\]:\\s*(\\S+)"))) {
            // 引用定义闩锁：定义可被任意位置引用，禁一切切点，退化全量 parse。
            hasRefDefs = true
            reset()
        }
        if (!hasRefDefs) {
            val cut = SafeCut.largestSafeCut(text, stableLen)
            if (cut != null && cut > stableLen) {
                stableBlocks = stableBlocks + parser(text.substring(stableLen, cut))
                stableLen = cut
            }
        }
        tailBlocks = if (text.length == stableLen) {
            emptyList()
        } else {
            parser(text.substring(stableLen))
        }
    }

    private fun reset() {
        stableBlocks = emptyList()
        stableLen = 0
    }
}

/** 跨离组解析缓存注册表（2026-12-20 滑动优化）：LazyColumn 条目离组 dispose 会摧毁
 *  per-composition 的 StreamingBlockCache——回滚到长回复即全文重解析（Rust 核心 +
 *  Kotlin 逐行 regex 预处理，主线程尖峰）。cacheKey 非空时缓存挂本表跨离组存活，
 *  回滚只重解析有界尾部。WeakHashMap 随 key（轨道条目）生命周期自动回收；访问恒在
 *  主线程（组合线程约束），无需加锁。 */
private val streamCacheRegistry = java.util.WeakHashMap<Any, StreamingBlockCache>()

/**
 * 流式富文本渲染（P1，stream-perf §4；对位 Dart 侧 StreamingRichText widget 壳）：
 * - 稳定前缀缓存渲染——稳定长度不变时跨重组复用同一渲染（Compose 侧经
 *   remember(stableLength) 失效：前缀未增长即直接复用列，不重走块渲染）；
 * - 尾块每次重组重建（范围 = 当前流式块，代价有界）；
 * - 主题切换无需失效缓存：块渲染经 LocalConsoleTokens 读 token，重组自刷新。
 *
 * [cacheKey] 非空 = 解析缓存挂 [streamCacheRegistry] 跨离组存活（聊天轨传条目身份，
 * 回滚长回复零全量重解析）；缺省 null = per-composition 缓存（既有语义不变）。
 */
@Composable
fun StreamingRichText(text: String, cacheKey: Any? = null) {
    val cache = if (cacheKey != null) {
        streamCacheRegistry.getOrPut(cacheKey) { StreamingBlockCache() }
    } else {
        remember { StreamingBlockCache() }
    }
    var stableRender: (@Composable () -> Unit)? by remember { mutableStateOf(null) }
    var renderedAtLen by remember { mutableStateOf(-1) }

    remember(text) { cache.ingest(text) }
    if (cache.stableLength != renderedAtLen) {
        val stableView = cache.stable
        stableRender = { RichTextView(stableView) }
        renderedAtLen = cache.stableLength
    }

    val children: List<@Composable () -> Unit> = buildList {
        if (cache.stable.isNotEmpty()) stableRender?.let { add(it) }
        if (cache.tail.isNotEmpty()) {
            val tailView = cache.tail
            add { RichTextView(tailView) }
        }
    }
    if (children.isEmpty()) return
    Column {
        for (child in children) child()
    }
}
