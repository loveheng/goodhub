package com.zzh.goodhub.mcpbridge

import com.google.gson.Gson
import java.io.File

/**
 * 任务账本持久化（保真B｜1c 账本件）：JSONL 追加写，一行一Entry。
 *
 * 语义源 lib/ task_ledger（按来源服务分组 + 今日计数）；数据源 = 工具执行台账——
 * serverId 归因经 parsePrefixedToolName（server 前缀工具），宿主本地工具归 "host"。
 */
class TaskLedgerStore(private val file: File) {

    data class Entry(
        val atMs: Long,
        val serverId: String,
        val serverName: String?,
        val action: String,
        val itemId: String,
        val ok: Boolean,
        val reason: String?,
    )

    private val gson = Gson()

    /** 追加一行（原子性靠单行写 + 追加语义；损坏行由 load 跳过留痕）。 */
    fun append(entry: Entry) {
        file.parentFile?.mkdirs()
        file.appendText(gson.toJson(entry) + "\n")
    }

    /** 全量读取（倒序由适配器/段面裁决；损坏行跳过留痕）。 */
    fun load(): List<Entry> {
        if (!file.exists()) return emptyList()
        val out = mutableListOf<Entry>()
        file.readLines().forEach { line ->
            if (line.isBlank()) return@forEach
            runCatching {
                out.add(gson.fromJson(line, Entry::class.java))
            }.onFailure {
                System.err.println("[DEGRADE] task-ledger: 行解析失败: ${line.take(60)}")
            }
        }
        return out
    }

    /** 清空（清账本 = 删文件；今日过滤归段面）。 */
    fun clear() {
        file.delete()
    }
}
