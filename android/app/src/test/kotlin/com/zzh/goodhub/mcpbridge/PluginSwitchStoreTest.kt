package com.zzh.goodhub.mcpbridge

import goodhub.core.plugin.LocalPluginInfo
import goodhub.core.plugin.PluginTrustGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 挂载开关桥向量（缺省开 + 脏数据 fail-safe + 挂载准入单一入口，镜像 local_plugin_switches.dart）。 */
class PluginSwitchStoreTest {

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
    fun unregisteredDefaultsToEnabled() {
        // 零配置自动挂载语义不变：未登记 = 缺省开。
        assertTrue(PluginSwitchStore(FakePrefs()).isEnabled("plugin.app"))
    }

    @Test
    fun toggleRoundTrip() {
        val store = PluginSwitchStore(FakePrefs())
        store.setEnabled("plugin.app", false)
        assertFalse(store.isEnabled("plugin.app"))
        store.setEnabled("plugin.app", true)
        assertTrue(store.isEnabled("plugin.app"))
    }

    @Test
    fun corruptPayloadDegradesToEnabled() {
        // 脏数据按开处理（禁挡装配，DEGRADE 语义）。
        val prefs = FakePrefs()
        prefs.store[PluginSwitchStore.KEY] = "{not-json"
        assertTrue(PluginSwitchStore(prefs).isEnabled("plugin.app"))
    }

    @Test
    fun nonBooleanValuesIgnored() {
        val prefs = FakePrefs()
        prefs.store[PluginSwitchStore.KEY] = """{"plugin.app":"yes"}"""
        assertTrue(PluginSwitchStore(prefs).isEnabled("plugin.app"))
    }

    @Test
    fun mountGateCombinesTrustAndSwitch() {
        // 挂载准入单一入口：信任 ∧ 开关（W1-S03 红线：消费方禁再内联组合）。
        val prefs = FakePrefs()
        val trust = PluginTrustStore(prefs)
        val switches = PluginSwitchStore(prefs)
        val privateInfo = LocalPluginInfo("s1", "T", "private.app", "S", "x", sameSignature = true)
        val thirdInfo = LocalPluginInfo("s2", "T", "third.app", "S", "sha-3", sameSignature = false)

        assertTrue(localPluginMountAllowed(privateInfo, trust, switches)) // 同签名 + 缺省开

        switches.setEnabled("private.app", false)
        assertFalse(localPluginMountAllowed(privateInfo, trust, switches)) // 开关正交：同签名也可摘除

        assertFalse(localPluginMountAllowed(thirdInfo, trust, switches)) // 第三方未信任
        trust.add("third.app", "sha-3", "T")
        assertTrue(localPluginMountAllowed(thirdInfo, trust, switches)) // 信任后放行
    }

    @Test
    fun mountGateWithEmptyTrustGateRejectsThirdParty() {
        // 指纹缺失插件经信任闸门（PluginTrustGate 空实现 = 全拒）必拒。
        val gate = object : PluginTrustGate {
            override fun isTrusted(packageName: String, signatureSha256: String) = false
        }
        val info = LocalPluginInfo("s", "T", "any.app", "S", signatureSha256 = "", sameSignature = false)
        assertFalse(localPluginMountAllowed(info, gate, PluginSwitchStore(FakePrefs())))
    }
}
