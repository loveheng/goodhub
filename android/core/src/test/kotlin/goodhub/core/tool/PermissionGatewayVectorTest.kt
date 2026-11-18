package goodhub.core.tool

import goodhub.core.actor.Actor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2｜3c 权限网关向量候选（源 = permission_gateway.dart 实测行为锚定；待人工过目固化）。 */
class PermissionGatewayVectorTest {

    private class Entry(override val name: String, override val annotations: Map<String, Any?>?) : CatalogEntry

    private fun gateway(
        annotations: Map<String, Map<String, Any?>?>,
        delegate: GateDelegate? = null,
        actor: Actor? = null,
        planGrants: PlanGrantSource? = null,
    ): Pair<PermissionGateway, MutableList<AssembledToolCall>> {
        val seen = mutableListOf<AssembledToolCall>()
        val gw = PermissionGateway(
            inner = ToolExecutor { seen.add(it); ToolExecutionResult(content = "ran", isError = false) },
            delegate = delegate,
            planGrants = planGrants,
            actor = actor,
        )
        gw.loadCatalog(annotations.map { (k, v) -> object : CatalogEntry {
            override val name = k
            override val annotations = v
        } })
        return gw to seen
    }

    private fun call(name: String) = AssembledToolCall("id", name, "{}")

    @Test
    fun classifyMatrix() {
        val g = PermissionGateway(inner = ToolExecutor { ToolExecutionResult("x", false) })
        assertEquals(GatewayLevel.L2_WRITE, g.classify("t", mapOf("destructiveHint" to true)))
        assertEquals(GatewayLevel.L2_WRITE, g.classify("t", mapOf("readOnlyHint" to false)))
        assertEquals(GatewayLevel.L1_READ_ONLY, g.classify("t", mapOf("readOnlyHint" to true)))
        // 未声明 hints → L1（hints 选择性下发，缺席 ≠ 有副作用）
        assertEquals(GatewayLevel.L1_READ_ONLY, g.classify("t", null))
    }

    @Test
    fun l1SilentExecution() {
        val (gw, seen) = gateway(mapOf("t" to mapOf("readOnlyHint" to true)))
        val r = gw.execute(call("t"))
        assertEquals("ran", r.content)
        assertEquals(1, seen.size) // L1 静默执行
    }

    @Test
    fun l2WithoutDelegateFailsClosed() {
        val (gw, seen) = gateway(mapOf("t" to mapOf("readOnlyHint" to false)))
        val r = gw.execute(call("t"))
        assertTrue(r.content.contains("user_rejected"))
        assertEquals(0, seen.size) // 无人值守一律拒绝，禁静默放行
    }

    @Test
    fun l2SessionGrantRememberAndReset() {
        var confirmations = 0
        val gw = gateway(
            mapOf("t" to mapOf("readOnlyHint" to false)),
            delegate = GateDelegate {
                confirmations++
                GateDecision(approved = true, rememberSession = true)
            },
        ).first
        gw.execute(call("t")) // 首次 → 确认卡
        gw.execute(call("t")) // 第二次 → 会话豁免静默放行（C7）
        assertEquals(1, confirmations) // 豁免后不再弹卡
        gw.resetSessionGrants() // 会话结束/Abort 清空
        gw.execute(call("t"))
        assertEquals(2, confirmations) // 豁免不跨会话存活，重新弹卡
    }

    @Test
    fun crossAppUndeclaredHintsEscalateToL2() {
        val (gw, seen) = gateway(
            mapOf("t" to emptyMap<String, Any?>()),
            actor = Actor.External("gateway"),
        )
        val r = gw.execute(call("t"))
        assertTrue(r.content.contains("user_rejected")) // 跨 App 未打标 → 确认层
        assertEquals(0, seen.size)
        // 显式 readOnlyHint:true 仍 L1（打标面跨主体通用）
        val (gw2, seen2) = gateway(mapOf("t" to mapOf("readOnlyHint" to true)), actor = Actor.External("gateway"))
        gw2.execute(call("t"))
        assertEquals(1, seen2.size)
    }

    @Test
    fun planGrantPassesNonDestructiveWrites() {
        val (gw, seen) = gateway(
            mapOf("priv1__write" to mapOf("readOnlyHint" to false)),
            planGrants = PlanGrantSource { s, _ -> s == "priv1" },
        )
        val r = gw.execute(call("priv1__write"))
        assertEquals("ran", r.content) // 冻结集内免卡放行
        assertEquals(1, seen.size)
    }

    @Test
    fun delegateExceptionFailsClosed() {
        val (gw, seen) = gateway(
            mapOf("t" to mapOf("readOnlyHint" to false)),
            delegate = GateDelegate { throw IllegalStateException("boom") },
        )
        val r = gw.execute(call("t"))
        assertTrue(r.content.contains("user_rejected")) // DEGRADE：异常按拒绝，防静默放行
        assertEquals(0, seen.size)
    }
}
