package goodhub.core.cloud

/**
 * 通用 SSE（text/event-stream）帧解析（Dart `sse_parser.dart` 语义镜像，P1 云
 * 客户端族抽纯）。实现 WHATWG SSE 规范常用子集：
 * - 事件以空行分隔，`field: value` 行逐条累积；
 * - 多行 `data` 以 `\n` 连接后作为一帧交付；
 * - `event` 字段携带事件名（规范缺省 'message'）；
 * - 以 `:` 开头的行是注释/心跳，忽略；
 * - 首行 UTF-8 BOM 剥除；`\r\n` 与 `\n` 行尾均支持。
 *
 * 协议客户端只消费 data/event 两字段；id/retry 解析后丢弃。
 */

/** 单个 SSE 事件（空行结算的一帧）。 */
data class SseEvent(val event: String, val data: String)

private fun splitLines(chunks: Sequence<String>): Sequence<String> = sequence {
    var buf = ""
    for (c in chunks) {
        buf += c
        while (true) {
            val idx = buf.indexOf('\n')
            if (idx < 0) break
            var line = buf.substring(0, idx)
            if (line.endsWith('\r')) line = line.substring(0, line.length - 1)
            buf = buf.substring(idx + 1)
            yield(line)
        }
    }
    if (buf.isNotEmpty()) yield(buf)
}

/**
 * 把文本块流切成 SSE 事件流。纯解析、无 I/O。
 * [onActivity]：任意行到达 = 传输层有字节流动（含心跳注释帧），证明连接活着。
 */
fun parseSse(chunks: Sequence<String>, onActivity: (() -> Unit)? = null): Sequence<SseEvent> = sequence {
    var firstLine = true
    var eventName = "message"
    val dataLines = mutableListOf<String>()
    for (raw in splitLines(chunks)) {
        onActivity?.invoke()
        var l = raw
        if (firstLine) {
            // UTF-8 BOM（EF BB BF）解码残留
            if (l.startsWith('\uFEFF')) l = l.substring(1)
            firstLine = false
        }
        if (l.isEmpty()) {
            // 空行结算一帧；无 data 的空行（如仅 event 字段）按规范整帧丢弃
            if (dataLines.isNotEmpty()) {
                yield(SseEvent(eventName, dataLines.joinToString("\n")))
            }
            eventName = "message"
            dataLines.clear()
            continue
        }
        if (l.startsWith(":")) continue // 注释/心跳行
        val colon = l.indexOf(':')
        val field = if (colon < 0) l else l.substring(0, colon)
        var value = if (colon < 0) "" else l.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1) // 规范：剥一个前导空格
        when (field) {
            "event" -> eventName = value
            "data" -> dataLines.add(value)
            else -> Unit // id/retry 与未知字段：当前无语义，丢弃
        }
    }
    // 流结束时残余未结算帧丢弃（无终止空行 = 帧未完结，契约如此不猜测补全）
}
