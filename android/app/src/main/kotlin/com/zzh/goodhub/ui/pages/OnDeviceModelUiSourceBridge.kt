package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.ModelRegistry
import com.zzh.goodhub.mcpbridge.SharedPreferencesMirror
import com.zzh.goodhub.ui.sections.DEVICE_DEFAULT_POLICY_ID
import com.zzh.goodhub.ui.sections.HistoryPolicyIds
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
        val raw = prefs.getString(policyKeyFor(dirName))
        // 非法 id / 未设置 → 段默认（Dart HistoryPolicySelection.readForModel 同语义）。
        if (raw != null && HistoryPolicyIds.isValid(raw)) raw else DEVICE_DEFAULT_POLICY_ID
    }

    override suspend fun writePolicyForModel(dirName: String, policyId: String) = io {
        // 非法 id 拒写（存储校验白名单；禁脏键入盘）。
        if (HistoryPolicyIds.isValid(policyId)) {
            prefs.putString(policyKeyFor(dirName), policyId)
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
        /** 单模型历史策略偏好键（锚点 = dirName，身份 SSOT；Dart keyFor 同构）。 */
        fun policyKeyFor(dirName: String): String = "ondevice.historyPolicy.$dirName"
    }
}
