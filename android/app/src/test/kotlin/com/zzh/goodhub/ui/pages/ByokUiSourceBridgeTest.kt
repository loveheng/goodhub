package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.ByokProtocol
import com.zzh.goodhub.mcpbridge.ByokStoreBridge
import com.zzh.goodhub.mcpbridge.HistoryPolicySelection
import com.zzh.goodhub.mcpbridge.SecureKeyValue
import com.zzh.goodhub.mcpbridge.SharedPreferencesMirror
import com.zzh.goodhub.ui.sections.CloudProtocolUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BYOK 段真数据源适配向量（会话接线批②）：
 *
 * - 投影往返（toUi/fromUi 对称：协议/温度/五字段不丢）；
 * - 密钥与生效位透传（安全存储面不落明文 profile）；
 * - 云侧历史策略键域（HistoryPolicySelection 单源）：未设置 → 云默认 ① 滑窗；
 *   偏好命中 → UI 展示域转换（驼峰）；写回 → 运行域落盘；未知 UI id 拒写。
 *
 * adb 真机驱动只留最终验收位（2026-11-20 工作规约）：本测试面即日常验证位。
 */
class ByokUiSourceBridgeTest {

    private class MemPrefs : SharedPreferencesMirror {
        val store = mutableMapOf<String, String>()
        override fun getString(key: String): String? = store[key]
        override fun putString(key: String, value: String) {
            store[key] = value
        }
        override fun remove(key: String) {
            store.remove(key)
        }
    }

    private class MemSecure : SecureKeyValue {
        val store = mutableMapOf<String, String>()
        override fun read(key: String): String? = store[key]
        override fun write(key: String, value: String) {
            store[key] = value
        }
        override fun delete(key: String) {
            store.remove(key)
        }
    }

    private fun bridge(
        prefs: MemPrefs = MemPrefs(),
        secure: MemSecure = MemSecure(),
    ): Pair<ByokUiSourceBridge, MemPrefs> {
        val store = ByokStoreBridge(prefs, secure)
        return ByokUiSourceBridge(
            store,
            prefsReader = { key -> prefs.getString(key) },
            prefsWriter = { key, value -> prefs.putString(key, value) },
        ) to prefs
    }

    private fun uiProfile(
        id: String = "byok_1",
        protocol: CloudProtocolUi = CloudProtocolUi.openaiCompatible,
        temperature: Double? = 0.7,
    ) = com.zzh.goodhub.ui.sections.ByokProfileUi(
        id = id, name = "GLM", protocol = protocol,
        baseUrl = "https://api.example.com/v1", model = "glm-5", temperature = temperature,
    )

    @Test
    fun `投影往返字段对称`() = runBlocking {
        val (b, _) = bridge()
        b.setProfiles(listOf(uiProfile(), uiProfile(id = "byok_2", protocol = CloudProtocolUi.anthropic, temperature = null)))
        val loaded = b.load()
        assertEquals(2, loaded.size)
        val p1 = loaded[0]
        assertEquals("byok_1", p1.id)
        assertEquals("GLM", p1.name)
        assertEquals(CloudProtocolUi.openaiCompatible, p1.protocol)
        assertEquals("https://api.example.com/v1", p1.baseUrl)
        assertEquals("glm-5", p1.model)
        assertEquals(0.7, p1.temperature!!, 1e-9)
        // anthropic 协议 + 温度缺省往返。
        val p2 = loaded[1]
        assertEquals(CloudProtocolUi.anthropic, p2.protocol)
        assertNull(p2.temperature)
    }

    @Test
    fun `密钥与生效位透传安全存储`() = runBlocking {
        val (b, prefs) = bridge()
        b.setApiKey("byok_1", "sk-test-123")
        assertEquals("sk-test-123", b.apiKey("byok_1"))
        // profile 明文不含密钥（PROFILES_PREF 键域查无密钥字样）。
        val profilesJson = prefs.store[ByokStoreBridge.PROFILES_PREF]
        assertTrue(profilesJson == null || !profilesJson.contains("sk-test-123"))
        b.setPreferredProfileId("byok_1")
        assertEquals("byok_1", b.preferredProfileId())
    }

    @Test
    fun `历史策略云默认与偏好命中键域单源`() = runBlocking {
        val (b, prefs) = bridge()
        // 未设置 → 云默认 ① 滑窗（Dart kCloudDefaultPolicyId；值域下划线单源直通）。
        assertEquals("drop_oldest", b.policyForModel("byok_1"))
        // 偏好写入 → 键域单源（HistoryPolicySelection.keyFor）。
        b.writePolicyForModel("byok_1", "anchor_recent")
        assertEquals(
            "anchor_recent",
            prefs.store[HistoryPolicySelection.keyFor("byok_1")],
        )
        assertEquals("anchor_recent", b.policyForModel("byok_1"))
    }

    @Test
    fun `未知策略 id 拒写不落盘`() = runBlocking {
        val (b, prefs) = bridge()
        b.writePolicyForModel("byok_1", "not-a-policy")
        assertTrue("白名单外不落盘", !prefs.store.containsKey(HistoryPolicySelection.keyFor("byok_1")))
    }
}
