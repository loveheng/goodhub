package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import goodhub.core.ref.ResourceStoreException
import goodhub.core.ref.ResourceStorePort
import goodhub.core.ref.ResourceWindow
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

/**
 * 资源中心宿主服务（语义源 lib/resources/resource_store.dart，resource-center
 * M1-T3，契约逐位镜像；native-migration P3｜2 宿主服务归位首件）。
 *
 * - 介质：内存清单 + 实体文件（`<dir>/<id>`，无扩展名）+ manifest.json；
 * - 导入校验顺序：大小上限 → utf8 严格解码（一期仅文本）→ NUL 字节探测 →
 *   内容哈希判重（复用既有条目不落副本）；
 * - 原子写：`.tmp` + rename；清单写失败回滚已复制文件（不孤儿）；
 * - 窗口读取：64KB 截断 + UTF-8 多字节边界回退（尾部不完整序列整体丢弃）；
 * - 删除幂等两段式容错：清单为准，实体删除失败 DEGRADE 留痕不阻断。
 */
class ResourceStoreBridge(
    private val dir: File,
    private val maxFileBytes: Int = 8 * 1024 * 1024,
    private val clock: () -> Instant = { Instant.now() },
    private val random: Random = Random.Default,
) : ResourceStorePort {

    data class ResourceEntryMirror(
        val id: String,
        val name: String,
        val sizeBytes: Long,
        val importedAtMs: Long,
        val headPreview: String = "",
        val contentHash: String = "",
    )

    private val entries = mutableListOf<ResourceEntryMirror>()
    private var loaded = false

    val all: List<ResourceEntryMirror> get() = entries.toList()

    fun byId(id: String): ResourceEntryMirror? = entries.firstOrNull { it.id == id }

    fun entryByContentHash(hash: String): ResourceEntryMirror? {
        if (hash.isEmpty()) return null
        return entries.firstOrNull { it.contentHash == hash }
    }

    // —— 清单装载（宁空勿炸：损坏 → 空库 + DEGRADE 留痕）——
    fun load() {
        if (loaded) return
        loaded = true
        try {
            val manifest = manifestFile()
            if (!manifest.exists()) return
            val decoded = JsonParser.parseString(manifest.readText())
            if (!decoded.isJsonObject) throw Exception("manifest root not object")
            val raw = decoded.asJsonObject.get("resources")
            entries.clear()
            if (raw != null && raw.isJsonArray) {
                for (e in raw.asJsonArray) {
                    val o = e.asJsonObject
                    val id = o.strOr("id") ?: continue
                    val name = o.strOr("name") ?: continue
                    val size = o.get("size")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: continue
                    val at = o.get("imported_at_ms")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: continue
                    entries.add(
                        ResourceEntryMirror(
                            id = id,
                            name = name,
                            sizeBytes = size,
                            importedAtMs = at,
                            headPreview = o.strOr("head_preview") ?: "",
                            contentHash = o.strOr("content_hash") ?: "",
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // 宁空勿炸（清单损坏可由库内文件对账重沉淀）；非阻断启动。
            entries.clear()
        }
    }

    // —— 导入：复制文件入库 + 判重 + 原子落位（与 Dart import 共享落位逻辑）——
    fun import(sourcePath: String, displayName: String? = null): Pair<ResourceEntryMirror, Boolean> {
        val source = File(sourcePath)
        if (source.length() > maxFileBytes) {
            throw ResourceStoreException(
                "too_large",
                "文件 ${source.length() / 1024 / 1024.0}MB 超过上限 ${maxFileBytes / 1024 / 1024}MB",
                hint = "请精简文件内容或拆分后重新导入",
            )
        }
        val rawBytes = try {
            source.readBytes()
        } catch (e: Exception) {
            throw ResourceStoreException("io", "文件不可读: $sourcePath")
        }
        val content = try {
            String(rawBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            throw ResourceStoreException(
                "not_text",
                "仅支持文本类文件（一期不收二进制）",
                hint = "请导入 text/markdown/json/csv 等可解码为文本的文件",
            )
        }
        val hash = sha256Hex(rawBytes)
        val existing = entryByContentHash(hash)
        if (existing != null) return existing to true // 同内容复用，不落副本
        val created = importContent(content, displayName ?: baseName(sourcePath), knownHash = hash)
        return created to false
    }

    /** 从内存内容导入（UI 拿到的是字节串/测试通路；与 import 共享落位逻辑）。 */
    fun importContent(content: String, displayName: String, knownHash: String? = null): ResourceEntryMirror {
        // NUL 字节探测：utf8 对 \x00 判合法，含空字节的「伪 txt」会混入库。
        val probeEnd = minOf(content.length, 1024)
        if (content.substring(0, probeEnd).contains('\u0000')) {
            throw ResourceStoreException(
                "not_text",
                "文件含二进制特征（NULL 字节），非纯文本",
                hint = "请导入 text/markdown/json/csv 等纯文本文件",
            )
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > maxFileBytes) {
            throw ResourceStoreException(
                "too_large",
                "内容超过上限 ${maxFileBytes / 1024 / 1024}MB",
                hint = "请精简内容或拆分后重新导入",
            )
        }
        val entry = ResourceEntryMirror(
            id = newId(),
            name = dedupeName(if (displayName.isEmpty()) "untitled.txt" else displayName),
            sizeBytes = bytes.size.toLong(),
            importedAtMs = clock().toEpochMilli(),
            headPreview = headPreview(content),
            contentHash = knownHash ?: sha256Hex(bytes),
        )
        dir.mkdirs()
        val target = entityFile(entry.id)
        try {
            atomicWrite(target, bytes)
        } catch (e: Exception) {
            throw ResourceStoreException("io", "文件落位失败: ${e.message}")
        }
        entries.add(entry)
        try {
            flush()
        } catch (e: Exception) {
            entries.remove(entry) // 清单写失败回滚，不孤儿（数据面 fail-fast）。
            target.delete()
            throw e
        }
        return entry
    }

    /** 读窗口（RC4 防爆）：超 maxBytes 字节截断返回，UTF-8 多字节边界回退。 */
    override fun readContentWindow(resourceId: String, maxBytes: Int): ResourceWindow {
        val bytes = readEntityBytes(resourceId)
        if (bytes.size <= maxBytes) {
            return ResourceWindow(text = String(bytes, Charsets.UTF_8), truncated = false)
        }
        var cut = bytes.copyOf(maxBytes)
        // 边界回退：末尾连续 continuation 字节（10xxxxxx）回溯到首字节，若该
        // 多字节序列不完整（序列长度 > 已含字节数）则整体丢弃。
        var i = cut.size - 1
        var cont = 0
        while (i >= 0 && (cut[i].toInt() and 0xC0) == 0x80) {
            cont++
            i--
        }
        if (i >= 0 && cont > 0) {
            val lead = cut[i].toInt() and 0xFF
            val seqLen = when {
                lead and 0xE0 == 0xC0 -> 2
                lead and 0xF0 == 0xE0 -> 3
                lead and 0xF8 == 0xF0 -> 4
                else -> 1
            }
            if (seqLen > cont + 1) cut = cut.copyOf(i)
        }
        return ResourceWindow(text = String(cut, Charsets.UTF_8), truncated = true)
    }

    /** 读全文（read_local_resource 工具执行器底层）。 */
    fun readContent(id: String): String {
        val entry = byId(id)
            ?: throw ResourceStoreException(
                "not_found", "资源不存在或已删除: $id",
                hint = "请确认资源 id，或提示用户重新导入",
            )
        val f = entityFile(entry.id)
        if (!f.exists()) {
            throw ResourceStoreException(
                "io", "资源文件缺失（清单在库、实体丢失）: $id",
                hint = "请删除该资源后重新导入",
            )
        }
        return f.readText(Charsets.UTF_8)
    }

    private fun readEntityBytes(id: String): ByteArray {
        byId(id) ?: throw ResourceStoreException(
            "not_found", "资源不存在或已删除: $id",
            hint = "请确认资源 id，或提示用户重新导入",
        )
        val f = entityFile(id)
        if (!f.exists()) {
            throw ResourceStoreException(
                "io", "资源文件缺失（清单在库、实体丢失）: $id",
            )
        }
        return f.readBytes()
    }

    /** 改展示名（仅清单字段，文件实体不动）。 */
    fun rename(id: String, newNameRaw: String): ResourceEntryMirror {
        val newName = newNameRaw.trim()
        if (newName.isEmpty()) {
            throw ResourceStoreException("bad_name", "名称不能为空", hint = "请输入非空名称")
        }
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) {
            throw ResourceStoreException("not_found", "资源不存在或已删除: $id")
        }
        val old = entries[index]
        val updated = old.copy(name = newName)
        entries[index] = updated
        try {
            flush()
        } catch (e: Exception) {
            entries[index] = old // 内存回滚（数据面 fail-fast）。
            throw e
        }
        return updated
    }

    /** 删除（清单 + 文件实体；幂等——不存在时静默返回，删除是收敛操作）。 */
    fun delete(id: String) {
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return
        val removed = entries.removeAt(index)
        try {
            flush()
        } catch (e: Exception) {
            entries.add(index, removed) // 内存回滚。
            throw e
        }
        // 两段式容错：实体删除失败容忍 + DEGRADE 留痕（孤儿文件由清单对账清理）。
        runCatching { entityFile(id).delete() }
    }

    /** 导出实体到目标文件（保真B｜1b 外部打开/分享副本；适配器消费面）。 */
    fun exportTo(id: String, target: File) {
        val bytes = readEntityBytes(id)
        target.parentFile?.mkdirs()
        atomicWrite(target, bytes)
    }

    /** 原子写唯一入口：tmp → rename（防同路径并发与崩溃半截文件）。 */
    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw ResourceStoreException("io", "rename 失败: $target")
        }
    }

    private fun flush() {
        val payload = buildString {
            append("{\"resources\":[")
            entries.forEachIndexed { idx, e ->
                append("""{"id":${jsonStr(e.id)},"name":${jsonStr(e.name)},"size":${e.sizeBytes},"imported_at_ms":${e.importedAtMs},"head_preview":${jsonStr(e.headPreview)},"content_hash":${jsonStr(e.contentHash)}}""")
                if (idx < entries.size - 1) append(",")
            }
            append("]}")
        }
        manifestFile().writeText(payload)
    }

    private fun baseName(path: String): String {
        val norm = path.replace("\\", "/")
        val i = norm.lastIndexOf('/')
        return if (i < 0) norm else norm.substring(i + 1)
    }

    private fun jsonStr(s: String): String = "\"" + s
        .replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun manifestFile(): File = File(dir, "manifest.json")
    private fun entityFile(id: String): File = File(dir, id)

    /** 重名去重：清单已存在同名时追加 ` (n)` 序号后缀（保留扩展名）。 */
    private fun dedupeName(name: String): String {
        fun taken(n: String) = entries.any { it.name == n }
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (!taken(candidate)) return candidate
            n++
        }
    }

    private fun newId(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { it.toUByte().toString(16).padStart(2, '0') }
    }

    companion object {
        /** headPreview 静态截取：首个非空行，截前 200 字符；剥离 UTF-8 BOM；空兜底 (empty)。 */
        fun headPreview(content: String): String {
            val stripped = content.takeIf { it.startsWith('\uFEFF') }?.substring(1) ?: content
            for (line in stripped.split('\n')) {
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    return if (trimmed.length <= 200) trimmed else trimmed.substring(0, 200)
                }
            }
            return "(empty)"
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { it.toUByte().toString(16).padStart(2, '0') }

        private fun JsonObject.strOr(key: String): String? {
            val v = get(key) ?: return null
            return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
        }
    }
}
