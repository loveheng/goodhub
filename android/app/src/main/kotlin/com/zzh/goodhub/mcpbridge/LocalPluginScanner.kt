package com.zzh.goodhub.mcpbridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.zzh.goodhub.mcp.McpContract
import goodhub.core.plugin.LocalPluginInfo
import goodhub.core.plugin.RawPluginEntry
import goodhub.core.plugin.buildLocalPluginInfos
import java.security.MessageDigest

/**
 * 本地插件平台扫描面（语义源 pre-p5-dart-archive `BinderTransport.scanLocalPlugins`
 * 契约逐位镜像；native-migration 插件接线批）。映射语义单源 = :core
 * `buildLocalPluginInfos`（向量测试锁定），本面只做平台提取。
 *
 * - 扫描 = `queryIntentServices(DISCOVERY_ACTION, GET_META_DATA)`——默认当前
 *   User 空间（§9.4 不附加 MATCH_ALL，规避越界 IPC）；
 * - 发现四常量 SSOT = 契约仓 `McpContract`（改契约先改契约仓，宿主禁手抄）；
 * - 失败返空目录不炸（宁缺勿炸口径）；`<queries>` 声明在宿主 Manifest，
 *   误删即发现恒空（CI 门禁语义随挂载批补测试）。
 */
/**
 * 插件扫描最小面（运行时依赖倒置位：LocalPluginRuntime 只消费本接口，
 * 测试注入脚本化扫描面；生产实现 = [LocalPluginScanner] 平台扫描）。
 */
interface PluginScanFace {
    fun scan(): List<goodhub.core.plugin.LocalPluginInfo>
}

class LocalPluginScanner(private val context: Context) : PluginScanFace {

    /** 宿主自身签名 SHA-256 集合（同签名判定基准 §1.2.6；失败空集 = 全第三方禁假阳）。 */
    val ownSignatureSha256: Set<String> by lazy {
        runCatching {
            val pm = context.packageManager
            val pi = pm.getPackageInfo(
                context.packageName, PackageManager.GET_SIGNING_CERTIFICATES,
            )
            pi.signingInfo?.apkContentsSigners
                ?.mapNotNull { sha256Hex(it.toByteArray()) }
                ?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())
    }

    /** 平台提取面：queryIntentServices → RawPluginEntry（meta-data/签名缺失 = null 面）。 */
    fun rawEntries(): List<RawPluginEntry> = try {
        val pm = context.packageManager
        val intent = Intent(McpContract.DISCOVERY_ACTION)
        pm.queryIntentServices(intent, PackageManager.GET_META_DATA).mapNotNull { ri ->
            val si = ri.serviceInfo ?: return@mapNotNull null
            val md = si.metaData
            val sig = runCatching {
                val pi = pm.getPackageInfo(si.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            }.getOrNull()
            RawPluginEntry(
                packageName = si.packageName,
                serviceClassName = si.name,
                serverId = md?.getString(McpContract.META_SERVER_ID),
                serverTitle = md?.getString(McpContract.META_SERVER_TITLE),
                signatureSha256 = sig?.let { sha256Hex(it) },
            )
        }
    } catch (e: Throwable) {
        Log.w(TAG, "[DEGRADE] local plugin scan failed: $e")
        emptyList()
    }

    /** 扫描目录（映射语义单源 = :core buildLocalPluginInfos）。 */
    override fun scan(): List<LocalPluginInfo> = buildLocalPluginInfos(rawEntries(), ownSignatureSha256)

    /** 签名证书字节 → SHA-256 十六进制串（信任卡片展示指纹）。 */
    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "LocalPluginScanner"
    }
}
