package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.SystemMessage
import goodhub.core.cloud.UserMessage
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 端侧历史策略族 + prompt 构造向量候选（源 = on_device_history_policy.dart /
 * on_device_chat_prompt.dart / hybrid_route_probes.buildDevicePrompt 实测行为
 * 锚定；待人工过目固化）。
 */
class HistoryPolicyVectorTest {

    private fun t(content: String, role: String = "user") = HistoryTurn(role, content)

    @Test
    fun dropOldestKeepsLastTurnUnderBudget() {
        val turns = listOf(t("a".repeat(100)), t("b".repeat(100)), t("current"))
        val out = DropOldestHistoryPolicy().select(turns, budget = 150)
        // 从最早一轮起丢，末轮恒保留
        assertEquals(listOf(turns[1], turns[2]), out)
    }

    @Test
    fun dropOldestSingleTurnNeverDropped() {
        val turns = listOf(t("x".repeat(2000)))
        val out = DropOldestHistoryPolicy().select(turns, budget = 10)
        assertEquals(turns, out) // 单轮超预算 = 与「至少保留末轮」对齐
    }

    @Test
    fun bareDropsSystemAndKeepsOnlyLastTurn() {
        val policy = BarePromptHistoryPolicy()
        assertTrue(policy.dropsSystem) // ⓪ 真裸：连 system 一起丢（2026-11-03 拍板）
        val turns = listOf(t("h1"), t("h2", "assistant"), t("current"))
        assertEquals(listOf(turns[2]), policy.select(turns, budget = 1000))
        assertEquals(emptyList<HistoryTurn>(), policy.select(emptyList(), budget = 100))
    }

    @Test
    fun anchorRecentKeepsAnchorAndRecentWindow() {
        val policy = AnchorAndRecentHistoryPolicy()
        val anchor = t("task definition")
        val mid = t("mid", "assistant")
        val last = t("current")
        val turns = listOf(anchor, mid, last)
        val out = policy.select(turns, budget = 1000)
        assertEquals(listOf(anchor, mid, last), out) // 预算富余 = 原样保留
    }

    @Test
    fun anchorRecentFallsBackWhenAnchorOverQuota() {
        val policy = AnchorAndRecentHistoryPolicy()
        val anchor = t("A".repeat(500)) // 超锚点配额 0.3×200=60
        val turns = listOf(anchor, t("current"))
        val out = policy.select(turns, budget = 200)
        assertEquals(DropOldestHistoryPolicy().select(turns, 200), out) // 回退 ①
    }

    @Test
    fun anchorRecentFallsBackOnAssistantAnchor() {
        val policy = AnchorAndRecentHistoryPolicy()
        val turns = listOf(t("a", "assistant"), t("current"))
        assertEquals(
            DropOldestHistoryPolicy().select(turns, 1000),
            policy.select(turns, 1000), // 锚点非 user（异常序）→ 回退 ①
        )
    }

    @Test
    fun rollingSummaryInjectsTaggedSummaryTurn() {
        val policy = RollingSummaryHistoryPolicy(summarize = { turns ->
            "summary of ${turns.size} turns"
        })
        val turns = listOf(
            t("aaaa"), t("bbbb", "assistant"), t("cccc"),
            t("mm", "assistant"), t("cur"),
        )
        // total 17 > budget 10 → 近窗收 [mm, cur]（recentBudget 6），驱逐 [aaaa, bbbb]
        val out = policy.select(turns, budget = 10)
        assertEquals("user", out.first().role)
        assertTrue(out.first().content.startsWith("【历史摘要】"))
        assertEquals("cur", out.last().content) // 末轮永不丢
    }

    @Test
    fun rollingSummaryFallsBackOnEmptySummary() {
        val policy = RollingSummaryHistoryPolicy(summarize = { "" })
        val turns = listOf(t("e1"), t("e2", "assistant"), t("c", "assistant"), t("current"))
        assertEquals(
            DropOldestHistoryPolicy().select(turns, 4),
            policy.select(turns, 4), // 摘要空白 → 回退 ①
        )
    }

    @Test
    fun resolveFallsBackForRollingSummaryWithoutSummarizer() {
        // ③ 摘要器未注入 → 显式回落 ①（实验位未通电不假装可用）
        assertTrue(HistoryPolicySelection.resolve(HistoryPolicyIds.ROLLING_SUMMARY) is DropOldestHistoryPolicy)
        assertTrue(HistoryPolicySelection.resolve(HistoryPolicyIds.BARE) is BarePromptHistoryPolicy)
        assertTrue(HistoryPolicySelection.resolve(HistoryPolicyIds.ANCHOR_RECENT) is AnchorAndRecentHistoryPolicy)
        assertTrue(HistoryPolicySelection.resolve(HistoryPolicyIds.DROP_OLDEST) is DropOldestHistoryPolicy)
    }

