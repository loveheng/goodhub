package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.TaskLedgerStore
import com.zzh.goodhub.ui.sections.TaskLedgerUiSource
import com.zzh.goodhub.ui.sections.TaskLedgerEntryUi

/**
 * 任务账本真数据源适配器（保真B｜1c 账本件）：TaskLedgerStore → TaskLedgerUiSource。
 * 纯映射零逻辑（最新在上；今日过滤/分组归段面）。
 */
class TaskLedgerUiSourceBridge(private val store: TaskLedgerStore) : TaskLedgerUiSource {

    private var cached: List<TaskLedgerEntryUi> = emptyList()

    override suspend fun load() {
        cached = store.load()
            .sortedByDescending { it.atMs }
            .map {
                TaskLedgerEntryUi(
                    atMs = it.atMs,
                    serverId = it.serverId,
                    serverName = it.serverName,
                    action = it.action,
                    itemId = it.itemId,
                    ok = it.ok,
                    reason = it.reason,
                )
            }
    }

    override suspend fun clear() {
        store.clear()
        cached = emptyList()
    }

    override val recentEntries: List<TaskLedgerEntryUi>
        get() = cached
}
