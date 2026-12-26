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
        sessionGrantsStore: MutableSet<String>? = null,
    ): Pair<PermissionGateway, MutableList<AssembledToolCall>> {
        val seen = mutableListOf<AssembledToolCall>()
        val gw = PermissionGateway(
            inner = ToolExecutor { seen.add(it); ToolExecutionResult(content = "ran", isError = false) },
            delegate = delegate,
            planGrants = planGrants,
            actor = actor,
            sessionGrantsStore = sessionGrantsStore,
        )
        gw.loadCatalog(annotations.map { (k, v) -> object : CatalogEntry {
            override val name = k
            override val annotations = v
        } })
        return gw to seen
    }

    private fun call(name: String) = AssembledToolCall("id", name, "{}")

    @Test
    fun classifyMatrix() {        val g = PermissionGateway(inner = ToolExecutor { ToolExecutionResult("x", false) })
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
    fun readOnlyActionExemptionRefinesL2ByArgsAction() {
        val annotations = mapOf<String, Any?>(
            "destructiveHint" to true,
            "readOnlyActions" to listOf("calendar_date_diff"),
        )
        // 清单内 R 档子动作 → L1 静默执行（免确认卡）
        val (gw, seen) = gateway(mapOf("t" to annotations))
        val r = gw.execute(AssembledToolCall("id1", "t", """{"action":"calendar_date_diff"}"""))
        assertEquals("ran", r.content)
        assertEquals(1, seen.size)
        // 清单外子动作 → 维持 L2，无人值守 fail-closed
        val r2 = gw.execute(AssembledToolCall("id2", "t", """{"action":"calendar_marker_add"}"""))
        assertTrue(r2.content.contains("user_rejected"))
        // 坏形调用（缺 action）→ 免卡直通插件错误反馈（MISSING_ACTION 提速自纠；插件侧恒拒不执行）
        val r3 = gw.execute(AssembledToolCall("id3", "t", "{}"))
        assertEquals("ran", r3.content)
        // args 不可解析 → 不降级（fail-closed）
        val r4 = gw.execute(AssembledToolCall("id4", "t", "not-json"))
        assertTrue(r4.content.contains("user_rejected"))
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
    fun externalGrantsStoreSharesAcrossInstances() {
        // 网关会话批回归钉：每请求重建链路径必须外置豁免集，否则「记住该工具」
        // 随请求即弃（T3.11 联调实证）。外置 owner 下两个独立实例共享豁免。
        var confirmations = 0
        val store = mutableSetOf<String>()
        val delegate = GateDelegate {
            confirmations++
            GateDecision(approved = true, rememberSession = true)
        }
        val annotations = mapOf("t" to mapOf<String, Any?>("readOnlyHint" to false))
        val (gw1, seen1) = gateway(annotations, delegate = delegate, sessionGrantsStore = store)
        gw1.execute(call("t")) // 首次 → 确认卡，记住入外置 store
        assertEquals(1, store.size)
        val (gw2, seen2) = gateway(annotations, delegate = delegate, sessionGrantsStore = store)
        gw2.execute(call("t")) // 新实例（新请求重建链语义）→ 外置豁免静默放行
        assertEquals(1, confirmations) // 不再弹卡
        assertEquals(2, seen1.size + seen2.size) // 豁免免卡不免执行，两次都到 inner
        store.clear() // owner 清空（网关 stop 语义）
        val (gw3, _) = gateway(annotations, delegate = delegate, sessionGrantsStore = store)
        gw3.execute(call("t"))
        assertEquals(2, confirmations) // owner 清空后重新弹卡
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
