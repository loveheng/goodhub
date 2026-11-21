package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.ByokProtocol
import com.zzh.goodhub.mcpbridge.ByokStoreBridge
import com.zzh.goodhub.mcpbridge.HistoryPolicyIds
import com.zzh.goodhub.mcpbridge.HistoryPolicySelection
import com.zzh.goodhub.ui.sections.ByokProfileUi
import com.zzh.goodhub.ui.sections.ByokUiSource
import com.zzh.goodhub.ui.sections.CloudProtocolUi

/**
 * BYOK 段真数据源适配器（会话接线批②：ResourceCenterPage Tab2「云端引擎」
 * 空接消除）。纯映射 = [ByokStoreBridge] 生产桥单源 + 云侧历史策略键域
 * （HistoryPolicySelection 单源——云路 history 消费面同键同域；历史策略
 * 双域分裂收敛后 sections/mcpbridge 值域统一为 Dart 下划线，本桥直通无映射）。
 */
class ByokUiSourceBridge(
    private val store: ByokStoreBridge,
    /** 历史策略偏好读取（ondevice prefs 域；键 = HistoryPolicySelection.keyFor）。 */
    private val prefsReader: (String) -> String?,
    private val prefsWriter: (String, String) -> Unit,
) : ByokUiSource {

    override suspend fun load(): List<ByokProfileUi> = store.load().map(::toUi)

    override suspend fun setProfiles(profiles: List<ByokProfileUi>) =
        store.save(profiles.map(::fromUi))

    override suspend fun apiKey(profileId: String): String? = store.apiKey(profileId)

    override suspend fun setApiKey(profileId: String, key: String) = store.setApiKey(profileId, key)

    override suspend fun preferredProfileId(): String? = store.preferredProfileId()

    override suspend fun setPreferredProfileId(id: String) = store.setPreferredProfileId(id)

    override suspend fun policyForModel(profileId: String): String =
        HistoryPolicySelection.readForModel(profileId, prefsReader, device = false)

    override suspend fun writePolicyForModel(profileId: String, policyId: String) {
        // 未知/非法 id 拒写（白名单外不落盘，脏键禁入）。
        if (HistoryPolicyIds.ALL.contains(policyId)) {
            prefsWriter(HistoryPolicySelection.keyFor(profileId), policyId)
        }
    }

    // —— 投影映射（纯函数，测试面锚钉）——

    private fun toUi(p: ByokStoreBridge.ByokProfile) = ByokProfileUi(
        id = p.id,
        name = p.name,
        protocol = when (p.protocol) {
            ByokProtocol.openaiCompatible -> CloudProtocolUi.openaiCompatible
            ByokProtocol.anthropic -> CloudProtocolUi.anthropic
        },
        baseUrl = p.baseUrl,
        model = p.model,
        temperature = p.temperature,
    )

    private fun fromUi(p: ByokProfileUi) = ByokStoreBridge.ByokProfile(
        id = p.id,
        name = p.name,
        protocol = when (p.protocol) {
            CloudProtocolUi.openaiCompatible -> ByokProtocol.openaiCompatible
            CloudProtocolUi.anthropic -> ByokProtocol.anthropic
        },
        baseUrl = p.baseUrl,
        model = p.model,
        temperature = p.temperature,
    )
}
