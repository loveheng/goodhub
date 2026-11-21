package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 信任白名单持久化桥向量（F13 指纹复核口径 + 脏数据 fail-safe，镜像 trusted_plugins.dart）。 */
class PluginTrustStoreTest {

    private class FakePrefs : SharedPreferencesMirror {
        val store = mutableMapOf<String, String>()
        override fun getString(key: String): String? = store[key]
        override fun putString(key: String, value: String) {
            store[key] = value
        }
        override fun remove(key: String) {
            store.remove(key)
        }
    }

    @Test
    fun unregisteredPackageNotTrusted() {
        val store = PluginTrustStore(FakePrefs())
        assertFalse(store.isTrusted("plugin.app"))
    }

    @Test
    fun trustedWithMatchingFingerprint() {
        val prefs = FakePrefs()
        val store = PluginTrustStore(prefs)
        store.add("plugin.app", "sha-a", "标题")
        assertTrue(store.isTrusted("plugin.app", signatureSha256 = "sha-a"))
    }

    @Test
    fun fingerprintMismatchNotTrusted() {
        // F13：同包名异签名 = 不信任（恶意 App 冒名防线）。
        val store = PluginTrustStore(FakePrefs())
        store.add("plugin.app", "sha-a", "标题")
        assertFalse(store.isTrusted("plugin.app", signatureSha256 = "sha-b"))
    }

    @Test
    fun recordedWithoutFingerprintNeverMatchesNonEmpty() {
        val store = PluginTrustStore(FakePrefs())
        store.add("plugin.app", "", "标题") // 无指纹登记（渐进迁移面）
        assertFalse(store.isTrusted("plugin.app", signatureSha256 = "sha-a"))
    }

    @Test
    fun emptyCallerFingerprintKeepsPackageNameSemantics() {
        // 调用方无指纹数据 = 维持包名口径（不阻断无指纹扫描面）。
        val store = PluginTrustStore(FakePrefs())
        store.add("plugin.app", "sha-a", "标题")
        assertTrue(store.isTrusted("plugin.app"))
    }

    @Test
    fun addOverwritesFingerprint() {
        // §6 换签名更新：add 以最新 SHA-256 覆盖。
        val store = PluginTrustStore(FakePrefs())
        store.add("plugin.app", "sha-a", "旧")
        store.add("plugin.app", "sha-b", "新")
        assertFalse(store.isTrusted("plugin.app", signatureSha256 = "sha-a"))
        assertTrue(store.isTrusted("plugin.app", signatureSha256 = "sha-b"))
    }

    @Test
    fun removeRevokesTrust() {
        val store = PluginTrustStore(FakePrefs())
        store.add("plugin.app", "sha-a", "标题")
        store.remove("plugin.app")
        assertFalse(store.isTrusted("plugin.app", signatureSha256 = "sha-a"))
        assertEquals(emptySet<String>(), store.trustedPackages())
    }

    @Test
    fun corruptPayloadDegradesToEmptyWhitelist() {
        // 脏数据 = 空白名单（fail-safe），且不毒化后续写入。
        val prefs = FakePrefs()
        prefs.store[PluginTrustStore.KEY] = "{not-json"
        val store = PluginTrustStore(prefs)
        assertFalse(store.isTrusted("plugin.app"))
        store.add("plugin.app", "sha-a", "标题")
        assertTrue(store.isTrusted("plugin.app", signatureSha256 = "sha-a"))
    }

    @Test
    fun gateInterfaceConsumableViaPluginTrustGate() {
        // :core PluginTrustGate 只读面可消费（挂载闸门依赖倒置形态）。
        val store: goodhub.core.plugin.PluginTrustGate = PluginTrustStore(FakePrefs()).apply {
            add("plugin.app", "sha-a", "标题")
        }
        assertTrue(store.isTrusted("plugin.app", signatureSha256 = "sha-a"))
    }
}
