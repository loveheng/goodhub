package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.MemoryEntryMirror
import goodhub.core.tool.MemoryStoreMirror
import java.io.File
import java.time.Instant

/**
 * 记忆沙盒宿主服务（语义源 lib/sandbox/memory_store.dart，M4-T2，契约逐位
 * 镜像；native-migration P3｜2 宿主服务归位）。
 *
 * - 三件套持久化：memory.md / lessons.md（FC1 锚点条目）+ ops.log（JSONL 审计）；
 * - 锚点行格式：`<!-- id: mem_001, scope: user, tags: [a,b], ts: 123 -->`，
 *   锚点行开新条目，其余行为正文；无锚点前置内容归 id=null 条目（用户手写容错）；
 * - id 单调分配 mem_(max+1) 三位零填充；scope 写入门槛 D8 四形态；
 * - 复合读-改-写互斥（P0-A）：调用方串行化（生产经 :app 单线程调度器）。
 */
class MemoryStoreBridge(
    private val dir: File,
    private val clock: () -> Instant = { Instant.now() },
) : MemoryStoreMirror {

    /** scope 写入门槛（G4/P2-5）：user + srv:<id> + session + ws:<convId>。 */
    private val scopeRegex = Regex("^(user|srv:[A-Za-z0-9_-]+|session|ws:[A-Za-z0-9_-]+)\$")

    private fun memoryFile() = File(dir, "memory.md")
    private fun lessonsFile() = File(dir, "lessons.md")
    private fun opsFile() = File(dir, "ops.log")

    override fun remember(content: String, tags: Set<String>, scope: String): MemoryEntryMirror {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("记忆条目内容不能为空")
        if (!scopeRegex.matches(scope)) {
            throw IllegalArgumentException("scope 必须为 user / srv:<id> / session / ws:<convId>：$scope")
        }
        dir.mkdirs()
        val entries = readEntries(memoryFile()).toMutableList()
        val entry = MemoryEntryMirror(
            id = nextId(entries),
            scope = scope,
            tags = tags.toList(),
            ts = clock().toEpochMilli().toString(),
            content = trimmed,
        )
        entries.add(entry)
        memoryFile().writeText(renderFile(entries))
        return entry
    }

    fun addLesson(content: String, tags: Set<String> = emptySet(), scope: String = "user"): MemoryEntryMirror {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("记忆条目内容不能为空")
        if (!scopeRegex.matches(scope)) {
            throw IllegalArgumentException("scope 必须为 user / srv:<id> / session / ws:<convId>：$scope")
        }
        dir.mkdirs()
        val entries = readEntries(lessonsFile()).toMutableList()
        val entry = MemoryEntryMirror(
            id = nextId(entries),
            scope = scope,
            tags = tags.toList(),
            ts = clock().toEpochMilli().toString(),
            content = trimmed,
        )
        entries.add(entry)
        lessonsFile().writeText(renderFile(entries))
        return entry
    }

    override fun listMemories(): List<MemoryEntryMirror> = readEntries(memoryFile())

    fun listLessons(): List<MemoryEntryMirror> = readEntries(lessonsFile())

    /** 编辑单条（保真B｜1 记忆板接线）：锚点条目正文重写；无锚点/缺席返 false。 */
    fun updateEntry(id: String, content: String, lessons: Boolean): Boolean {
        val f = if (lessons) lessonsFile() else memoryFile()
        val entries = readEntries(f)
        val idx = entries.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return false
        val updated = entries.toMutableList()
        updated[idx] = entries[idx].copy(content = trimmed)
        dir.mkdirs()
        f.writeText(renderFile(updated))
        return true
    }

    /** 删除单条（记忆板接线）：按 id 移除；无锚点/缺席返 false。 */
    fun deleteEntry(id: String, lessons: Boolean): Boolean {
        val f = if (lessons) lessonsFile() else memoryFile()
        val entries = readEntries(f)
        val kept = entries.filter { it.id != id }
        if (kept.size == entries.size) return false
        dir.mkdirs()
        f.writeText(renderFile(kept))
        return true
    }

    /** 粉碎 user 域（记忆板「粉碎用户级记忆」）：memory+lessons 双文件；返清除数。 */
    fun purgeUserScope(): Int {
        var purged = 0
        for (f in listOf(memoryFile(), lessonsFile())) {
            val entries = readEntries(f)
            val kept = entries.filter { it.scope != "user" }
            purged += entries.size - kept.size
            if (kept.size != entries.size) {
                dir.mkdirs()
                f.writeText(renderFile(kept))
            }
        }
        return purged
    }

    /** 全量导出（FC1 可恢复：memory + lessons 原文含锚点行）。 */
    fun exportAll(): String = buildString {
        listOf(memoryFile() to "# Memory", lessonsFile() to "# Lessons").forEach { (f, header) ->
            append(header).append("\n\n")
            append(if (f.exists()) f.readText() else "")
            append("\n\n")
        }
    }

    /** ops.log 审计行（JSONL 解析；损坏行跳过留痕）。 */
    data class OpsLine(val ok: Boolean, val tool: String, val server: String, val ts: String, val error: String?)

    fun listOps(): List<OpsLine> {
        val f = opsFile()
        if (!f.exists()) return emptyList()
        val gson = com.google.gson.Gson()
        val out = mutableListOf<OpsLine>()
        f.readLines().forEach { line ->
            if (line.isBlank()) return@forEach
            runCatching {
                val m = gson.fromJson(line, Map::class.java) as Map<*, *>
                out.add(
                    OpsLine(
                        ok = m["ok"] == true,
                        tool = m["tool"] as? String ?: "?",
                        server = m["server"] as? String ?: "local",
                        ts = m["ts"] as? String ?: "",
                        error = m["error"] as? String,
                    ),
                )
            }.onFailure {
                System.err.println("[DEGRADE] memory-store: ops 行解析失败: ${line.take(60)}")
            }
        }
        return out
    }

    /** 卸载清扫（D8 生命周期绑定）：清除 memory + lessons 中 srv:<serverId> 绑定条目。 */
    fun purgeServerScope(serverId: String): Int {
        require(serverId.isNotEmpty()) { "serverId 不能为空" }
        val target = "srv:$serverId"
        var purged = 0
        for (f in listOf(memoryFile(), lessonsFile())) {
            val entries = readEntries(f)
            val kept = entries.filter { it.scope != target }
            purged += entries.size - kept.size
            if (kept.size != entries.size) {
                dir.mkdirs()
                f.writeText(renderFile(kept))
            }
        }
        return purged
    }

    /** JSONL 审计追加（server='local' 对位由调用方传）。 */
    override fun audit(server: String, tool: String, ok: Boolean, error: String?) {
        dir.mkdirs()
        rotateOpsLogIfNeeded()
        val line = buildString {
            append("{\"ts\":${jsonStr(clock().toString())}")
            append(",\"server\":${jsonStr(server)}")
            append(",\"tool\":${jsonStr(tool)}")
            append(",\"ok\":$ok")
            error?.let { append(",\"error\":${jsonStr(it)}") }
            append("}")
        }
        opsFile().appendText("$line\n")
    }

    private fun rotateOpsLogIfNeeded() {
        val f = opsFile()
        if (!f.exists() || f.length() < OPS_LOG_MAX_BYTES) return
        runCatching { f.renameTo(File("${f.path}.1")) }
            .onFailure { // DEGRADE: ops.log rotate failed（不阻断审计追加）
            }
    }

    private fun jsonStr(s: String): String = "\"" + s
        .replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    companion object {
        const val MEMORY_FILE_NAME = "memory.md"
        const val LESSONS_FILE_NAME = "lessons.md"
        const val OPS_LOG_FILE_NAME = "ops.log"
        private const val OPS_LOG_MAX_BYTES = 10 shl 20

        /** 锚点渲染：`<!-- id: mem_001, scope: user, tags: [a,b], ts: 123 -->`。 */
        fun renderAnchor(id: String?, scope: String, tags: List<String>, ts: String?): String =
            "<!-- id: ${id ?: ""}, scope: $scope, tags: [${tags.joinToString(",")}], ts: ${ts ?: 0} -->"

        fun renderFile(entries: List<MemoryEntryMirror>): String = buildString {
            for (e in entries) {
                if (e.id != null) appendLine(renderAnchor(e.id, e.scope, e.tags, e.ts))
                appendLine(e.content)
                appendLine()
            }
        }

        fun readEntries(file: File): List<MemoryEntryMirror> {
            if (!file.exists()) return emptyList()
            return parseEntries(file.readText())
        }

        /**
         * 解析落盘文本：锚点行开新条目，其余行为正文；无锚点前置内容归 id=null
         * 条目（用户手写容错，不丢不炸）；无 scope 段旧锚点缺省 user。
         */
        fun parseEntries(text: String): List<MemoryEntryMirror> {
            val entries = mutableListOf<MemoryEntryMirror>()
            var id: String? = null
            var scope = "user"
            var tags: Set<String> = emptySet()
            var ts: Long? = null
            val content = StringBuilder()

            val anchorRegex = Regex("^<!-- id: (mem_\\d+)(?:, scope: (\\S+))?, tags: \\[([^\\]]*)\\], ts: (\\d+) -->\$")

            fun flush() {
                val body = content.toString().trim()
                if (id != null || body.isNotEmpty()) {
                    entries.add(
                        MemoryEntryMirror(id = id, scope = scope, tags = tags.toList(), ts = ts?.toString(), content = body)
                    )
                }
                id = null
                scope = "user"
                tags = emptySet()
                ts = null
                content.clear()
            }

            for (line in text.split('\n')) {
                val m = anchorRegex.matchEntire(line.trim())
                if (m != null) {
                    flush()
                    id = m.groupValues[1]
                    scope = m.groupValues[2] ?: "user"
                    val rawTags = m.groupValues[3].trim()
                    tags = if (rawTags.isEmpty()) emptySet() else rawTags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    ts = m.groupValues[4].toLong()
                } else {
                    content.appendLine(line)
                }
            }
            flush()
            return entries
        }

        /** id 单调分配：存量锚点 id 数值 max + 1（mem_001 起三位零填充）。 */
        fun nextId(entries: List<MemoryEntryMirror>): String {
            var maxNum = 0
            for (e in entries) {
                val id = e.id ?: continue
                Regex("^mem_(\\d+)\$").find(id)?.let { maxNum = maxOf(maxNum, it.groupValues[1].toInt()) }
            }
            return "mem_${(maxNum + 1).toString().padStart(3, '0')}"
        }
    }
}
