package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.MemoryStoreBridge

/**
 * 记忆板真数据源适配器（保真B｜1）：MemoryStoreBridge → MemoryStoreUiSource。
 * 纯映射零逻辑（更新/删除/粉碎/导出/审计直通桥面；解析面归桥）。
 */
class MemoryStoreUiSourceBridge(private val bridge: MemoryStoreBridge) : MemoryStoreUiSource {

    override suspend fun listMemories(): List<MemoryEntryUi> =
        bridge.listMemories().map {
            MemoryEntryUi(
                id = it.id,
                content = it.content,
                scope = it.scope,
                tags = it.tags,
                ts = it.ts?.toLongOrNull(),
            )
        }

    override suspend fun listLessons(): List<MemoryEntryUi> =
        bridge.listLessons().map {
            MemoryEntryUi(
                id = it.id,
                content = it.content,
                scope = it.scope,
                tags = it.tags,
                ts = it.ts?.toLongOrNull(),
            )
        }

    override suspend fun listOpsLog(): List<OpsLogLineUi> =
        bridge.listOps().map {
            OpsLogLineUi(
                ok = it.ok,
                tool = it.tool,
                server = it.server,
                durationMs = null,
                ts = it.ts,
                error = it.error,
            )
        }

    override suspend fun updateEntry(id: String, text: String, lessons: Boolean): Boolean =
        bridge.updateEntry(id, text, lessons)

    override suspend fun deleteEntry(id: String, lessons: Boolean): Boolean =
        bridge.deleteEntry(id, lessons)

    override suspend fun exportAll(): String = bridge.exportAll()

    override suspend fun purgeUserScope(): Int = bridge.purgeUserScope()
}
