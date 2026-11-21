package goodhub.core.plugin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 本地插件扫描映射向量（native-migration 插件接线批）：过滤/兜底/同签名判定/
 * 指纹缺失禁假阳（local-plugin-access-trust §0/§5 红线），语义镜像旧
 * BinderTransport.scanLocalPlugins。撤映射规则即红。
 */
class LocalPluginScanVectorTest {

    private fun entry(
        pkg: String = "plugin.app",
        svc: String = "plugin.app.McpService",
        serverId: String? = "goodshare",
        serverTitle: String? = "GoodShare",
        sha: String? = "aa",
    ) = RawPluginEntry(
        packageName = pkg,
        serviceClassName = svc,
        serverId = serverId,
        serverTitle = serverTitle,
        signatureSha256 = sha,
    )

    private val own = setOf("host-sha", "aa")

    @Test
    fun normalEntryMapsAllFields() {
        val infos = buildLocalPluginInfos(listOf(entry()), own)
        assertEquals(1, infos.size)
        with(infos[0]) {
            assertEquals("goodshare", serverId)
            assertEquals("GoodShare", serverTitle)
            assertEquals("plugin.app", packageName)
            assertEquals("plugin.app.McpService", serviceClassName)
            assertEquals("aa", signatureSha256)
            assertEquals("local:plugin.app_goodshare", transportId)
        }
    }

    @Test
    fun ownSignatureMarksPrivate() {
        assertTrue(buildLocalPluginInfos(listOf(entry(sha = "host-sha")), own)[0].sameSignature)
    }

    @Test
    fun foreignSignatureIsThirdParty() {
        val info = buildLocalPluginInfos(listOf(entry(sha = "other-sha")), own)[0]
        assertFalse(info.sameSignature)
        assertEquals("other-sha", info.signatureSha256)
    }

    @Test
    fun missingFingerprintNeverTrustedAsPrivate() {
        // §5 红线：指纹缺失（null 与空串两形态）一律第三方，禁假阳。
        for (sha in listOf<String?>(null, "")) {
            val info = buildLocalPluginInfos(listOf(entry(sha = sha)), own)[0]
            assertFalse(info.sameSignature)
            assertEquals("", info.signatureSha256)
        }
    }

    @Test
    fun emptyOwnSignaturesMeansAllThirdParty() {
        // 宿主签名集取不到（签名提取失败）= 全量第三方，绝不自动信任。
        val info = buildLocalPluginInfos(listOf(entry(sha = "aa")), emptySet())[0]
        assertFalse(info.sameSignature)
    }

    @Test
    fun missingServerIdSkipped() {
        // SERVER_ID 缺声明（null 与空串两形态）直接跳过，不进目录。
        for (id in listOf<String?>(null, "")) {
            assertTrue(buildLocalPluginInfos(listOf(entry(serverId = id)), own).isEmpty())
        }
    }

    @Test
    fun missingTitleFallsBackToServerId() {
        assertEquals(
            "goodshare",
            buildLocalPluginInfos(listOf(entry(serverTitle = null)), own)[0].serverTitle,
        )
    }

    @Test
    fun inputOrderPreserved() {
        val infos = buildLocalPluginInfos(
            listOf(entry(pkg = "a.app", serverId = "a"), entry(pkg = "b.app", serverId = "b")),
            own,
        )
        assertEquals(listOf("a.app", "b.app"), infos.map { it.packageName })
    }
}
