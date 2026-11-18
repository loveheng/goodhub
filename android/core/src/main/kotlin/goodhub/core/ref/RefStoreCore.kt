package goodhub.core.ref

import java.time.Duration
import java.time.Instant
import kotlin.random.Random

/**
 * $ref 暂存池内核（语义源 lib/coordinator/ref_store.dart，M2.5-T3，契约逐位
 * 镜像；native-migration P2｜3c 依赖面首件）。
 *
 * - 介质（三轮评审裁撤 SQLite）：内存 Map + >1MB 大 Payload 落 cacheDir 临时
 *   文件（写失败 fail-fast 上抛，禁静默降级——池写失败 = 工具输出丢失）；落盘
 *   执行面经 [SpillStorage] 端口注入（:app 桥承载原子写与文件删除）；
 * - 作用域：`$ref:<server>:<id>` 与单次 Agent Session 绑定，Session 结束即焚
 *   （expireAll）；全局兜底 TTL 30 分钟（gc 运行期联动删 tmp 文件）；
 * - 句柄携带来源 Server 绑定（跨源校验与注水拦截）；C-2：查无此 ref → read
 *   返回 null，调用方立即 isError 回填，禁挂起等待。
 */

/** 单条引用元数据 + 载荷（≤inlineMaxBytes 内存驻留，超限落盘；二者互斥恰一）。 */
data class RefEntry(
    val serverId: String,
    val id: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    /** 载荷字节数（utf8 口径）。 */
    val sizeBytes: Int,
    /** 展示摘要（标题+前 N 行截断）——注水 L2 联合授权卡消费，禁盲签（§9）。 */
    val preview: String,
    val inlinePayload: String? = null,
    val filePath: String? = null,
    /** 载荷来自 resources/read 时记录其 `goodshare://items/{uuid}`（正交合流）。 */
    val resourceUri: String? = null,
)

/** 句柄格式：`$ref:<serverId>:<id>`（id 由本池生成，不含冒号——多段即非法）。 */
fun refHandle(serverId: String, id: String): String = "\$ref:$serverId:$id"

/** 句柄解析：非法返回 null（调用方按「查无此 ref」处理——C-2 禁挂起等待）。 */
fun parseRefHandle(handle: String): Pair<String, String>? {
    if (!handle.startsWith("\$ref:")) return null
    val parts = handle.substring(5).split(":")
    if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null
    return parts[0] to parts[1]
}

/** 生成预览摘要：首行当标题 + 前 maxLines 行、总长 maxChars 封顶。 */
fun refPreview(payload: String, maxLines: Int = 5, maxChars: Int = 300): String {
    val lines = payload.split('\n').filter { it.isNotBlank() }
    if (lines.isEmpty()) return "（空载荷）"
    val taken = lines.take(maxLines).joinToString("\n")
    return if (taken.length <= maxChars) taken else taken.substring(0, maxChars) + "…"
}

/** 落盘执行面端口（:app 桥承载：原子写 tmp→rename + 文件删除；失败抛/删失败静默留痕由实现定）。 */
interface SpillStorage {
    /** 原子写（对位 KeyedWriteQueue.enqueueAtomicWrite：失败 fail-fast 上抛）。 */
    fun atomicWrite(path: String, bytes: ByteArray)

    /** 读回文件全文（utf8）。 */
    fun readText(path: String): String

    /** 文件存在性。 */
    fun exists(path: String): Boolean

    /** 删除文件（幂等；单文件失败不阻断清池——DEGRADE 留痕在实现层）。 */
    fun delete(path: String)
}

