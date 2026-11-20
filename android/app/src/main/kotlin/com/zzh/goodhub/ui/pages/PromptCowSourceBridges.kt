package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.CowOverridesStore
import com.zzh.goodhub.mcpbridge.UserPromptsStore
import com.zzh.goodhub.ui.sections.CowOverridesUiSource
import com.zzh.goodhub.ui.sections.UserPromptUi
import com.zzh.goodhub.ui.sections.UserPromptsUiSource

/** 全局 Prompt 真数据源适配器（保真B｜1c 设置段件；清洗计数=边界清洗动作数）。 */
class UserPromptsUiSourceBridge(private val store: UserPromptsStore) : UserPromptsUiSource {

    override suspend fun load(): List<UserPromptUi> =
        store.load().map {
            UserPromptUi(
                name = it.name,
                description = it.description,
                content = it.content,
                updatedAt = it.updatedAt,
            )
        }

    override suspend fun save(name: String, content: String, description: String?): Int {
        // 边界清洗（对位 sanitizeSkillText）：剥围栏 + 去首尾空白；计数=清洗动作数。
        var cleaned = content
        var count = 0
        val fenced = Regex("^```[a-zA-Z]*\\s*\\n?|\\n?```\\s*$")
        if (fenced.containsMatchIn(cleaned.trim())) {
            cleaned = cleaned.replace(fenced, "")
            count++
        }
        if (cleaned != cleaned.trim()) {
            cleaned = cleaned.trim()
            count++
        }
        val descriptionCleaned = description?.takeIf { it.isNotBlank() }
        store.save(
            UserPromptsStore.Prompt(
                name = name.trim(),
                description = descriptionCleaned ?: "",
                content = cleaned,
                updatedAt = "",
            ),
        )
        return count
    }

    override suspend fun delete(name: String) {
        store.delete(name)
    }

    override val corruptBackupPath: String? get() = store.corruptBackupPath
}

/** Skill 覆写真数据源适配器（保真B｜1c 设置段件；纯映射）。 */
class CowOverridesUiSourceBridge(private val store: CowOverridesStore) : CowOverridesUiSource {

    override suspend fun overrideNames(): List<String> = store.names()

    override suspend fun overriddenAt(name: String): String? = store.overriddenAt(name)

    override suspend fun overrideOf(name: String): String? = store.overrideOf(name)

    override suspend fun setOverride(name: String, content: String) {
        store.setOverride(name, content)
    }

    override suspend fun reset(name: String) {
        store.reset(name)
    }

    override val corruptBackupPath: String? get() = store.corruptBackupPath
}
