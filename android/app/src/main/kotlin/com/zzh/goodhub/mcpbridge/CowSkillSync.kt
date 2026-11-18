package com.zzh.goodhub.mcpbridge

/**
 * CoW 模板 → Skill 注入编排（语义源 lib/coordinator/cow_skill_sync.dart，逐
 * server 同步 + 重名跳过通告，契约逐位镜像；native-migration §4.2 合流三步之
 * 「重渗透 3 件归位」——CowSyncService 文件执行面留 :app 桥）。
 *
 * 语义（prompt-mgmt §3.3 / T6）：逐 server 拉 prompts/list（仅 hasPrompts 的
 * server），按 `cow/<promptName>` 命名注册为 Skill；**撞名跳过并通告**（不覆盖
 * 既有）；同步失败按 Polyfill 降级（无模板注入），**不阻断装配**。
 */

/** CoW 同步条目镜像（CowSyncService.toSkill 对位：content null = 跳过）。 */
data class CowSyncItem(val skillName: String, val content: String?)

/** CowSyncService 镜像（生产实现 = :app 桥对 CowSyncService.sync 的包装）。 */
interface CowSyncServiceMirror {
    fun sync(serverId: String): List<CowSyncItem>
}

/** server 能力面镜像（hasPrompts 门控）。 */
interface CowServerCapsMirror {
    val hasPrompts: Boolean
}

/** Skill 注册表镜像（register 撞名抛 IllegalArgumentException = 跳过分支）。 */
fun interface SkillRegistryMirror {
    fun register(skillName: String, content: String)
}

/** Mcp 异常承载（同步失败 = McpException 家族 → Polyfill 降级）。 */
interface CowClientMirror {
    val capsHasPrompts: Boolean
    fun sync(): List<CowSyncItem>
}

object CowSkillSync {

    /**
     * 逐 server 同步 CoW 模板并注册（幂等：同 promptName 已存在则跳过）。
     * 失败按 Polyfill 降级（无模板注入），不阻断装配。
     */
    fun syncAll(
        clients: Map<String, CowClientMirror>,
        skills: SkillRegistryMirror,
        note: (message: String, danger: Boolean) -> Unit,
    ) {
        for ((serverId, client) in clients) {
            if (!client.capsHasPrompts) continue
            try {
                val items = client.sync()
                for (i in items) {
                    if (i.content == null) continue
                    try {
                        skills.register(i.skillName, i.content)
                    } catch (e: IllegalArgumentException) {
                        note("⚠ CoW Skill 注册跳过: $e", true)
                    }
                }
            } catch (e: goodhub.core.mcp.McpException) {
                note("CoW 同步失败（Polyfill 降级为无模板注入）: $e", false)
            }
        }
    }
}
