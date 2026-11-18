package goodhub.core.plugin

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P2｜3b 本地插件信任面向量候选（源 = trusted_plugins.dart 实测行为锚定；待人工过目固化）。 */
class LocalPluginTrustVectorTest {

    private val gate = object : PluginTrustGate {
        override fun isTrusted(pkg: String, signatureSha256: String): Boolean =
            pkg == "trusted.app" && (signatureSha256.isEmpty() || signatureSha256 == "sha-a")
    }

    @Test
    fun sameSignatureAutoTrusted() {
        val info = LocalPluginInfo("s", "t", "any.app", "S", signatureSha256 = "x", sameSignature = true)
        // 同签名私有生态零弹窗自动信任
        assertTrue(localPluginTrustSatisfied(info, gate))
    }

    @Test
    fun thirdPartyFingerprintCheck() {
        val ok = LocalPluginInfo("s", "t", "trusted.app", "S", signatureSha256 = "sha-a")
        val mismatch = LocalPluginInfo("s", "t", "trusted.app", "S", signatureSha256 = "sha-b")
        val unknown = LocalPluginInfo("s", "t", "unknown.app", "S", signatureSha256 = "sha-a")
        assertTrue(localPluginTrustSatisfied(ok, gate)) // 白名单命中 + 指纹一致
        assertFalse(localPluginTrustSatisfied(mismatch, gate)) // F13：指纹不匹配 = 不信任
        assertFalse(localPluginTrustSatisfied(unknown, gate)) // 未登记
    }

    @Test
    fun infoFromJsonAndTransportId() {
        val info = LocalPluginInfo.fromJson(
            JsonParser.parseString("""{"serverId":"s1","packageName":"p","serviceClassName":"S","sameSignature":true}""").asJsonObject
        )
        assertEquals("local:p_s1", info.transportId)
        assertTrue(info.sameSignature)
    }
}
