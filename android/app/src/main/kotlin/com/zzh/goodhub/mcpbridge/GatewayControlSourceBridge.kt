package com.zzh.goodhub.mcpbridge

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.net.wifi.WifiManager
import com.zzh.goodhub.GatewayForegroundService
import com.zzh.goodhub.ui.sections.GatewayControlSource
import java.net.NetworkInterface

/**
 * PC 网关段控制源（网关D）：设置页网关段 ↔ [GatewayServer] + FGS 保活。
 *
 * - **Token 存取**：应用沙盒 prefs（goodhub_gateway_secure）——F11 零明文留痕
 *   生产收口批换 Keystore（与 BYOK AM1 口径同批）；
 * - **LAN 地址**：NetworkInterface 枚举非回传 IPv4（wlan0 优先）；
 * - **start/stop**：FGS 保活 + 服务面启停双件（G4 生命周期契约）。
 */
class GatewayControlSourceBridge(
    private val context: Context,
    private val server: GatewayServer,
    private val defaultSourceUrl: String = "",
    /** PC 调用链装配（恒全屏呼叫路 GateDelegate；宿主装配单点）。 */
    private val startServer: (port: Int, token: String?) -> Boolean,
    private val stopServer: () -> Unit,
    private val isServerRunning: () -> Boolean,
) : GatewayControlSource {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("goodhub_gateway_secure", Context.MODE_PRIVATE)

    override suspend fun start(port: Int, token: String?) {
        val ok = startServer(port, token)
        if (!ok) throw IllegalStateException("网关服务面启动失败（端口占用或 IO 异常）")
        GatewayForegroundService.start(context)
    }

    override suspend fun stop() {
        stopServer()
        GatewayForegroundService.stop(context)
    }

    override val running: Boolean get() = isServerRunning()

    override suspend fun lanAddresses(): List<String> {
        val out = mutableListOf<String>()
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .forEach { nif ->
                nif.inetAddresses.asSequence()
                    .filter { addr -> !addr.isLoopbackAddress && addr.address.size == 4 }
                    .forEach { out.add("${nif.name}:${server.boundPort.takeIf { it > 0 } ?: 8766} → ${it.hostAddress}") }
            }
        return out.sortedBy { if (it.startsWith("wlan0")) 0 else 1 }
    }

    override suspend fun batteryExempt(): Boolean? {
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    override suspend fun requestBatteryExemption(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(context.packageName)) return true
        return runCatching {
            context.startActivity(
                android.content.Intent(
                    "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    // —— 配对 Token 安全存取（F11 收口批换 Keystore）——

    override suspend fun readToken(context: Context): String? =
        prefs.getString(PREF_TOKEN, null)

    override suspend fun writeToken(context: Context, token: String) {
        prefs.edit().putString(PREF_TOKEN, token).apply()
    }

    companion object {
        private const val PREF_TOKEN = "gateway.pairingToken"
    }
}
