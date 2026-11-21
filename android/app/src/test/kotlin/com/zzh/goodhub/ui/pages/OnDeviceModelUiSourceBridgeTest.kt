package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.HistoryPolicySelection
import com.zzh.goodhub.mcpbridge.ModelRegistry
import com.zzh.goodhub.mcpbridge.SharedPreferencesMirror
import com.zzh.goodhub.ui.sections.DEVICE_DEFAULT_POLICY_ID
import com.zzh.goodhub.ui.sections.HistoryPolicyIds
import com.zzh.goodhub.ui.sections.SessionTicketUi
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 资源中心端侧模型段桥向量（余项接线批）：注册表映射/选择往返/历史策略白名单
 * + 默认回退/删除真删/引擎缺席票据诚实 null。
 */
class OnDeviceModelUiSourceBridgeTest {

    private class MemPrefs : SharedPreferencesMirror {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }

        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private fun modelDir(root: File, name: String, runtime: String = "litertlm"): File {
        val dir = File(root, name).apply { mkdirs() }
        File(dir, ModelRegistry.META_FILE_NAME).writeText(
            """{"version":"local-import-1","runtime":"$runtime",
                "displayName":"$name 显示名","sizes":{"a.bin":100}}""",
        )
        return dir
    }

    private fun bridge(root: File, prefs: MemPrefs, ticket: SessionTicketUi? = null) =
        OnDeviceModelUiSourceBridge(modelsRoot = root, prefs = prefs, ticketOf = { ticket })

    // —— 资产面 ——

    @Test
    fun `列表映射走注册表身份单源`() = runBlocking {
        val root = Files.createTempDirectory("rc").toFile()
        modelDir(root, "model-b", runtime = "qairt")
        modelDir(root, "model-a")
        val out = bridge(root, MemPrefs()).listInstalled()
        assertEquals(listOf("model-a", "model-b"), out.map { it.dirName })
        assertEquals("model-a 显示名", out[0].displayName)
        assertEquals("litertlm", out[0].runtime)
        assertEquals(100L, out[0].totalBytes)
        // templateVerified 未标注 = null（不谎报验证态）。
        assertNull(out[0].templateVerified)
    }

    @Test
    fun `选择键往返与落盘键域`() = runBlocking {
        val root = Files.createTempDirectory("rc2").toFile()
        val prefs = MemPrefs()
        val b = bridge(root, prefs)
        assertNull(b.selectedDir())
        b.writeSelected("model-a")
        assertEquals("model-a", b.selectedDir())
        assertEquals(ModelRegistry.SELECTION_KEY, prefs.map.keys.single())
    }

    // —— 历史策略偏好（收敛批：键域/值域单源 HistoryPolicySelection + 旧键兜底）——

    @Test
    fun `策略默认端侧裸与写读回新键域`() = runBlocking {
        val root = Files.createTempDirectory("rc3").toFile()
        val prefs = MemPrefs()
        val b = bridge(root, prefs)
        // 未设置 → 端侧默认 ⓪ 裸（Dart kDeviceDefaultPolicyId 对位）。
        assertEquals(DEVICE_DEFAULT_POLICY_ID, b.policyForModel("model-a"))
        assertEquals(HistoryPolicyIds.bare, DEVICE_DEFAULT_POLICY_ID)
        b.writePolicyForModel("model-a", HistoryPolicyIds.anchorRecent)
        assertEquals(HistoryPolicyIds.anchorRecent, b.policyForModel("model-a"))
        // 落盘键域 = llm.history_policy.model.* 单源（Dart 同构）+ 下划线值域。
        assertEquals(
            HistoryPolicyIds.anchorRecent,
            prefs.map[HistoryPolicySelection.keyFor("model-a")],
        )
    }

    @Test
    fun `非法策略 id 回默认且拒写`() = runBlocking {
        val root = Files.createTempDirectory("rc4").toFile()
        val prefs = MemPrefs()
        val b = bridge(root, prefs)
        prefs.map[HistoryPolicySelection.keyFor("model-a")] = "not-a-policy"
        assertEquals(DEVICE_DEFAULT_POLICY_ID, b.policyForModel("model-a"))
        b.writePolicyForModel("model-a", "also-bad")
        // 非法 id 拒写：既有脏值不被覆写（保持种子值，不引入新脏键）。
        assertEquals(
            "not-a-policy",
            prefs.map[HistoryPolicySelection.keyFor("model-a")],
        )
    }

    @Test
    fun `旧键域驼峰双读兜底转换`() = runBlocking {
        val root = Files.createTempDirectory("rc7").toFile()
        val prefs = MemPrefs()
        val b = bridge(root, prefs)
        // 旧键域（ondevice.historyPolicy.* 驼峰）有偏好、新键域缺席 → 转换返回。
        prefs.map[OnDeviceModelUiSourceBridge.LEGACY_POLICY_KEY_PREFIX + "model-a"] = "anchorRecent"
        assertEquals("旧偏好经值域转换生效（无破坏性迁移）", HistoryPolicyIds.anchorRecent, b.policyForModel("model-a"))
        // 新键写入后优先（写只落新键域）。
        b.writePolicyForModel("model-a", HistoryPolicyIds.dropOldest)
        assertEquals(HistoryPolicyIds.dropOldest, b.policyForModel("model-a"))
        assertTrue("新键在档", prefs.map.containsKey(HistoryPolicySelection.keyFor("model-a")))
    }

    // —— 删除 ——

    @Test
    fun `删除真删目录且缺席返回假`() = runBlocking {
        val root = Files.createTempDirectory("rc5").toFile()
        val dir = modelDir(root, "model-a")
        val b = bridge(root, MemPrefs())
        val m = b.listInstalled().single()
        assertTrue(b.deleteModel(m))
        assertFalse(dir.exists())
        // 已删重删 = 目录缺席 → false（不谎报成功）。
        assertFalse(b.deleteModel(m))
    }

    // —— 运行实况票据 ——

    @Test
    fun `引擎缺席票据诚实 null`() = runBlocking {
        val root = Files.createTempDirectory("rc6").toFile()
        assertNull(bridge(root, MemPrefs()).sessionTicket())
        val t = SessionTicketUi("model-a@abc", "litertlm/CPU|sdk=1", "ready")
        assertEquals(t, bridge(root, MemPrefs(), ticket = t).sessionTicket())
    }
}
