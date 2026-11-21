package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 设置页 · 端侧模型配置段（对位 lib/ui/sections/on_device_config_section.dart）：
 * 启用偏好（门禁覆盖）/ 驻留策略三档（P1 用户面）/ GenieX 与 LiteRT-LM 增配
 * 运行库（NPU 档，两族 × 按芯片）/ 电池优化白名单提示 / 夜间批处理开关（W6-c）。
 * 资产面（导入/选择/删除）留资源中心「端侧模型」tab（配置归设置、资产归资源中心）。
 *
 * 管理面（状态机/安装/镜像/持久化）以注入位承载（生产装配归页面壳 #7）。
 */

/** 驻留策略三档（OnDeviceResidencyStrategy 最小镜像）。 */
enum class ResidencyStrategyUi(val label: String, val description: String) {
    smart("智能", "按电量/温度/前台态裁决——低电自动收口云端"),
    always("常驻", "已装载即保持驻留（高耗，仅建议充电场景）"),
    eager("即时卸载", "会话结束即卸载释放内存（下次使用重新装载）"),
}

/** 增配运行库状态（GenieXStatus/LiteRtLmNpuStatus 最小镜像）。 */
data class RuntimeStatusUi(
    val supported: Boolean,
    val installed: Boolean,
    val installing: Boolean = false,
    val registered: Boolean = true,
    val version: String? = null,
    val arch: String,
    val sizeBytes: Long = 0,
)

/** 门禁覆盖偏好（GateOverride 最小镜像；门禁已 advisory 化只留路由偏好）。 */
data class GateOverrideUi(val preferOnDevice: Boolean)

/** 端侧配置管理面注入位。 */
interface OnDeviceConfigUiSource {
    suspend fun geniexStatus(): RuntimeStatusUi?
    suspend fun litertlmStatus(): RuntimeStatusUi?
    suspend fun installGeniex(mirrors: List<String>): Boolean
    suspend fun uninstallGeniex(): Boolean
    suspend fun installLitertlmNpu(mirrors: List<String>): Boolean
    suspend fun loadMirrors(): List<String>
    suspend fun saveMirrors(mirrors: List<String>)
    suspend fun residencyStrategy(): ResidencyStrategyUi
    suspend fun setResidencyStrategy(s: ResidencyStrategyUi)
    suspend fun readGateOverride(): GateOverrideUi?
    suspend fun writePreferOnDevice(v: Boolean)
    suspend fun nightlyBatchEnabled(): Boolean
    suspend fun setNightlyBatch(v: Boolean)
    suspend fun batteryExempt(): Boolean?
    suspend fun requestBatteryExemption(context: android.content.Context): Boolean
}

private fun sizeLabelUi(bytes: Long): String =
    if (bytes >= (1L shl 30)) "%.1fGB".format(bytes.toDouble() / (1L shl 30))
    else "${bytes shr 20}MB"

