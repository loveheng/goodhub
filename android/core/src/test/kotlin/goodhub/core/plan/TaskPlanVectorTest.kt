package goodhub.core.plan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * task_plan 向量对拍（P1｜21，向量候选以 Dart 源实现行为为锚，待人工过目固化）：
 * 提议严格解析 / 校验三分 / 台账归属与聚合 / step-id 注入剥离 / Run 状态机。
 */
class TaskPlanVectorTest {
    private fun step(id: String, server: String, tool: String) =
        PlanProposalStep(id, server, tool, "do $tool")

    // —— 提议严格解析 ——

    @Test
    fun proposal_strict_parse_rejects_malformed() {
        assertNull(PlanProposal.fromArgumentsJson("not json"))
        assertNull(PlanProposal.fromArgumentsJson("""{"goal":"g","steps":[]}""")) // 空 steps
        assertNull(PlanProposal.fromArgumentsJson("""{"goal":"  ","steps":[{"id":"s1","server":"a","tool":"t","intent":"i"}]}""")) // goal 空白
        assertNull(
            PlanProposal.fromArgumentsJson("""{"goal":"g","steps":[{"id":"s1","server":"a"}]}"""), // 缺字段
        )
        val ok = PlanProposal.fromArgumentsJson("""{"goal":" g ","steps":[{"id":"s1","server":"a","tool":"t","intent":"i"}]}""")
        assertEquals("g", ok!!.goal) // goal trim
        assertEquals(1, ok.steps.size)
    }

    // —— 校验三分 ——

    private fun face(vararg servers: String): PlanFaceContext {
        val ctx = PlanFaceContext(
            mountedServerIds = servers.toSet(),
            privateServerIds = setOf("priv"),
            activePrivateSlotId = null,
            toolOf = { server, tool ->
                if (tool == "ghost") null
                else PlanSchemaMirror(
                    name = "$server${"__"}$tool",
                    description = "d",
                    parametersSchema = mapOf("type" to "object"),
                    annotations = if (tool.endsWith("_write")) mapOf("destructiveHint" to true) else null,
                )
            },
        )
        return ctx
    }

    private fun validate(p: PlanProposal, ctx: PlanFaceContext) = validatePlanProposal(
        p, ctx, isWriteTool = { tool, _ -> tool.endsWith("_write") },
    )

    @Test
    fun validate_rejects_cross_private_and_unknown_tool() {
        val ctx = face("pub", "priv")
        // 未挂载
        assertTrue(validate(
            PlanProposal("g", listOf(step("s1", "ghost_srv", "t"))), ctx,
        ) is PlanCheckResult.Rejected)
        // 私有非槽位
        val r = validate(PlanProposal("g", listOf(step("s1", "priv", "t"))), ctx)
        assertTrue(r is PlanCheckResult.Rejected && "单一槽位" in (r as PlanCheckResult.Rejected).reason)
        // 未知工具
        assertTrue(validate(PlanProposal("g", listOf(step("s1", "pub", "ghost"))), ctx) is PlanCheckResult.Rejected)
    }

    @Test
    fun validate_unnecessary_single_server_and_read_only() {
        val ctx = face("pub", "other")
        // 单服务写集 → Unnecessary
        val single = validate(
            PlanProposal("g", listOf(step("s1", "pub", "x_write"), step("s2", "pub", "y_write"))),
            ctx,
        )
        assertTrue(single is PlanCheckResult.Unnecessary && "单服务" in (single as PlanCheckResult.Unnecessary).reason)
        // 无写步骤 → Unnecessary
        assertTrue(validate(PlanProposal("g", listOf(step("s1", "pub", "r_read"))), ctx) is PlanCheckResult.Unnecessary)
    }

    @Test
    fun validate_ok_cross_server_writes_with_destructive_flag() {
        val ctx = face("a", "b")
        val r = validate(
            PlanProposal("g", listOf(step("s1", "a", "x_write"), step("s2", "b", "y_write"), step("r1", "b", "r_read"))),
            ctx,
        )
        assertTrue(r is PlanCheckResult.Ok)
        r as PlanCheckResult.Ok
        assertEquals(2, r.writeSteps.size) // 跨双服务写集 → 批量确认卡
        assertTrue(r.writeSteps.all { it.destructive }) // destructiveHint=true → 徽标逐条 L2
        assertEquals(1, r.readRows.size)
    }

    @Test
    fun validate_duplicate_id_and_write_cap() {
        val ctx = face("a", "b")
        assertTrue(validate(
            PlanProposal("g", listOf(step("s1", "a", "x_write"), step("s1", "b", "y_write"))), ctx,
        ) is PlanCheckResult.Rejected) // id 重复
        val many = (1..9).map { step("s$it", "a", "x_write") } + listOf(step("r1", "b", "y_read"))
        val r = validate(PlanProposal("g", many), ctx)
        assertTrue(r is PlanCheckResult.Rejected && "超上限" in (r as PlanCheckResult.Rejected).reason)
    }

    // —— 台账：归属启发式与聚合 ——

