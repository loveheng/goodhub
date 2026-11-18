package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** P3｜2 BYOK 配置仓宿主服务向量候选（源 = byok_store.dart 实测行为锚定；待人工过目固化）。 */
class ByokStoreBridgeVectorTest {

    private fun store(prefs: MutableMap<String, String> = mutableMapOf(), secure: MutableMap<String, String> = mutableMapOf()) =
        ByokStoreBridge(
            prefs = object : SharedPreferencesMirror {
                override fun getString(key: String) = prefs[key]
                override fun putString(key: String, value: String) { prefs[key] = value }
                override fun remove(key: String) { prefs.remove(key) }
            },
            secure = object : SecureKeyValue {
                override fun read(key: String) = secure[key]
                override fun write(key: String, value: String) { secure[key] = value }
                override fun delete(key: String) { secure.remove(key) }
            },
        )

    private fun profile(id: String) = ByokStoreBridge.ByokProfile(
        id = id, name = "p-$id", protocol = ByokProtocol.openaiCompatible,
        baseUrl = "https://api.example.com", model = "m-1",
    )

    @Test
    fun saveLoadRoundtripAndBadEntriesSkipped() {
        val prefs = mutableMapOf("cloud_byok_profiles" to """[{"id":"a"},{"bad":true}]""")
        val s = store(prefs)
        assertEquals(0, s.load().size) // 坏条目（缺 name/baseUrl/model）跳过
        s.save(listOf(profile("a"), profile("b")))
        assertEquals(listOf("a", "b"), s.load().map { it.id })
        assertTrue(prefs["cloud_byok_profiles"]!!.contains("openaiCompatible"))
    }

    @Test
    fun saveCleansOrphanKeysAndStalePreferred() {
        val prefs = mutableMapOf(
            "cloud_byok_profiles" to """[{"id":"a","name":"pa","protocol":"openaiCompatible","baseUrl":"https://x","model":"m"},{"id":"gone","name":"pg","protocol":"openaiCompatible","baseUrl":"https://x","model":"m"}]""",
            "cloud_byok_preferred_profile_id" to "gone",
        )
        val secure = mutableMapOf<String, String>(
            "cloud_byok_key.gone" to "sk-secret",
            "cloud_byok_key.keep" to "sk-keep",
        )
        val s = store(prefs, secure)
        // gone 此前在册 → save 后移除 → 密钥连带清理；keep 不在册（外部手填）保留
        s.save(listOf(profile("a"), profile("keep")))
        assertNull(secure["cloud_byok_key.gone"])
        assertEquals("sk-keep", secure["cloud_byok_key.keep"])
        assertNull(prefs["cloud_byok_preferred_profile_id"]) // 生效位指向已删 profile 清理
    }

    @Test
    fun preferredProfileRoundtrip() {
        val prefs = mutableMapOf<String, String>()
        val s = store(prefs)
        assertNull(s.preferredProfileId())
        s.setPreferredProfileId("a")
        assertEquals("a", s.preferredProfileId())
        s.setPreferredProfileId(null)
        assertNull(s.preferredProfileId())
    }

    @Test
    fun apiKeyPerProfileKeyPath() {
        val secure = mutableMapOf<String, String>()
        val s = store(secure = secure)
        s.setApiKey("p1", "sk-abc")
        assertEquals("sk-abc", s.apiKey("p1"))
        assertTrue(secure.containsKey("cloud_byok_key.p1"))
        s.deleteApiKey("p1")
        assertNull(s.apiKey("p1"))
    }

    @Test
    fun corruptedProfilesYieldEmptyList() {
        val prefs = mutableMapOf("cloud_byok_profiles" to "{corrupted")
        assertEquals(0, store(prefs).load().size) // 宁空勿炸
    }
}