class RefStoreCore(
    private val storage: SpillStorage,
    /** 落盘目录路径（App 沙盒临时目录）——spill 文件名与启动清扫扫描域锚点。 */
    private val cacheDir: String,
    private val ttl: Duration = Duration.ofMinutes(30),
    private val inlineMaxBytes: Int = 1 shl 20,
    private val clock: () -> Instant = { Instant.now() },
    private val random: Random = Random.Default,
) {
    private val entries = linkedMapOf<String, RefEntry>()

    val length: Int get() = entries.size
    fun list(): List<RefEntry> = entries.values.toList()

    /**
     * 存入载荷，返回 `$ref` 句柄。utf8 字节 >inlineMaxBytes 落盘（fail-fast，
     * 写失败上抛）——字节口径必须真 utf8（UTF-16 单元数低估 3 倍会让大载荷
     * 滞留内存，违背内存压力控制意图）。
     */
    fun put(
        serverId: String,
        payload: String,
        expiresAt: Instant? = null,
        resourceUri: String? = null,
    ): String {
        require(serverId.isNotEmpty()) { "serverId 不能为空" }
        val id = newId()
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val entry = if (bytes.size > inlineMaxBytes) {
            spillToDisk(serverId, id, bytes, expiresAt, resourceUri)
        } else {
            RefEntry(
                serverId = serverId,
                id = id,
                createdAt = clock(),
                expiresAt = expiresAt ?: clock().plus(ttl),
                sizeBytes = bytes.size,
                preview = refPreview(payload),
                inlinePayload = payload,
                resourceUri = resourceUri,
            )
        }
        entries[id] = entry
        return entry.handle()
    }

    /** 读载荷（内存或回读文件）；句柄非法/查无/已过期 → null（C-2 语义，不抛）。 */
    fun read(handle: String): String? {
        val parsed = parseRefHandle(handle) ?: return null
        val entry = entries[parsed.second] ?: return null
        if (entry.serverId != parsed.first) return null
        if (isExpired(entry)) {
            gc()
            return null
        }
        val path = entry.filePath ?: return entry.inlinePayload
        if (!storage.exists(path)) {
            // (风险) 文件在 TTL 内丢失（用户清缓存/外部清理）——按查无处理回
            // null，走 isError 回填轨。G2 清零转办（2026-11-19）。
            // null，走 C-2 isError 回填轨；高频复现再评估重建通道。
            entries.remove(parsed.second)
            return null
        }
        return storage.readText(path)
    }

    /** Session 结束即焚：全清内存 + 本池落盘文件（幂等）。 */
    fun expireAll() {
        val ids = entries.keys.toList()
        entries.clear()
        for (id in ids) deleteFileOf(id)
    }

    /** 运行期 TTL GC：过期条目内存删 + tmp 文件同删（C-3 联动口径）。 */
    fun gc() {
        val expired = entries.values.filter { isExpired(it) }.map { it.id }
        for (id in expired) {
            entries.remove(id)
            deleteFileOf(id)
        }
    }

    private fun isExpired(e: RefEntry): Boolean = clock().isAfter(e.expiresAt)

    private fun spillToDisk(
        serverId: String,
        id: String,
        bytes: ByteArray,
        expiresAt: Instant?,
        resourceUri: String?,
    ): RefEntry {
        val path = "$cacheDir/ref_$id.tmp"
        // §3.2：原子写（队列内 tmp→flush→rename）防同 id spill/delete 竞争与
        // 崩溃中途写留半截文件（孤儿由 TTL/启动清扫兜底）。
        storage.atomicWrite(path, bytes)
        return RefEntry(
            serverId = serverId,
            id = id,
            createdAt = clock(),
            expiresAt = expiresAt ?: clock().plus(ttl),
            sizeBytes = bytes.size,
            preview = refPreview(bytes.toString(Charsets.UTF_8)),
            filePath = path,
            resourceUri = resourceUri,
        )
    }

    private fun deleteFileOf(id: String) {
        runCatching { storage.delete("$cacheDir/ref_$id.tmp") }
            // DEGRADE: 单文件删除失败不阻断清池（下次启动清扫兜底），留痕在实现层。
    }

    private fun newId(): String = buildString {
        repeat(16) { append(random.nextInt(16).toString(16)) }
    }
}

private fun RefEntry.handle(): String = refHandle(serverId, id)
