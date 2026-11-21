package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.cards.ServerToolsEntry
import com.zzh.goodhub.ui.cards.ServerToolsUiSource

/**
 * 本地插件卡工具区数据源桥（实现 `ui.cards.ServerToolsUiSource` 注入位；
 * 节点卡 tools 源注入批）。
 *
 * 消费形态 = 常驻池快照读（接线③形态裁决：消费点统一快照合并，弃 per-Run
 * assemble 旧形态）——`tools/list` 在挂载链已完成，此处读 faces 缓存不做活
 * binder 拉取（UI 调度线程安全；热刷新经 changesTick 触发重读换代快照）。
 * 三态映射语义源 Dart McpCatalogTool.fromSchema：declared = `_meta.goodhub.
 * visibility` 显式字符串（face 层 visibilityDeclared 透传），shared = shared 值。
 */
class PluginToolsUiSourceBridge(
    private val runtime: LocalPluginRuntime,
) : ServerToolsUiSource {

    override suspend fun loadServerTools(svcId: String): List<ServerToolsEntry> {
        val face = runtime.snapshot().faces[svcId] ?: return emptyList()
        return face.cachedSchemas.map { s ->
            ServerToolsEntry(
                name = s.name,
                description = s.description,
                declared = s.visibilityDeclared,
                shared = s.visibility == "shared",
            )
        }
    }
}
