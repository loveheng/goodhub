package com.zzh.goodhub.mcpbridge

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.zzh.goodhub.engine.GenieXInstaller
import com.zzh.goodhub.engine.GenieXRuntime
import com.zzh.goodhub.engine.LiteRtLmNpuInstaller
import com.zzh.goodhub.engine.ResidencyPolicy
import com.zzh.goodhub.ui.sections.GateOverrideUi
import com.zzh.goodhub.ui.sections.OnDeviceConfigUiSource
import com.zzh.goodhub.ui.sections.ResidencyStrategyUi
import com.zzh.goodhub.ui.sections.RuntimeStatusUi

/**
 * 端侧配置真数据源适配器（引擎接线批）：两个安装器真面（GenieXInstaller /
 * LiteRtLmNpuInstaller）+ 驻留/门控/夜间批 prefs 面。
 *
 * - **驻留策略 prefs 键 `ondevice.residency`（存 Engine Strategy 名）**：
 *   initEngine Bundle 管线（KEY_RESIDENCY_STRATEGY 注入）随引擎客户端接线批
 *   落位——本件先落真存储，段面切档即持久；
 * - uninstallGeniex：runtimeDir + marker 清除（:engine 在途装载时文件占用
 *   可能致部分失败，按实然返回）。
 */
class OnDeviceConfigUiSourceBridge(
    private val context: Context,
    private val prefs: SharedPreferencesMirror,
    /** 驻留策略切档重放钩子（引擎客户端接线批）：切档落盘后即时重放 initEngine
     *  （Bundle 管线 KEY_RESIDENCY_STRATEGY 注入单源；未连接 = 随下次握手生效）。 */
    private val onResidencyChanged: (() -> Unit)? = null,
) : OnDeviceConfigUiSource {

    // —— 运行库状态 ——

    override suspend fun geniexStatus(): RuntimeStatusUi? {
        val arch = GenieXRuntime.hexagonArch() ?: return null
        val installed = GenieXRuntime.installed(context)
        val size = GenieXRuntime.runtimeDir(context).walkTopDown()
            .filter { it.isFile }.sumOf { it.length() }
        return RuntimeStatusUi(
            supported = true,
            installed = installed,
            registered = true,
            version = GenieXInstaller.VERSION,
            arch = "v$arch",
            sizeBytes = size,
        )
    }

    override suspend fun litertlmStatus(): RuntimeStatusUi? {
        val map = LiteRtLmNpuInstaller.statusMap(context) ?: return null
        return RuntimeStatusUi(
            supported = map["supported"] == true,
            installed = map["installed"] == true,
            installing = map["installing"] == true,
            registered = map["registered"] == true,
            version = map["version"] as? String,
            arch = (map["arch"] as? Int)?.let { "v$it" } ?: "—",
            sizeBytes = (map["sizeBytes"] as? Number)?.toLong() ?: 0L,
        )
    }

    override suspend fun installGeniex(mirrors: List<String>): Boolean =
        GenieXInstaller.install(context, mirrors, onProgress = {})

    override suspend fun uninstallGeniex(): Boolean {
        val rt = GenieXRuntime.runtimeDir(context)
        val marker = GenieXRuntime.markerFile(context)
        val wasInstalled = GenieXRuntime.installed(context)
        rt.deleteRecursively()
        marker.delete()
        return wasInstalled && !GenieXRuntime.installed(context)
    }

    override suspend fun installLitertlmNpu(mirrors: List<String>): Boolean =
        LiteRtLmNpuInstaller.install(context, mirrors, onProgress = {})

    // —— 镜像源 ——

    override suspend fun loadMirrors(): List<String> =
        prefs.getString(KEY_MIRRORS)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    override suspend fun saveMirrors(mirrors: List<String>) {
        if (mirrors.isEmpty()) prefs.remove(KEY_MIRRORS)
        else prefs.putString(KEY_MIRRORS, mirrors.joinToString("\n"))
    }

    // —— 驻留策略（UI 三档 ↔ 引擎 Strategy 映射）——

    override suspend fun residencyStrategy(): ResidencyStrategyUi =
        strategyFromRaw(prefs.getString(KEY_RESIDENCY))

    override suspend fun setResidencyStrategy(s: ResidencyStrategyUi) {
        prefs.putString(KEY_RESIDENCY, s.toEngine().name)
        onResidencyChanged?.invoke()
    }

    private fun strategyFromRaw(raw: String?): ResidencyStrategyUi = when (
        raw?.let { runCatching { ResidencyPolicy.Strategy.valueOf(it) }.getOrNull() }
    ) {
        ResidencyPolicy.Strategy.extended -> ResidencyStrategyUi.always
        ResidencyPolicy.Strategy.frugal -> ResidencyStrategyUi.eager
        else -> ResidencyStrategyUi.smart
    }

    private fun ResidencyStrategyUi.toEngine(): ResidencyPolicy.Strategy = when (this) {
        ResidencyStrategyUi.always -> ResidencyPolicy.Strategy.extended
        ResidencyStrategyUi.eager -> ResidencyPolicy.Strategy.frugal
        ResidencyStrategyUi.smart -> ResidencyPolicy.Strategy.smart
    }

    // —— 门控覆盖 / 夜间批 ——

    override suspend fun readGateOverride(): GateOverrideUi? =
        prefs.getString(KEY_PREFER_ON_DEVICE)?.let { GateOverrideUi(preferOnDevice = it == "true") }

    override suspend fun writePreferOnDevice(v: Boolean) {
        prefs.putString(KEY_PREFER_ON_DEVICE, v.toString())
    }

    override suspend fun nightlyBatchEnabled(): Boolean =
        prefs.getString(KEY_NIGHTLY_BATCH) == "true"

    override suspend fun setNightlyBatch(v: Boolean) {
        prefs.putString(KEY_NIGHTLY_BATCH, v.toString())
    }

    // —— 电池优化白名单 ——

    override suspend fun batteryExempt(): Boolean? {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    override suspend fun requestBatteryExemption(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(context.packageName)) return true
        return runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val KEY_MIRRORS = "ondevice.mirrors"
        private const val KEY_RESIDENCY = "ondevice.residency"
        private const val KEY_PREFER_ON_DEVICE = "ondevice.preferOnDevice"
        private const val KEY_NIGHTLY_BATCH = "ondevice.nightlyBatch"
    }
}