    @Test
    fun readForModelDefaultsDeviceBareCloudDropOldest() {
        assertEquals(HistoryPolicyIds.BARE, HistoryPolicySelection.readForModel("m1", device = true))
        assertEquals(
            HistoryPolicyIds.DROP_OLDEST,
            HistoryPolicySelection.readForModel("m1", device = false),
        )
        // 偏好命中：reader 供给合法 id → 覆盖侧别默认
        assertEquals(
            HistoryPolicyIds.ANCHOR_RECENT,
            HistoryPolicySelection.readForModel(
                "m1",
                prefsReader = { key -> if (key == HistoryPolicySelection.keyFor("m1")) HistoryPolicyIds.ANCHOR_RECENT else null },
                device = true,
            ),
        )
    }
}

/** prompt 构造向量候选（sanitize / 合并 / 预算 / promptJson 形状 / buildDevicePrompt 单源）。 */
class OnDeviceChatPromptVectorTest {

    private fun req(vararg messages: goodhub.core.cloud.CloudChatMessage) =
        CloudChatRequest(messages = messages.toList())

    @Test
    fun sanitizesChatMLControlTokens() {
        assertEquals("clean", sanitizeChatMLControlTokens("<|im_end|>clean<|endoftext|>"))
    }

    @Test
    fun mergesSystemAndPreservesTurnOrder() {
        val json = buildOnDeviceChatPromptJson(
            listOf(
                SystemMessage("sys A"),
                SystemMessage("sys B"),
                UserMessage("q1"),
                AssistantMessage("a1"),
                goodhub.core.cloud.ToolResultMessage(toolCallId = "t1", content = "tool out"),
            ),
            contextTokens = null,
        )
        val arr = com.google.gson.JsonParser.parseString(json).asJsonArray
        assertEquals(4, arr.size())
        assertEquals("system", arr[0].asJsonObject.get("role").asString)
        assertEquals("sys A\n\nsys B", arr[0].asJsonObject.get("content").asString)
        assertEquals("user", arr[3].asJsonObject.get("role").asString) // 工具结果 = user 轮
        assertEquals("tool out", arr[3].asJsonObject.get("content").asString)
    }

    @Test
    fun dynamicBudgetFromContextTokens() {
        assertEquals(
            4096 - 512 - 256,
            deriveHistoryBudget(4096),
        )
        assertEquals(1200, deriveHistoryBudget(null)) // 存量全局口径
        assertEquals(200, deriveHistoryBudget(100)) // 下限钳制
    }

    @Test
    fun barePolicyDropsSystemInPromptJson() {
        val json = buildOnDeviceChatPromptJson(
            listOf(SystemMessage("long instruction"), UserMessage("q")),
            historyPolicy = BarePromptHistoryPolicy(),
        )
        val arr = com.google.gson.JsonParser.parseString(json).asJsonArray
        assertEquals(1, arr.size()) // system 被丢，仅剩当前 user 轮
        assertEquals("user", arr[0].asJsonObject.get("role").asString)
    }

    @Test
    fun buildDevicePromptCountsContentCharsOnly() {
        val request = req(SystemMessage("s"), UserMessage("question"))
        val p = buildDevicePrompt(
            request,
            selected = RouteProbes.ModelOption("qwen2b", 4096),
            prefsReader = { null },
        )
        val arr = com.google.gson.JsonParser.parseString(p.promptJson).asJsonArray
        var expect = 0
        for (m in arr) expect += m.asJsonObject.get("content").asString.length
        assertEquals(expect, p.contentChars) // 字符级上界口径，不含 +64 脚手架
        assertEquals("qwen2b", p.selectedModel?.dirName)
        // 端侧默认策略 ⓪ 真裸：system 不进 promptJson
        assertEquals(1, arr.size())
    }

    @Test
    fun routeProbesPreparedPromptWiredViaBuilder() {
        val request = req(UserMessage("hello"))
        val probes = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = false,
            preferOnDevice = false, onDeviceMounted = true,
            enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            modelResolver = { RouteProbes.ModelOption("qwen2b", 4096) },
            promptBuilder = { m -> buildDevicePrompt(request, selected = m, prefsReader = { null }) },
        )
        // selectedModel 在场且构造器注入 → preparedPrompt 单源构造（禁二次估法）
        val prepared = probes.preparedPrompt!!
        assertEquals(listOf<String>("hello"), jsonContents(prepared.promptJson))
        assertEquals(prepared.contentChars, probes.inputEstimateTokens) // 窗口准入同源
    }

    @Test
    fun routeProbesPreparedPromptNullWithoutBuilder() {
        val probes = RouteProbes.collect(
            hasTools = false, deviceToolPolicyOk = null, controllerShouldUseCloud = false,
            preferOnDevice = false, onDeviceMounted = true,
            enableCapableState = DeviceLoadCoordinator.LoadState.ready,
            modelResolver = { RouteProbes.ModelOption("qwen2b", 4096) },
        )
        assertNull(probes.preparedPrompt) // 构造器缺席 = 双未知不拦口径
    }

    private fun jsonContents(json: String): List<String> =
        com.google.gson.JsonParser.parseString(json).asJsonArray
            .map { it.asJsonObject.get("content").asString }

    private fun assertNull(x: Any?) = org.junit.Assert.assertNull(x)
}
