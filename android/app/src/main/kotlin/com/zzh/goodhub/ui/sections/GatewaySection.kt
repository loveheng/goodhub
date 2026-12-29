package com.zzh.goodhub.ui.sections

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页 · PC 远程网关段（对位 lib/ui/sections/gateway_section.dart）：
 * :8766 起停、配对 Token（安全存储）、电池优化白名单、局域网暴露风险文案全自持。
 *
 * 迁移语义原样保留（含测试锚点 Key）：
 * - 网关是全局单例，段离开组合 **不停服**（起停是用户显式动作）；
 * - Token 在起服时落盘——改 Token 须关再开才生效；
 * - 起服含端口绑定（非瞬时），期间禁重复触发。
 *
 * 控制面（起停/电池/Token 安全存储/Token 决策）以注入位承载（生产装配归
 * 页面壳 #7；测试替换口径与 Dart 侧同构）。
 */

/** 网关默认端口（与 Dart kGatewayDefaultPort 同值）。 */
const val GATEWAY_DEFAULT_PORT = 8766

/** 配对 Token 存储键（F11：值迁移至 SecureKeyValue；键名沿用）。 */
const val K_TOKEN_KEY = "gateway.token"

/** prefs 键：Token 鉴权模式（auto = 留空则自动生成 / open = 显式免鉴权）。 */
const val K_TOKEN_AUTH_MODE_KEY = "gateway.token.authMode"
private const val AUTH_MODE_AUTO = "auto"
private const val AUTH_MODE_OPEN = "open"

/** 网关控制面注入位（生产装配接 gateway_control 对位件；测试替换不真绑端口）。 */
interface GatewayControlSource {
    suspend fun start(port: Int, token: String?)
    suspend fun stop()
    val running: Boolean
    suspend fun lanAddresses(): List<String>
    /** 电池优化白名单状态（true = 已加入 / false = 未加入 / null = 未知未查）。 */
    suspend fun batteryExempt(): Boolean?
    /** 跳系统申请电池优化白名单。 */
    suspend fun requestBatteryExemption(context: Context): Boolean
    /** 配对 Token 安全存取（F11：Bearer Token 零明文留痕）。 */
    suspend fun readToken(context: Context): String?
    suspend fun writeToken(context: Context, token: String)
    /** Token 决策（纯函数对位 resolveGatewayToken）：输入有值用之；空且自动开 → 生成。 */
    fun resolveToken(input: String, autoGenerate: Boolean): String =
        if (input.isNotBlank()) input.trim()
        else if (autoGenerate) (1..32).map { "0123456789abcdef".random() }.joinToString("")
        else ""
}

