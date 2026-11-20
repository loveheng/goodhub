package com.zzh.goodhub.debug

import com.zzh.goodhub.ui.shell.ShellPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 调试桥能力图纯规格向量（debug-bridge 全端口适配批）：
 *
 * - nodeIdOf 编译期稳定锚点格式（`/shell/<枚举名小写>`）；
 * - edges() 完整性：每页 NATURAL(push)/RESET(home)/POP 三边 + 双浮层 POP 边；
 * - validate 对账四路：默认装配通过 / 悬空边 / 未注册动作边 / id 冲突；
 *   POP 的 @PREVIOUS 哨兵豁免悬空检查。
 */
class DebugNavGraphValidateTest {

    // ---------- nodeIdOf / nodeIds ----------

    @Test
    fun nodeIdOf_枚举名小写为节点锚点() {
        assertEquals("/shell/settings", DebugNavGraph.nodeIdOf(ShellPage.SETTINGS))
        assertEquals("/shell/resource_center", DebugNavGraph.nodeIdOf(ShellPage.RESOURCE_CENTER))
        assertEquals("/shell/task_ledger", DebugNavGraph.nodeIdOf(ShellPage.TASK_LEDGER))
    }

    @Test
    fun nodeIds_主页加五页加双浮层_无重复() {
        val ids = DebugNavGraph.nodeIds
        assertEquals(
            listOf("/shell/chat") + ShellPage.entries.map { DebugNavGraph.nodeIdOf(it) } +
                listOf(DebugNavGraph.DRAWER_NODE, DebugNavGraph.CONSENT_NODE),
            ids,
        )
        assertEquals(ids.size, ids.toSet().size)
    }

    // ---------- edges() 完整性 ----------

    @Test
    fun edges_每页三边加浮层POP_总量固定() {
        val edges = DebugNavGraph.edges()
        // 5 页 × 3（NATURAL/RESET/POP）+ 2 浮层 POP
        assertEquals(ShellPage.entries.size * 3 + 2, edges.size)
    }

    @Test
    fun edges_每页NATURAL边从主页指向该页_带page参数() {
        ShellPage.entries.forEach { page ->
            val edge = DebugNavGraph.edges()
                .first { it.kind == "NATURAL" && it.targetNodeId == DebugNavGraph.nodeIdOf(page) }
            assertEquals(DebugNavGraph.HOME_NODE, edge.fromNodeId)
            assertEquals(DebugNavGraph.ACTION_NAVIGATE, edge.actionId)
            assertEquals(mapOf("page" to page.name), edge.args)
        }
    }

    @Test
    fun edges_每页RESET边回主页_POP边指动态栈顶哨兵() {
        ShellPage.entries.forEach { page ->
            val node = DebugNavGraph.nodeIdOf(page)
            val reset = DebugNavGraph.edges().first { it.kind == "RESET" && it.fromNodeId == node }
            assertEquals(DebugNavGraph.HOME_NODE, reset.targetNodeId)
            assertEquals(DebugNavGraph.ACTION_HOME, reset.actionId)
            val pop = DebugNavGraph.edges().first { it.kind == "POP" && it.fromNodeId == node }
            assertEquals(DebugNavGraph.POP_TARGET, pop.targetNodeId)
            assertEquals(DebugNavGraph.ACTION_BACK, pop.actionId)
        }
    }

    @Test
    fun edges_浮层POP边_抽屉与确认卡各一条() {
        // 页面自身也带 POP 边（弹出栈顶），此处只核对双浮层节点的出边
        listOf(DebugNavGraph.DRAWER_NODE, DebugNavGraph.CONSENT_NODE).forEach { overlay ->
            val pop = DebugNavGraph.edges().first { it.fromNodeId == overlay && it.kind == "POP" }
            assertEquals(DebugNavGraph.POP_TARGET, pop.targetNodeId)
            assertEquals(DebugNavGraph.ACTION_BACK, pop.actionId)
        }
    }

    // ---------- validate 对账 ----------

    @Test
    fun validate_默认装配全量通过_违例为空() {
        assertTrue(DebugNavGraph.validate().isEmpty())
    }

    @Test
    fun validate_悬空边被拦_POP哨兵豁免() {
        val dangling = DebugNavGraph.EdgeSpec(
            id = "edge_dangling",
            fromNodeId = DebugNavGraph.HOME_NODE,
            targetNodeId = "/shell/nowhere",
            kind = "NATURAL",
            actionId = DebugNavGraph.ACTION_NAVIGATE,
        )
        val pop = DebugNavGraph.EdgeSpec(
            id = "edge_pop_ok",
            fromNodeId = DebugNavGraph.HOME_NODE,
            targetNodeId = DebugNavGraph.POP_TARGET,
            kind = "POP",
            actionId = DebugNavGraph.ACTION_BACK,
        )
        val problems = DebugNavGraph.validate(edges = listOf(dangling, pop))
        assertTrue(problems.any { it.contains("悬空边") && it.contains("/shell/nowhere") })
        assertTrue(problems.none { it.contains("edge_pop_ok") })
    }

    @Test
    fun validate_未注册动作边被拦() {
        val rogue = DebugNavGraph.EdgeSpec(
            id = "edge_rogue",
            fromNodeId = DebugNavGraph.HOME_NODE,
            targetNodeId = DebugNavGraph.HOME_NODE,
            kind = "NATURAL",
            actionId = "shell_ghost",
        )
        val problems = DebugNavGraph.validate(edges = DebugNavGraph.edges() + rogue)
        assertTrue(problems.any { it.contains("未注册动作边") && it.contains("shell_ghost") })
    }

    @Test
    fun validate_id冲突被拦_节点与边双面() {
        val dupNode = DebugNavGraph.nodeIds.first()
        val dupEdge = DebugNavGraph.EdgeSpec(
            id = DebugNavGraph.edges().first().id,
            fromNodeId = DebugNavGraph.HOME_NODE,
            targetNodeId = DebugNavGraph.HOME_NODE,
            kind = "RESET",
            actionId = DebugNavGraph.ACTION_HOME,
        )
        val problems = DebugNavGraph.validate(
            nodes = DebugNavGraph.nodeIds + dupNode,
            edges = DebugNavGraph.edges() + dupEdge,
        )
        assertTrue(problems.any { it.contains("id 冲突") && it.contains(dupNode) })
        assertTrue(problems.any { it.contains("id 冲突") && it.contains(dupEdge.id) })
    }
}
