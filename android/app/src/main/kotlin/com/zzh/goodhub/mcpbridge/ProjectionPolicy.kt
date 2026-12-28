package com.zzh.goodhub.mcpbridge

import goodhub.core.tool.McpToolFaceMirror
import goodhub.core.tool.ToolRouter
import goodhub.core.tool.ToolSchemaMirror

/**
 * 网关投影策略（设计 SSOT = docs/design/host-tools-gateway-export.md §投影策略规范，
 * Dart 时代 lib/gateway/projection_pipeline.dart 的 Kotlin 平移件）：
 *
 * 单轴四策略 `single | private | full | pruned`（2026-10-23 裁决 D1 并集）：
 * - URL 主键 `policy`；旧键 `strategy=`（URL）与控制面旧参 `scope=` 为兼容别名
 *   （同传时 `policy` 优先；`scope` 不进工具 schema——PC 侧看不到第二套词表）；
 * - `owner` 档是宿主内部机主全权视图，**不经网关暴露**：本 parse 显式拒绝——
 *   owner 泄露给 PC 即 MO6 崩塌（Dart 版 parse 同语义）。
 */
enum class ProjectionPolicyType {
    SINGLE,
    PRIVATE,
    FULL,
    PRUNED,
}

/**
 * 已解析的投影策略。[serverId] 仅 SINGLE / PRIVATE 在场；[tag] 仅 PRUNED 在场。
 */
data class ProjectionPolicy(val type: ProjectionPolicyType, val serverId: String? = null, val tag: String? = null) {
    companion object {
        /** 策略字面量 → 档位（非法 = null，由调用方 Fail-Fast -32602）。 */
        fun parse(type: String?, serverId: String?, tag: String?): ProjectionPolicy? = when (type) {
            "single" -> serverId?.let { ProjectionPolicy(ProjectionPolicyType.SINGLE, serverId = it) }
            "private" -> serverId?.let { ProjectionPolicy(ProjectionPolicyType.PRIVATE, serverId = it) }
            "full" -> ProjectionPolicy(ProjectionPolicyType.FULL)
            "pruned" -> tag?.let { ProjectionPolicy(ProjectionPolicyType.PRUNED, tag = it) }
            else -> null // 含 "owner"：网关侧显式拒绝（内部档无 URL 入口）
        }

        /**
         * URL query 解析：`policy` 主键；旧键 `strategy=` 等价（同传 `policy` 优先）。
         * 带策略键但解析不出合法档位（非法字面量 / 缺 server / 缺 tag）= 抛
         * [IllegalArgumentException]（网关转 Fail-Fast -32602）；无策略键 = null。
         */
        fun fromQuery(query: Map<String, String?>): ProjectionPolicy? {
            val type = query["policy"] ?: query["strategy"] ?: return null
            val serverId = query["server"]
            val tag = query["tag"]
            return parse(type, serverId, tag)
                ?: throw IllegalArgumentException(
                    "非法投影策略: $type（合法 = single?server= / private?server= / full / pruned?tag=；owner 为宿主内部档不经网关）",
                )
        }
    }
}

/**
 * 投影过滤管道（纯函数无 IO；Dart 时代 ProjectionFilter 平移件）。
 *
 * **四级顺序铁律**：visibility 海关 → 私有投影防火墙 → 策略过滤 → 命名格式化，
 * 顺序不可调换（策略过滤在海关与防火墙之后，否则 `single` 成绕开私有投影的后门）。
 *
 * **海关唯一豁免**：激活私有域（`serverId == sessionPrivateId`）不做声明收窄——
 * 绑定即信任边界（2026-10-23 用户裁决）：目录可见性 = 调用可达性恒成立。
 */
object ProjectionFilter {

    /** 投影输入面：每请求现算的挂载快照（faces + 私有域集，装配层合并本地插件+远程端点）。 */
    data class ServerFaces(
        val faces: Map<String, McpToolFaceMirror>,
        val privateServerIds: Set<String> = emptySet(),
    )

    /** 投影产出一根工具：[schema].name 已按策略格式化（single=裸名，其余=前缀名）。 */
    data class Entry(val serverId: String, val schema: ToolSchemaMirror) {
        val bareName: String = schema.name
    }

    /**
     * [policy] = null（未绑定策略）按 `full` 语义求值（缺省档）。
     * [tagsOf] 抽取工具 tag 集（pruned 过滤源； annotations 内 `tags` 数组，缺席 = 空集）。
     */
    fun project(
        policy: ProjectionPolicy?,
        snapshot: ServerFaces,
        sessionPrivateId: String?,
        tagsOf: (ToolSchemaMirror) -> List<String> = { defaultTags(it) },
    ): List<Entry> {
        val out = mutableListOf<Entry>()
        for ((sid, face) in snapshot.faces) {
            // 第 1+2 级：海关（shared-only）+ 私有防火墙——激活私有域豁免海关
            // （该域全量进面）；非激活私有域被海关收窄（目录不可见）。
            val activePrivate = sid == sessionPrivateId
            for (s in face.cachedSchemas) {
                if (!activePrivate && s.visibility != "shared") continue
                // 第 3 级：策略过滤。
                val keep = when (policy?.type) {
                    null, ProjectionPolicyType.FULL -> true
                    ProjectionPolicyType.SINGLE -> sid == policy.serverId
                    ProjectionPolicyType.PRIVATE -> true // 联邦面 shared 全量 + 目标域全量（豁免已覆盖）
                    ProjectionPolicyType.PRUNED -> s.visibility == "shared" && tagsOf(s).contains(policy.tag)
                }
                if (!keep) continue
                // 第 4 级：命名格式化（single 剥前缀直出原生名）。
                val name = if (policy?.type == ProjectionPolicyType.SINGLE) s.name else ToolRouter.prefixed(sid, s.name)
                out += Entry(serverId = sid, schema = s.copy(name = name))
            }
        }
        return out
    }

    /**
     * 入站调用名解析（single 投影即调用边界）：前缀名（须命中目标域）或裸名
     * （补齐目标域前缀）→ 返回执行器应消费的全名；投影集外 = null（调用方 -32602）。
     */
    fun resolveInbound(name: String, policy: ProjectionPolicy?, entries: List<Entry>): String? {
        if (policy?.type != ProjectionPolicyType.SINGLE) return name
        // 投影集内命中（single 下 Entry.schema.name = 裸名）：补齐目标域前缀——
        // 执行链按前缀全名路由（ToolRouter 前缀隔离语义）。
        entries.firstOrNull { it.schema.name == name || it.schema.name == name.substringAfter("__", "") && name.contains("__") }
            ?.let { return ToolRouter.prefixed(it.serverId, it.schema.name) }
        // 带前缀但不在投影集（他服务前缀 / 未投影私有工具）= 投影集外。
        return null
    }

    /** pruned tag 源：annotations `tags`（List 形态；缺席/形态不符 = 空集）。 */
    fun defaultTags(schema: ToolSchemaMirror): List<String> {
        val tags = schema.annotations?.get("tags") ?: return emptyList()
        return (tags as? List<*>)?.filterIsInstance<String>() ?: emptyList()
    }
}