@Composable
fun OnDeviceConfigSection(onFlash: (String) -> Unit, source: OnDeviceConfigUiSource?) {
    val t = LocalConsoleTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var geniex by remember { mutableStateOf<RuntimeStatusUi?>(null) }
    var geniexPct by remember { mutableStateOf<Int?>(null) }
    var litertlm by remember { mutableStateOf<RuntimeStatusUi?>(null) }
    var litertlmPct by remember { mutableStateOf<Int?>(null) }
    var gateOverride by remember { mutableStateOf<GateOverrideUi?>(null) }
    var batteryExempt by remember { mutableStateOf<Boolean?>(null) }
    var residency by remember { mutableStateOf(ResidencyStrategyUi.smart) }
    var nightlyBatch by remember { mutableStateOf<Boolean?>(null) }
    var showMirrorEditor by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val src = source ?: return@LaunchedEffect
        geniex = runCatching { src.geniexStatus() }.getOrNull()
        litertlm = runCatching { src.litertlmStatus() }.getOrNull()
        gateOverride = runCatching { src.readGateOverride() }.getOrNull()
        batteryExempt = runCatching { src.batteryExempt() }.getOrNull()
        residency = runCatching { src.residencyStrategy() }.getOrDefault(ResidencyStrategyUi.smart)
        nightlyBatch = runCatching { src.nightlyBatchEnabled() }.getOrNull()
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "端侧模型配置",
                style = TextStyle(fontSize = Fsz.telemetry, color = t.l2Accent),
            )
            Spacer(Modifier.height(4.dp))
            if (gateOverride != null) {
                // 门禁已 advisory 化（2026-10-31 裁决）：判定只留痕不拦截，
                // 本组只剩路由偏好。
                Text(
                    text = "端侧启用偏好（用户覆盖）",
                    style = TextStyle(fontSize = Fsz.telemetry, color = t.l2Accent),
                )
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "优先使用端侧（云端可用也走端侧）",
                        modifier = Modifier.weight(1f),
                        style = TextStyle(fontSize = Fsz.note, color = t.l1Info),
                    )
                    Switch(
                        checked = gateOverride!!.preferOnDevice,
                        onCheckedChange = { v ->
                            scope.launch {
                                source?.writePreferOnDevice(v)
                                gateOverride = gateOverride?.copy(preferOnDevice = v)
                                onFlash(if (v) "已设为优先使用端侧" else "已恢复云端优先")
                            }
                        },
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
            // P1 用户面驻留策略（residency-strategy-ui）：三档分段控件
            // （对位外观段 SingleChoiceSegmentedButtonRow 形态——原 TextButton×3
            // 最小触控宽不等距，视觉上堆挤）。
            Column {
                Text(
                    text = "端侧驻留策略",
                    style = TextStyle(fontSize = Fsz.note, color = t.l1Info),
                )
                Spacer(Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ResidencyStrategyUi.entries.forEach { s ->
                        SegmentedButton(
                            selected = residency == s,
                            onClick = {
                                if (s != residency) {
                                    scope.launch {
                                        source?.setResidencyStrategy(s)
                                        residency = s
                                        onFlash("驻留策略已更新：${s.label}")
                                    }
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = s.ordinal,
                                count = ResidencyStrategyUi.entries.size,
                            ),
                        ) {
                            Text(s.label, style = TextStyle(fontSize = Fsz.note))
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = residency.description,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = Fsz.telemetrySm,
                        color = t.terminalMuted,
                    ),
                )
            }
            Spacer(Modifier.height(16.dp))
            // 运行库增配块（两族 × 按芯片，清单单源；状态未知不渲染整块）。
            geniex?.let { st ->
                val pct = geniexPct
                Column {
                    Text(
                        text = "运行库 · GenieX 引擎（高通 NPU 档）",
                        style = TextStyle(fontSize = Fsz.telemetry, color = t.l2Accent),
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (st.installing || pct != null) {
                                "下载中 $pct%（通用核心 + 芯片件 v${st.arch} 两段，断点续传）"
                            } else if (st.installed) {
                                // st.arch 本身已带 v 前缀（如 v79），此处不再拼 "v" 防双 v。
                                "已装 v${st.version}（NPU ${st.arch}）· 占用 ${sizeLabelUi(st.sizeBytes)}"
                            } else if (st.supported) {
                                "未安装——装后 GenieX 引擎可走 NPU 档（通用核心 + 本机芯片件两段自动下载）"
                            } else {
                                "本机 SoC 不支持（非骁龙 Hexagon 代际）"
                            },
                            modifier = Modifier.weight(1f),
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = Fsz.telemetrySm,
                                color = t.l1Info,
                            ),
                        )
                        if (st.installed) {
                            TextButton(onClick = {
                                scope.launch {
                                    val ok = runCatching { source?.uninstallGeniex() ?: false }.getOrDefault(false)
                                    onFlash(
                                        if (ok) "GenieX 增配已卸载（端侧 LLM 将收口云端，可随时重装）"
                                        else "GenieX 增配本就未安装"
                                    )
                                    geniex = runCatching { source?.geniexStatus() }.getOrNull()
                                }
                            }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("卸载") }
                        } else if (st.supported && !st.installing && pct == null) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        val mirrors = runCatching { source?.loadMirrors() ?: emptyList() }.getOrDefault(emptyList())
                                        val accepted = runCatching { source?.installGeniex(mirrors) ?: false }.getOrDefault(false)
                                        if (accepted) geniexPct = 0
                                        onFlash(if (accepted) "GenieX 增配安装已受理" else "GenieX 增配安装未受理（可能已在进行）")
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("安装") }
                        }
                        TextButton(
                            onClick = { showMirrorEditor = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) { Text("镜像") }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
            litertlm?.let { st ->
                val pct = litertlmPct
                Column {
                    Text(
                        text = "运行库 · LiteRT-LM 引擎（NPU 档）",
                        style = TextStyle(fontSize = Fsz.telemetry, color = t.l2Accent),
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (pct != null) {
                                "下载中 $pct%（通用核心 + 芯片件 v${st.arch} 两段，断点续传）"
                            } else if (!st.supported) {
                                "本机无 Hexagon NPU 运行库（该引擎走 GPU/云端）"
                            } else if (st.installed) {
                                // st.arch 本身已带 v 前缀（v79），不再拼 "v"。
                                "已装 ${st.arch} · 占用 ${sizeLabelUi(st.sizeBytes)}"
                            } else if (!st.registered) {
                                "清单未收录本机代际 v${st.arch}（该引擎走 GPU/云端）"
                            } else {
                                "未安装——装后 LiteRT-LM 引擎可走 NPU 档（通用核心 + 本机芯片件两段自动下载）"
                            },
                            modifier = Modifier.weight(1f),
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = Fsz.telemetrySm,
                                color = t.l1Info,
                            ),
                        )
                        if (st.supported && st.registered && !st.installed && pct == null) {
                            TextButton(onClick = {
                                scope.launch {
                                    val mirrors = runCatching { source?.loadMirrors() ?: emptyList() }.getOrDefault(emptyList())
                                    val accepted = runCatching { source?.installLitertlmNpu(mirrors) ?: false }.getOrDefault(false)
                                    if (accepted) litertlmPct = 0
                                }
                            }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("安装") }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
            // 组合关系脚注（体系说明，防「谁和谁是一组」误读）。
            Text(
                text = "两族运行库互不依赖：装哪族，哪个引擎走 NPU 档；未装的族自动走" +
                    " GPU/云端。按芯片代际取件（通用核心跨芯片复用），清单远端统一维护。",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetrySm,
                    color = t.terminalMuted,
                ),
            )
            // 电池优化白名单（S3-5 OEM 冻结防护）：未加入时提示并一键跳转。
            if (batteryExempt == false) {
                Spacer(Modifier.height(16.dp))
                // 顶部对齐——多行警示文案下按钮不再悬浮在文字中部。
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(
                        text = "⚡ 长生成保活：尚未加入电池优化白名单——厂商省电机制可能" +
                            "冻结/强杀后台 :engine 进程，中断端侧生成",
                        modifier = Modifier.weight(1f).padding(top = 4.dp),
                        style = TextStyle(fontSize = Fsz.telemetrySm, color = t.danger),
                    )
                    TextButton(
                        onClick = {
                            scope.launch {
                                val ok = runCatching { source?.requestBatteryExemption(context) ?: false }.getOrDefault(false)
                                onFlash(if (ok) "已加入电池优化白名单" else "申请弹窗已发起——请在系统弹窗确认「允许」")
                                batteryExempt = runCatching { source?.batteryExempt() }.getOrNull()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("去设置") }
                }
            }
            Spacer(Modifier.height(16.dp))
            // W6-c 夜间批处理开关——恒显（开关语义与白名单无关）。
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "夜间算力批处理",
                        style = TextStyle(fontSize = Fsz.body, color = t.l2Accent),
                    )
                    Text(
                        text = "充电且空闲时批量处理积压的端侧任务",
                        style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                    )
                }
                Switch(
                    checked = nightlyBatch ?: false,
                    onCheckedChange = { v ->
                        scope.launch {
                            source?.setNightlyBatch(v)
                            nightlyBatch = v
                        }
                    },
                )
            }
        }
    }

    // 镜像列表编辑弹卡（D3 镜像可配置化：多行文本每行一个 URL，空 = 回退默认）。
    if (showMirrorEditor) {
        var mirrorText by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            mirrorText = runCatching { source?.loadMirrors() ?: emptyList() }.getOrDefault(emptyList()).joinToString("\n")
        }
        AlertDialog(
            onDismissRequest = { showMirrorEditor = false },
            title = { Text("下载镜像（每行一个 URL，留空回退默认）") },
            text = {
                TextField(value = mirrorText, onValueChange = { mirrorText = it }, minLines = 5, maxLines = 5)
            },
            dismissButton = {
                TextButton(onClick = { showMirrorEditor = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    showMirrorEditor = false
                    val mirrors = mirrorText.split('\n')
                        .map { it.trim() }
                        .filter { it.startsWith("http") }
                    scope.launch {
                        source?.saveMirrors(mirrors)
                        onFlash(
                            if (mirrors.isEmpty()) "镜像已清空——回退内置双源默认"
                            else "镜像已保存（${mirrors.size} 个，下次安装生效）"
                        )
                    }
                }) { Text("保存") }
            },
        )
    }
}
