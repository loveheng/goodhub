package com.zzh.goodhub.debug

import com.zzh.goodhub.ui.shell.ShellPage

/**
 * 调试桥能力图纯规格（debug-bridge 全端口适配批）：壳内页面 ↔ 能力图节点的
 * 映射单源与转移边集声明——本对象为主源集纯 Kotlin（零 SDK 类型），debug 源集
 * 装配面据此翻译为 SDK `CapabilityRegistry`；完整性对账（边悬空/动作未注册/
 * id 冲突）由 [validate] 纯函数承载，JVM 单测钉死。
 *
 * 节点 id 口径：页面 = `/shell/<枚举名小写>`；浮层 = `/shell/drawer`（导航抽屉）
 * 与 `/overlay/consent`（L2 确认卡）。POP 边以 `@PREVIOUS` 哨兵指回动态栈顶
 * （对齐 SDK TransitionEdge POP 契约）。
 */
object DebugNavGraph {

    /** 注册进 ActionRegistry 的壳导航动作 id（能力图边动作的唯一引用源）。 */
    const val ACTION_NAVIGATE = "shell_navigate"
    const val ACTION_BACK = "shell_back"
    const val ACTION_HOME = "shell_home"

    /** 聊天主页节点（栈空时的 currentNode；域入口）。 */
    const val HOME_NODE = "/shell/chat"

    /** 导航抽屉浮层节点。 */
    const val DRAWER_NODE = "/shell/drawer"

    /** L2 确认卡浮层节点。 */
    const val CONSENT_NODE = "/overlay/consent"

    /** POP 边动态栈顶哨兵（SDK 契约，freeze 校验跳过悬空检查）。 */
    const val POP_TARGET = "@PREVIOUS"

    /** 已注册壳动作 id 集（边动作引用合法性对账面）。 */
    val actionIds: Set<String> = setOf(ACTION_NAVIGATE, ACTION_BACK, ACTION_HOME)

    /** ShellPage → 能力图节点 id（枚举名小写；编译期稳定锚点）。 */
    fun nodeIdOf(page: ShellPage): String = "/shell/${page.name.lowercase()}"

    /** 全节点 id（主页 + 四入口/更新页 + 浮层），装配面注册与对账共用。 */
    val nodeIds: List<String> =
        listOf(HOME_NODE) + ShellPage.entries.map { nodeIdOf(it) } + listOf(DRAWER_NODE, CONSENT_NODE)

    /** 转移边纯规格（装配面翻译为 SDK TransitionEdge 的中间形态）。 */
    data class EdgeSpec(
        val id: String,
        val fromNodeId: String,
        val targetNodeId: String,
        /** SDK EdgeKind 名：NATURAL / RESET / POP。 */
        val kind: String,
        val actionId: String,
        val args: Map<String, String> = emptyMap(),
    )

    /** 页面转移边集：chat→各页 push（NATURAL）；各页→chat 清栈回主页（RESET）；各页→栈顶弹出（POP）。 */
    fun edges(): List<EdgeSpec> = buildList {
        ShellPage.entries.forEach { page ->
            val target = nodeIdOf(page)
            add(
                EdgeSpec(
                    id = "edge_chat_to_${page.name.lowercase()}",
                    fromNodeId = HOME_NODE,
                    targetNodeId = target,
                    kind = "NATURAL",
                    actionId = ACTION_NAVIGATE,
                    args = mapOf("page" to page.name),
                ),
            )
            add(
                EdgeSpec(
                    id = "edge_${page.name.lowercase()}_home",
                    fromNodeId = target,
                    targetNodeId = HOME_NODE,
                    kind = "RESET",
                    actionId = ACTION_HOME,
                ),
            )
            add(
                EdgeSpec(
                    id = "edge_${page.name.lowercase()}_back",
                    fromNodeId = target,
                    targetNodeId = POP_TARGET,
                    kind = "POP",
                    actionId = ACTION_BACK,
                ),
            )
        }
        // 浮层 POP 边：抽屉 / L2 确认卡关闭后回动态栈顶
        listOf(DRAWER_NODE, CONSENT_NODE).forEach { overlay ->
            add(
                EdgeSpec(
                    id = "edge_${overlay.substringAfterLast('/')}_close",
                    fromNodeId = overlay,
                    targetNodeId = POP_TARGET,
                    kind = "POP",
                    actionId = ACTION_BACK,
                ),
            )
        }
    }

    /**
     * 完整性对账（纯函数，装配前自检）：返回违例清单，空 = 通过。
     * ① 边目标已知（POP 的 @PREVIOUS 豁免）② 边动作已注册 ③ 节点/边 id 无冲突。
     */
    fun validate(
        nodes: List<String> = nodeIds,
        edges: List<EdgeSpec> = edges(),
        registeredActions: Set<String> = actionIds,
    ): List<String> {
        val problems = mutableListOf<String>()
        val knownNodes = nodes.toSet()
        edges.forEach { edge ->
            if (edge.targetNodeId != POP_TARGET && edge.targetNodeId !in knownNodes) {
                problems.add("悬空边 ${edge.id} → ${edge.targetNodeId}")
            }
            if (edge.actionId !in registeredActions) {
                problems.add("未注册动作边 ${edge.id} → ${edge.actionId}")
            }
        }
        val duplicated = (nodes + edges.map { it.id }).groupBy { it }.filterValues { it.size > 1 }.keys
        duplicated.forEach { problems.add("id 冲突: $it") }
        return problems
    }
}
