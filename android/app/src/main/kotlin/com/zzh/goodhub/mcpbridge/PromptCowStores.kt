package com.zzh.goodhub.mcpbridge

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * 用户全局 Prompt 库（保真B｜1c 设置段件；语义源 lib user_prompts store）：
 * JSON 单文件，按 name upsert；损坏隔离备份（§8.2.3 不静默按空库）。
 * 生效链（buildBaseSkillRegistry 注册闸）随编排批接线——本件为真数据管理面。
 */
class UserPromptsStore(private val file: File) {

    data class Prompt(
        val name: String,
        val description: String,
        val content: String,
        val updatedAt: String,
    )

    private val gson = Gson()
    private var corruptBackup: String? = null

    val corruptBackupPath: String? get() = corruptBackup

    private fun readMap(): MutableMap<String, Prompt> {
        if (!file.exists()) return mutableMapOf()
        return try {
            val type = object : TypeToken<Map<String, Prompt>>() {}.type
            gson.fromJson<Map<String, Prompt>>(file.readText(), type)?.toMutableMap() ?: mutableMapOf()
        } catch (e: Exception) {
            // 损坏隔离备份（不静默按空库）：原文件改名留证，库回空。
            val backup = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
            runCatching { file.renameTo(backup) }
            corruptBackup = backup.absolutePath
            mutableMapOf()
        }
    }

    fun load(): List<Prompt> = readMap().values.sortedBy { it.name }

    /** upsert（同名覆盖）；updatedAt 由存储面统一盖章。 */
    fun save(prompt: Prompt): Prompt {
        val map = readMap()
        val stamped = prompt.copy(updatedAt = java.time.Instant.now().toString())
        map[stamped.name] = stamped
        persist(map)
        return stamped
    }

    fun delete(name: String) {
        val map = readMap()
        map.remove(name)
        persist(map)
    }

    private fun persist(map: Map<String, Prompt>) {
        file.parentFile?.mkdirs()
        atomicWrite(file, gson.toJson(map))
    }

    private fun atomicWrite(target: File, payload: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(target)) {
            target.writeText(payload)
            tmp.delete()
        }
    }
}

/**
 * Skill 模板本地覆写库（保真B｜1c 设置段件；对位 cow_overrides 存储）：
 * name → {content, overriddenAtMs}；损坏隔离备份同口径。
 */
class CowOverridesStore(private val file: File) {

    data class Override(val content: String, val overriddenAtMs: Long)

    private val gson = Gson()
    private var corruptBackup: String? = null

    val corruptBackupPath: String? get() = corruptBackup

    private fun readMap(): MutableMap<String, Override> {
        if (!file.exists()) return mutableMapOf()
        return try {
            val type = object : TypeToken<Map<String, Override>>() {}.type
            gson.fromJson<Map<String, Override>>(file.readText(), type)?.toMutableMap() ?: mutableMapOf()
        } catch (e: Exception) {
            val backup = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
            runCatching { file.renameTo(backup) }
            corruptBackup = backup.absolutePath
            mutableMapOf()
        }
    }

    fun names(): List<String> = readMap().keys.sorted()

    fun overriddenAt(name: String): String? =
        java.time.Instant.ofEpochMilli(readMap()[name]?.overriddenAtMs ?: return null).toString()

    fun overrideOf(name: String): String? = readMap()[name]?.content

    fun setOverride(name: String, content: String) {
        val map = readMap()
        map[name] = Override(content = content, overriddenAtMs = System.currentTimeMillis())
        persist(map)
    }

    fun reset(name: String) {
        val map = readMap()
        map.remove(name)
        persist(map)
    }

    private fun persist(map: Map<String, Override>) {
        file.parentFile?.mkdirs()
        atomicWrite(file, gson.toJson(map))
    }

    private fun atomicWrite(target: File, payload: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(target)) {
            target.writeText(payload)
            tmp.delete()
        }
    }
}