/** 段 widget：注入 [onFlash]（页面级 toast 口径）与 [source]（控制面）。 */
@Composable
fun GatewaySection(onFlash: (String) -> Unit, source: GatewayControlSource?) {
    val t = LocalConsoleTokens.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var gwRunning by remember { mutableStateOf(false) }
    var gwLanAddrs by remember { mutableStateOf<List<String>>(emptyList()) }
    var gwToken by remember { mutableStateOf("") }
    var gwBusy by remember { mutableStateOf(false) } // 起停中：禁重复触发
    var autoToken by remember { mutableStateOf(true) }
    var tokenVisible by remember { mutableStateOf(false) }
    var batteryExempt by remember { mutableStateOf<Boolean?>(null) }

    // 段自持初始化（不再由页面编排）：只读当前起停态与持久化 Token。
    LaunchedEffect(Unit) {
        runCatching {
            gwToken = source?.readToken(context) ?: ""
            val prefs = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
            autoToken = prefs.getString(K_TOKEN_AUTH_MODE_KEY, null) != AUTH_MODE_OPEN
            gwRunning = source?.running ?: false
            gwLanAddrs = if (gwRunning) source?.lanAddresses() ?: emptyList() else emptyList()
            batteryExempt = runCatching { source?.batteryExempt() }.getOrNull()
        } // 状态读取失败按未运行（DEGRADE 口径）
    }

    fun copyToken() {
        val token = gwToken.trim()
        if (token.isEmpty()) {
            onFlash("当前无 Token——先「重新生成」或手动填写")
            return
        }
        clipboard.setText(AnnotatedString(token))
        onFlash("✓ 已复制配对 Token（PC 端填入 Authorization: Bearer）")
    }

    // 起停 PC 远程网关（:8766）。Token 在起服时落盘——改 Token 须关再开才生效。
    fun toggleGateway(value: Boolean) {
        gwBusy = true
        scope.launch {
            runCatching {
                if (value) {
                    // Token 决策（纯函数）：输入有值 → 用户值；空且自动开 → 生成新 Token；
                    // 空且自动关 → 免鉴权（用户显式选择，B14 强制绑 127.0.0.1）。
                    val token = source?.resolveToken(gwToken, autoToken) ?: ""
                    if (token != gwToken.trim()) {
                        gwToken = token
                        tokenVisible = true // 自动生成的 Token 立即可见——用户要复制到 PC 端
                    }
                    source?.writeToken(context, token)
                    context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                        .edit().putString(K_TOKEN_AUTH_MODE_KEY, if (autoToken) AUTH_MODE_AUTO else AUTH_MODE_OPEN).apply()
                    source?.start(GATEWAY_DEFAULT_PORT, token.ifEmpty { null })
                } else {
                    source?.stop()
                }
            }.onFailure { e ->
                onFlash("⚠ 网关${if (value) "起服" else "停服"}失败：${e.message}")
            }
            gwRunning = source?.running ?: false
            gwLanAddrs = if (gwRunning) runCatching { source?.lanAddresses() ?: emptyList() }.getOrDefault(emptyList()) else emptyList()
            gwBusy = false
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "PC 远程网关",
                style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.zzh.goodhub.ui.primitives.MiniSwitch(
                    checked = gwRunning,
                    onCheckedChange = { if (!gwBusy) toggleGateway(it) },
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "暴露 :$GATEWAY_DEFAULT_PORT（Streamable HTTP）",
                        style = TextStyle(fontSize = Fsz.body),
                    )
                    Text(
                        text = if (gwRunning) {
                            if (!autoToken && gwToken.trim().isEmpty()) {
                                // B14（拍板①）：免鉴权 = 强制绑 127.0.0.1——LAN 地址
                                // 不可达，展示回环 + ADB 转发路径（防「连不上」困惑）。
                                "运行中（免鉴权·仅本机可达）——PC 经 ADB 转发连接：adb forward " +
                                    "tcp:$GATEWAY_DEFAULT_PORT tcp:$GATEWAY_DEFAULT_PORT 后配 " +
                                    "http://127.0.0.1:$GATEWAY_DEFAULT_PORT/mcp"
                            } else {
                                "运行中——PC 配置：" +
                                    (gwLanAddrs.ifEmpty { listOf("http://<手机IP>") }.joinToString(" 或 ") { "http://$it" }) +
                                    ":$GATEWAY_DEFAULT_PORT/mcp（ADB 场景 127.0.0.1:$GATEWAY_DEFAULT_PORT）"
                            }
                        } else {
                            "关闭——开启后 PC 经 Streamable HTTP 调用手机内全部服务"
                        },
                        style = TextStyle(fontSize = Fsz.telemetrySm),
                    )
                }
            }
            TextField(
                value = gwToken,
                onValueChange = { gwToken = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = if (tokenVisible) {
                    androidx.compose.ui.text.input.VisualTransformation.None
                } else {
                    androidx.compose.ui.text.input.PasswordVisualTransformation()
                },
                label = { Text("配对 Token（PC 端填入，请求头 Authorization: Bearer）") },
                trailingIcon = {
                    Row {
                        IconButton(onClick = { tokenVisible = !tokenVisible }) {
                            Icon(
                                imageVector = if (tokenVisible) {
                                    Icons.Filled.VisibilityOff
                                } else {
                                    Icons.Filled.Visibility
                                },
                                contentDescription = if (tokenVisible) "隐藏" else "显示",
                            )
                        }
                        IconButton(onClick = ::copyToken) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "复制")
                        }
                    }
                },
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = autoToken, onCheckedChange = { autoToken = it })
                Text(
                    text = "自动生成配对 Token（默认开；关闭且留空 = 免鉴权，仅建议 ADB 转发）",
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontSize = Fsz.telemetrySm),
                )
                TextButton(onClick = {
                    // 重新生成配对 Token（落盘 + 回填 + 立即可见；需重启网关生效）。
                    val token = source?.resolveToken("", autoGenerate = true) ?: ""
                    gwToken = token
                    tokenVisible = true
                    scope.launch {
                        runCatching { source?.writeToken(context, token) }
                        context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                            .edit().putString(K_TOKEN_AUTH_MODE_KEY, AUTH_MODE_AUTO).apply()
                    }
                    onFlash("已生成新配对 Token——复制给 PC 端；重启网关（关→开）后生效")
                }) {
                    Text("重新生成")
                }
            }
            if (batteryExempt != true) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "⚡ 息屏保活：尚未加入电池优化白名单——息屏后系统可能限网，" +
                            "PC 侧会表现为「过段时间连接掉了」",
                        modifier = Modifier.weight(1f),
                        style = TextStyle(fontSize = Fsz.telemetrySm, color = t.danger),
                    )
                    TextButton(onClick = {
                        // 跳系统申请电池优化白名单（息屏保活的关键一步）。
                        scope.launch {
                            val ok = runCatching { source?.requestBatteryExemption(context) ?: false }.getOrDefault(false)
                            if (ok) {
                                batteryExempt = true
                                onFlash("✓ 已加入电池优化白名单（息屏不再被限网）")
                            } else {
                                onFlash("已跳系统设置——请在弹窗中点「允许」后返回")
                            }
                        }
                    }) {
                        Text("去设置")
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "⚠ 开启后同一局域网的 PC 可经 :$GATEWAY_DEFAULT_PORT 调用本机全部服务。默认自动生成" +
                    "配对 Token（PC 端须填入）；仅用 ADB 转发时可关闭「自动生成」免鉴权。" +
                    "改 Token 需关闭后再开启才生效。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.danger),
            )
        }
    }
}
