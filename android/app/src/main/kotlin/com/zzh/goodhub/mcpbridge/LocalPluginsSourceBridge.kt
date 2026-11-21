package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.sections.LocalPluginUiInfo
import com.zzh.goodhub.ui.sections.LocalPluginsUiSource
import goodhub.core.plugin.LocalPluginInfo

/**
 * 本地插件段 UI 数据源桥（实现 `ui.sections.LocalPluginsUiSource` 注入位；
 * 桥→UI 接口方向与 GatewayControlSourceBridge 同范式）。
 *
 * - 发现 = [scanFace]（生产 = LocalPluginScanner.scan，语义单源 :core）；
 * - 信任治理 = [trust]，挂载开关 = [switches]（与信任正交，§1.7）。
 *
 * 挂载链（Binder 客户端 + 装配接线 + 包变更热刷新）归插件挂载批——本桥只供
 * 发现与治理面；插件可见 ≠ 已挂载（挂载批接线前工具面为空，诚实降级）。
 */
class LocalPluginsSourceBridge(
    private val scanFace: () -> List<LocalPluginInfo>,
    private val trust: PluginTrustStore,
    private val switches: PluginSwitchStore,
    /** 治理写后回调（信任/撤销/开关 → 运行时差分刷新；null = 不联动）。 */
    private val onWrite: (() -> Unit)? = null,
) : LocalPluginsUiSource {

    override suspend fun scan(): List<LocalPluginUiInfo> = scanFace().map {
        LocalPluginUiInfo(
            transportId = it.transportId,
            serverId = it.serverId,
            serverTitle = it.serverTitle,
            packageName = it.packageName,
            sameSignature = it.sameSignature,
            signatureSha256 = it.signatureSha256,
        )
    }

    override suspend fun trustedPackages(): Set<String> = trust.trustedPackages()

    override suspend fun untrust(packageName: String) {
        trust.remove(packageName)
        onWrite?.invoke()
    }

    override suspend fun isPluginEnabled(packageName: String): Boolean =
        switches.isEnabled(packageName)

    override suspend fun setPluginEnabled(packageName: String, enabled: Boolean) {
        switches.setEnabled(packageName, enabled)
        onWrite?.invoke()
    }

    override suspend fun trust(packageName: String, signatureSha256: String, serverTitle: String) {
        trust.add(packageName, signatureSha256, serverTitle)
        onWrite?.invoke()
    }
}
