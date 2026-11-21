package com.zzh.goodhub.mcpbridge

import goodhub.core.plugin.LocalPluginInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 本地插件段 UI 源桥向量（LocalPluginInfo → LocalPluginUiInfo 字段映射 + 治理面委托）。 */
class LocalPluginsSourceBridgeTest {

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

    private fun bridge(
        scanFace: () -> List<LocalPluginInfo> = { emptyList() },
        prefs: FakePrefs = FakePrefs(),
    ): LocalPluginsSourceBridge = LocalPluginsSourceBridge(
        scanFace = scanFace,
        trust = PluginTrustStore(prefs),
        switches = PluginSwitchStore(prefs),
    )

    @Test
    fun scanMapsAllFields() {
        val source = bridge(scanFace = {
            listOf(
                LocalPluginInfo(
                    serverId = "goodshare",
                    serverTitle = "GoodShare",
                    packageName = "com.zzh.goodshare",
                    serviceClassName = "com.zzh.goodshare.McpService",
                    signatureSha256 = "aa",
                    sameSignature = true,
                ),
            )
        })
        val found = runBlocking { source.scan() }
        assertEquals(1, found.size)
        with(found[0]) {
            assertEquals("local:com.zzh.goodshare_goodshare", transportId)
            assertEquals("goodshare", serverId)
            assertEquals("GoodShare", serverTitle)
            assertEquals("com.zzh.goodshare", packageName)
            assertTrue(sameSignature)
            assertEquals("aa", signatureSha256)
        }
    }

    @Test
    fun trustRoundTripViaBridge() {
        val prefs = FakePrefs()
        val source = bridge(prefs = prefs)
        runBlocking { source.trust("third.app", "sha-3", "标题") }
        assertTrue(runBlocking { source.trustedPackages() }.contains("third.app"))
        runBlocking { source.untrust("third.app") }
        assertFalse(runBlocking { source.trustedPackages() }.contains("third.app"))
    }

    @Test
    fun switchRoundTripViaBridge() {
        val source = bridge()
        assertTrue(runBlocking { source.isPluginEnabled("plugin.app") }) // 缺省开
        runBlocking { source.setPluginEnabled("plugin.app", false) }
        assertFalse(runBlocking { source.isPluginEnabled("plugin.app") })
    }
}
