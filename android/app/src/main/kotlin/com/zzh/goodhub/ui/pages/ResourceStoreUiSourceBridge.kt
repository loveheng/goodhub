package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.ResourceStoreBridge
import com.zzh.goodhub.ui.sections.ResourceEntryUi
import com.zzh.goodhub.ui.sections.ResourceStoreUiSource
import goodhub.core.ref.ResourceStoreException
import java.io.File

/**
 * 资源中心真数据源适配器（保真B｜1b）：ResourceStoreBridge → ResourceStoreUiSource。
 *
 * - 导出副本（RC6）：统一落 [cacheDir]/exports/，命名 `resource-export-<id>-<name>`
 *   ——reconcileOrphans 按前缀对账，id 不在册即孤儿清除；
 * - section 传空 cachePath（占位）时回退自有 exports 目录。
 */
class ResourceStoreUiSourceBridge(
    private val bridge: ResourceStoreBridge,
    val cacheDir: File,
) : ResourceStoreUiSource {

    override suspend fun load() {
        bridge.load()
    }

    override suspend fun import(path: String): Pair<ResourceEntryUi, Boolean> {
        val (m, reused) = bridge.import(path)
        return ResourceEntryUi(m.id, m.name, m.sizeBytes, m.headPreview) to reused
    }

    override suspend fun rename(id: String, newName: String) {
        bridge.rename(id, newName)
    }

    override suspend fun delete(id: String) {
        bridge.delete(id)
    }

    override suspend fun prepareExternalOpen(id: String, cachePath: String): String {
        val entry = bridge.byId(id) ?: throw ResourceStoreException(
            "not_found", "资源不存在或已删除: $id",
        )
        val dir = if (cachePath.isBlank()) File(cacheDir, "exports") else File(cachePath)
        val target = File(dir, exportName(entry.id, entry.name))
        bridge.exportTo(id, target)
        return target.absolutePath
    }

    override suspend fun reconcileOrphans(cachePath: String): Int {
        val dir = if (cachePath.isBlank()) File(cacheDir, "exports") else File(cachePath)
        if (!dir.exists()) return 0
        val inStore = bridge.all.map { it.id }.toSet()
        var removed = 0
        dir.listFiles { f -> f.name.startsWith(EXPORT_PREFIX) }?.forEach { f ->
            val orphan = exportNameId(f.name)?.let { it !in inStore } ?: true
            if (orphan && f.delete()) removed++
        }
        return removed
    }

    override val entries: List<ResourceEntryUi>
        get() = bridge.all.map { ResourceEntryUi(it.id, it.name, it.sizeBytes, it.headPreview) }

    companion object {
        const val EXPORT_PREFIX = "resource-export-"

        fun exportName(id: String, name: String) = "$EXPORT_PREFIX$id-${name.sanitizeName()}"

        /** 导出文件名回解 id（孤儿对账判据；不可解析 = 孤儿）。 */
        fun exportNameId(fileName: String): String? {
            if (!fileName.startsWith(EXPORT_PREFIX)) return null
            val rest = fileName.removePrefix(EXPORT_PREFIX)
            val idx = rest.indexOf('-')
            return if (idx <= 0) null else rest.substring(0, idx)
        }

        private fun String.sanitizeName(): String =
            replace(Regex("[\\\\/:*?\"<>|\\s]"), "_").take(80)
    }
}
