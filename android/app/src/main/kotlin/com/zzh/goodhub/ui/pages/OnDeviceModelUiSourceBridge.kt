package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.HistoryPolicyIds as RunPolicyIds
import com.zzh.goodhub.mcpbridge.HistoryPolicySelection
import com.zzh.goodhub.mcpbridge.ModelRegistry
import com.zzh.goodhub.mcpbridge.SharedPreferencesMirror
import com.zzh.goodhub.ui.sections.DEVICE_DEFAULT_POLICY_ID
import com.zzh.goodhub.ui.sections.InstalledModelUi
import com.zzh.goodhub.ui.sections.OnDeviceModelUiSource
import com.zzh.goodhub.ui.sections.SessionTicketUi
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 资源中心「端侧模型」段真数据源（余项接线批·RC 端侧模型段 source）：
 * [OnDeviceModelUiSource] 的生产实现——资产面 = 磁盘注册表（ModelRegistry
 * 身份单源），选择/历史策略偏好 = ondevice prefs 键域（原生键域与 Dart
 * 隔离，同 preferOnDevice 裁决口径），运行实况票据 = :engine checkSession
 * 经 [ticketOf] 注入（null = 引擎不可达——不猜）。
 *
 * 落点先例：ui/pages 桥件实现 ui.sections 注入位（ResourceStoreUiSourceBridge
 * 同款）；IO 面 Dispatchers.IO 收口（Composable LaunchedEffect 调用面）。
 */
class OnDeviceModelUiSourceBridge(
    private val modelsRoot: File,
    private val prefs: SharedPreferencesMirror,
    /** 会话票据供给（生产 = EngineClient.engineControl?.checkSession 映射）。 */
    private val ticketOf: () -> SessionTicketUi? = { null },
) : OnDeviceModelUiSource {

    override suspend fun listInstalled(): List<InstalledModelUi> = io {
        ModelRegistry.scan(modelsRoot).map { m ->
            // templateVerified：meta 未标注（原生注册表无此字段）→ null = 未验证态不谎报。
            InstalledModelUi(
                dirName = m.dirName,
                displayName = m.displayName,
                runtime = m.runtime,
                totalBytes = m.totalBytes,
                templateVerified = null,
            )
        }
    }

    override suspend fun selectedDir(): String? = io {
        prefs.getString(ModelRegistry.SELECTION_KEY)
    }

    override suspend fun writeSelected(dirName: String) = io {
        prefs.putString(ModelRegistry.SELECTION_KEY, dirName)
    }

    override suspend fun policyForModel(dirName: String): String = io {
        // 键域/值域单源 = HistoryPolicySelection（Dart llm.history_policy.model.*
        // 同构；端侧默认 ⓪ bare）。旧键域（ondevice.historyPolicy.* 驼峰）双读
        // 兜底：新键缺席且旧键合法 → 值域转换返回（无破坏性迁移，写只落新键）。
        val single = HistoryPolicySelection.readForModel(
            dirName,
            prefsReader = { prefs.getString(it) },
            device = true,
        )
        if (single != DEVICE_DEFAULT_POLICY_ID) return@io single
        val legacy = prefs.getString(LEGACY_POLICY_KEY_PREFIX + dirName) ?: return@io single
        val converted = LEGACY_VALUE_MAP[legacy] ?: return@io single
        if (RunPolicyIds.ALL.contains(converted)) converted else single
    }

    override suspend fun writePolicyForModel(dirName: String, policyId: String) = io {
        // 非法 id 拒写（存储校验白名单；禁脏键入盘）——键域单源 HistoryPolicySelection。
        if (RunPolicyIds.ALL.contains(policyId)) {
            prefs.putString(HistoryPolicySelection.keyFor(dirName), policyId)
        }
    }

    override suspend fun deleteModel(m: InstalledModelUi): Boolean = io {
        try {
            val dir = File(modelsRoot, m.dirName)
            // 目录缺席 = 无物可删 → false（不谎报成功，UI 走失败反馈诚实收口）。
            if (!dir.isDirectory) return@io false
            dir.deleteRecursively() && !dir.exists()
        } catch (e: Exception) {
            System.err.println("[DEGRADE] on-device model delete: $e")
            false
        }
    }

    override suspend fun sessionTicket(): SessionTicketUi? = io { ticketOf() }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    companion object {
        /** 旧键域前缀（ondevice.historyPolicy.* 驼峰——历史策略双域分裂收敛前的 UI 自造域，双读兜底用）。 */
        const val LEGACY_POLICY_KEY_PREFIX = "ondevice.historyPolicy."

        /** 旧值域（驼峰）→ 运行值域（下划线，Dart 单源）转换表。 */
        val LEGACY_VALUE_MAP = mapOf(
            "dropOldest" to RunPolicyIds.DROP_OLDEST,
            "anchorRecent" to RunPolicyIds.ANCHOR_RECENT,
            "rollingSummary" to RunPolicyIds.ROLLING_SUMMARY,
            "bare" to RunPolicyIds.BARE,
        )
    }
}
