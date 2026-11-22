package goodhub.core.ai

import java.io.File

/**
 * 跨 App 端侧供给异步任务池（批四：SupplyTaskPool 联合态收编，Dart
 * supply_task_pool.dart 移植——on-device-residency W6-a）。
 *
 * 契约要点：
 * - 状态机：queued → running → pendingDelivery → delivered；终态旁路 =
 *   failedExhausted（毒丸死信）/ expired（超保质期未消化）；
 * - M4 配额：per-caller queued 上限 + 全局上限；计费点 = 执行时（K22 产出才
 *   计），受理入池不计；
 * - M5 身份绑定：status/cancel/交付一律 callerKey 过滤——A 插件不可见 B 的任务；
 * - No Active Polling：零线程零定时器，消费/过期由调用方沿事件触发；
 * - 持久化：dirResolver 非空时 JSONL 整本原子写（写临时文件 + rename），
 *   崩溃恢复 running 视同 queued 重排；null = 内存态（挂账落盘批）。
 */
class SupplyTaskPool(
    /** 账本目录解析（null = 内存态；生产 = filesDir 注入）。 */
    private val dirResolver: (() -> File)? = null,
    /** 当前时间供给（测试向量注入）。 */
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    enum class SupplyTaskStatus { queued, running, pendingDelivery, delivered, failedExhausted, expired }

    /** 单条任务记录（落盘形状，字段即契约）。 */
    data class SupplyTaskEntry(
        val taskId: String,
        val callerKey: String,
        val instruction: String,
        val input: String,
        val createdAtMs: Long,
        val expiryAtMs: Long,
        var status: SupplyTaskStatus = SupplyTaskStatus.queued,
        var result: String? = null,
        var failReason: String? = null,
        var retries: Int = 0,
        var deliveredAtMs: Long? = null,
    ) {
        fun expired(now: Long): Boolean = now >= expiryAtMs

        /** 调用方可见投影（status 拉取面）：input/instruction 不回显（提交方自知）。 */
        fun projection(): Map<String, Any?> = buildMap {
            put("taskId", taskId)
            put("status", status.name)
            result?.let { put("result", it) }
            failReason?.let { put("failReason", it) }
            put("retries", retries)
            put("createdAtMs", createdAtMs)
        }
    }

    private val entries = mutableListOf<SupplyTaskEntry>()

    /** 配额拒绝原因（submit 失败时调用方可见）。 */
    var lastQuotaDenial: String? = null
        private set

    /** M4 配额上限（Dart 口径：per-caller 8 / 全局 64；保质期 24h）。 */
    companion object {
        const val MAX_PER_CALLER = 8
        const val MAX_TOTAL = 64
        const val DEFAULT_EXPIRY_MS: Long = 24 * 60 * 60 * 1000L

        /** 联合态回执（ai-capability-export 收编：与 host__on_device_complete 同源，禁双份 JSON 拼装漂移）。 */
        fun deferredReceipt(entry: SupplyTaskEntry, now: Long): Map<String, Any?> = mapOf(
            "execution_mode" to "deferred",
            "task_id" to entry.taskId,
            "status" to entry.status.name,
            "expiry_ms" to (entry.expiryAtMs - now),
        )
    }

    /** 登记（M4 配额 + M5 身份绑定）；配额拒绝返回 null（lastQuotaDenial 承载文案）。 */
    fun submit(callerKey: String, instruction: String, input: String, expiryMs: Long = DEFAULT_EXPIRY_MS): SupplyTaskEntry? {
        purgeExpired()
        val queuedTotal = entries.count { it.status == SupplyTaskStatus.queued }
        val queuedForCaller = entries.count {
            it.status == SupplyTaskStatus.queued && it.callerKey == callerKey
        }
        lastQuotaDenial = when {
            queuedForCaller >= MAX_PER_CALLER -> "caller queued full ($MAX_PER_CALLER)"
            queuedTotal >= MAX_TOTAL -> "total queued full ($MAX_TOTAL)"
            else -> null
        }
        if (lastQuotaDenial != null) return null
        val now = nowMs()
        val entry = SupplyTaskEntry(
            taskId = "task-${now}-${entries.size + 1}",
            callerKey = callerKey,
            instruction = instruction,
            input = input,
            createdAtMs = now,
            expiryAtMs = now + expiryMs,
        )
        entries.add(entry)
        persist()
        return entry
    }

    /** 认领执行（queued → running；崩溃恢复时 running 视同 queued 重排）。 */
    fun claim(callerKey: String): SupplyTaskEntry? {
        purgeExpired()
        val e = entries.firstOrNull {
            it.callerKey == callerKey && it.status == SupplyTaskStatus.queued
        } ?: return null
        e.status = SupplyTaskStatus.running
        persist()
        return e
    }

    /** 认领最旧 queued（Dart claimNext 镜像：顺风车/黄金窗口排空用，无 caller
     *  过滤——消费执行器以宿主身份消费，交付仍按 entry.callerKey 寻址）。 */
    fun claimNext(): SupplyTaskEntry? {
        purgeExpired()
        val e = entries.firstOrNull {
            it.status == SupplyTaskStatus.queued && !it.expired(nowMs())
        } ?: return null
        e.status = SupplyTaskStatus.running
        persist()
        return e
    }

    /** 回池尾（K11 抢占/执行失败，Dart requeue 镜像）：retries 累计；达到 3 次
     *  上限转 failedExhausted（毒丸防线）。返回 true = 已回池；false = 已转死信
     *  （消费执行器应停止对该任务的重排）。 */
    fun requeue(taskId: String, reason: String): Boolean {
        val e = entries.firstOrNull { it.taskId == taskId } ?: return false
        e.retries += 1
        e.status = SupplyTaskStatus.queued
        if (e.retries >= 3) {
            e.status = SupplyTaskStatus.failedExhausted
            e.failReason = "连续失败/抢占 ${e.retries} 次（毒丸防线）"
            persist()
            return false
        }
        persist()
        return true
    }

    /** 产物交付（running → pendingDelivery → delivered；callerKey 过滤 M5）。 */
    fun markDelivered(callerKey: String, taskId: String, result: String): Boolean {
        val e = entries.firstOrNull {
            it.taskId == taskId && it.callerKey == callerKey && it.status == SupplyTaskStatus.running
        } ?: return false
        e.status = SupplyTaskStatus.pendingDelivery
        e.result = result
        e.status = SupplyTaskStatus.delivered
        e.deliveredAtMs = nowMs()
        persist()
        return true
    }

    /** 执行失败记账：毒丸计数累计（M6：抢占/失败回池累计——重试策略归调用方）。 */
    fun noteFailure(callerKey: String, taskId: String, reason: String): Boolean {
        val e = entries.firstOrNull {
            it.taskId == taskId && it.callerKey == callerKey &&
                (it.status == SupplyTaskStatus.running || it.status == SupplyTaskStatus.queued)
        } ?: return false
        e.retries += 1
        e.failReason = reason
        if (e.status == SupplyTaskStatus.running) {
            e.status = SupplyTaskStatus.queued // 失败回池（毒丸重试策略归调用方）
        }
        persist()
        return true
    }

    /** 撤销（callerKey 过滤 M5：仅本 caller 的 queued 可撤）。 */
    fun cancel(callerKey: String, taskId: String): Boolean {
        val e = entries.firstOrNull {
            it.taskId == taskId && it.callerKey == callerKey && it.status == SupplyTaskStatus.queued
        } ?: return false
        e.status = SupplyTaskStatus.expired
        persist()
        return true
    }

    /** 调用方可见状态拉取（M5 身份绑定过滤）。 */
    fun statusOf(callerKey: String): List<SupplyTaskEntry> {
        purgeExpired()
        return entries.filter { it.callerKey == callerKey }
    }

    /** 过期清账（queued/running 过保质期 → expired；调用方沿事件触发）。 */
    fun purgeExpired() {
        val now = nowMs()
        var dirty = false
        for (e in entries) {
            if (e.status in listOf(SupplyTaskStatus.queued, SupplyTaskStatus.running) && e.expired(now)) {
                e.status = SupplyTaskStatus.expired
                dirty = true
            }
        }
        if (dirty) persist()
    }

    /** JSONL 整本原子写（dirResolver 注入；null = 内存态挂账）。 */
    private fun persist() {
        val resolver = dirResolver ?: return
        val dir = runCatching { resolver() }.getOrNull() ?: return
        val body = entries.joinToString("\n") { e ->
            e.let { jsonOf(it) }
        }
        runCatching {
            val tmp = File(dir.parentFile, dir.name + ".tmp")
            tmp.writeText("$body\n")
            tmp.renameTo(File(dir, "supply_tasks.jsonl"))
        }
    }

    private fun jsonOf(e: SupplyTaskEntry): String {
        fun esc(s: String?) = s?.let { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" } ?: "null"
        return buildString {
            append("{\"taskId\":").append(esc(e.taskId))
            append(",\"callerKey\":").append(esc(e.callerKey))
            append(",\"instruction\":").append(esc(e.instruction))
            append(",\"input\":").append(esc(e.input))
            append(",\"createdAtMs\":").append(e.createdAtMs)
            append(",\"expiryAtMs\":").append(e.expiryAtMs)
            append(",\"status\":\"").append(e.status.name).append("\"")
            append(",\"result\":").append(esc(e.result))
            append(",\"failReason\":").append(esc(e.failReason))
            append(",\"retries\":").append(e.retries)
            append(",\"deliveredAtMs\":").append(e.deliveredAtMs ?: "null")
            append("}")
        }
    }
}