    @Test
    fun ledger_attribute_and_aggregate() {
        val s1 = FrozenPlanStep("s1", "a", "t1", "i1")
        val s2 = FrozenPlanStep("s2", "b", "t2", "i2")
        val ledger = PlanLedger(listOf(s1, s2))
        // id 精确归属
        val exact = ledger.attribute("a", "t1", "s1")
        assertEquals(s1 to false, exact?.first?.let { it to false })
        // id 缺失 → 同对最早未终态步骤启发式
        val inferred = ledger.attribute("b", "t2")
        assertEquals(s2, inferred?.first)
        assertTrue(inferred?.second == true)
        // 成败分布 + 聚合
        ledger.recordDispatch(s1); ledger.recordResult(s1, isError = false)
        ledger.recordResult(s1, isError = false)
        ledger.recordDispatch(s2); ledger.recordResult(s2, isError = true)
        assertEquals(PlanAggregateStatus.partial, ledger.aggregateStatus())
        val view = ledger.view()
        assertEquals("ok×2", view[0].statusText)
        assertEquals("failed", view[1].statusText)
    }

    @Test
    fun ledger_skipped_vs_closed_pending() {
        val s1 = FrozenPlanStep("s1", "a", "t1", "i")
        val s2 = FrozenPlanStep("s2", "b", "t2", "i")
        val ledger = PlanLedger(listOf(s1, s2))
        ledger.markSkipped("s1") // 用户剔除（终态）
        ledger.markPendingSkipped() // 收口未执行
        val view = ledger.view()
        assertTrue(view[0].skippedByUser && view[0].skipped)
        assertTrue(view[1].closedPending && view[1].skipped)
        // 剔除后再 attribute → 计划外补调 null
        assertNull(ledger.attribute("a", "t1", "s1"))
        assertNull(ledger.attribute("a", "t1"))
    }

    @Test
    fun ledger_snapshot_text_marks_done_and_todo() {
        val s1 = FrozenPlanStep("s1", "a", "t1", "i")
        val s2 = FrozenPlanStep("s2", "b", "t2", "i")
        val ledger = PlanLedger(listOf(s1, s2))
        ledger.recordDispatch(s1); ledger.recordResult(s1, isError = false)
        val snapshot = ledger.snapshotText("建条")
        assertTrue("s1 ok×1（已写部分勿重复）" in snapshot)
        assertTrue("待继续：s2" in snapshot)
    }

    // —— step-id 注入 / 剥离 ——

    @Test
    fun step_id_inject_and_strip_roundtrip() {
        val schemas = listOf(
            PlanSchemaMirror("a__t", "d", parametersSchema = mapOf("type" to "object", "properties" to mapOf<String, Any?>("k" to mapOf<String, Any?>("type" to "string")))),
            PlanSchemaMirror("b__t", "d", parametersSchema = mapOf("type" to "object")),
        )
        val injected = injectPlanStepIdSchema(schemas, inFrozenSet = { s, _ -> s == "a" })
        // 冻结集内注入；集外恒干净（原样透传，无 properties 键新增）
        val injectedProps = injected[0].parametersSchema["properties"] as Map<*, *>
        assertTrue(injectedProps.containsKey(K_PLAN_STEP_ID_KEY))
        assertTrue(!injected[1].parametersSchema.containsKey("properties"))
        // 剥离往返：arguments 含 step-id → 剥出并回传 id
        val (cleaned, stepId) = stripPlanStepId("""{"_plan_step_id":"s1","k":1}""")
        assertEquals("s1", stepId)
        assertEquals("""{"k":1}""", cleaned)
        // 无计划态误填不存在的键 → 原样透传
        val (raw2, id2) = stripPlanStepId("""{"k":1}""")
        assertEquals("""{"k":1}""", raw2)
        assertNull(id2)
    }

    // —— Run 状态机：生命周期全迁移 ——

    @Test
    fun run_state_lifecycle_and_grants() {
        val records = mutableListOf<PlanAggregateRecord>()
        val state = PlanRunState(onAggregate = { records.add(it) }, quota = PlanQuota(4))
        assertFalse(state.isActive)
        assertFalse(state.endRun()) // 无活跃计划幂等 false
        state.adoptProposal("g", listOf(FrozenPlanStep("s1", "a", "t1", "i")))
        assertTrue(state.isActive)
        assertTrue(state.grants("a", "t1"))
        assertTrue(!state.grants("b", "t2")) // 冻结集外
        state.endRun()
        assertEquals(PlanRunPhase.completed, state.currentPhase)
        assertTrue(!state.isActive)
        assertEquals(1, records.size)
        assertEquals(PlanAggregateStatus.failed, records[0].status) // 无调用 → 全无成功
        // 续跑手势：completed → active + 快照文本
        assertTrue(state.resume()!!.contains("计划台账快照"))
        assertTrue(state.isActive)
        // beginRun on completed（未显式续跑）→ 放弃回 idle
        state.endRun()
        state.beginRun()
        assertEquals(PlanRunPhase.idle, state.currentPhase)
    }
}
