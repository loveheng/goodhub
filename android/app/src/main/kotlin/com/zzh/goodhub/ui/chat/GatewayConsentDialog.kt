package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tool.GateDecision
import goodhub.core.tool.ToolPendingConfirmation
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import java.util.concurrent.CompletableFuture

/**
 * 网关 L2 确认卡的 Compose 弹层实现（对位 lib/ui/gateway_consent_dialog.dart，
 * arch-hardening ①：从 gateway 域迁入窗口层）。
 *
 * 语义（TC12）：45s 超时自动拒绝（delegate 超时收 UI，guard 超时回包，双保险）；
 * 弹窗桥未挂载（应用不在前台 / headless）= 无确认界面，**fail-closed 恒拒绝**
 * （reason = `headless_no_ui_prompt`），严禁悬挂等待。
 */

/** 网关同意超时（kGatewayConsentTimeout 对位 = 45s；安全层另有同限兜底）。 */
const val GATEWAY_CONSENT_TIMEOUT_MS = 45_000L

/**
 * 网关同意状态槽（页面层持有）：[confirm] 挂起至用户裁决；45s 超时先在卡内
 * 示明「已超时自动拒绝」2s 后回包——弹窗无声消失路径由此闭合。
 * 宿主未挂载（headless）= 调用面直接回 fail-closed，不经本槽等待。
 */
class GatewayConsentController {

    /** 待决确认（null = 无弹层；非 null = 页面层渲染 [GatewayConsentDialog]）。 */
    var pending by mutableStateOf<ToolPendingConfirmation?>(null)
        private set

    /** 卡内超时示明标志（页面层据此渲染「已超时，将自动拒绝并关闭」）。 */
    var timedOut by mutableStateOf(false)
        private set

    private var future: CompletableFuture<GateDecision>? = null

    /** 挂起等待用户裁决（45s 超时自动拒绝；调用面负责挂载判断与 fail-closed）。 */
    fun confirm(target: ToolPendingConfirmation): CompletableFuture<GateDecision> {
        val f = CompletableFuture<GateDecision>()
        pending = target
        future = f
        // 45s 超时示明 → 2s 后回包（delegate 超时收 UI；guard 超时另有同限兜底）。
        val deadline = System.currentTimeMillis() + GATEWAY_CONSENT_TIMEOUT_MS
        java.util.concurrent.Executors.newSingleThreadExecutor().execute {
            while (System.currentTimeMillis() < deadline && !f.isDone) {
                Thread.sleep(200)
            }
            if (!f.isDone) {
                timedOut = true // 先示明原因（卡面重建），2s 后收口
                Thread.sleep(2_000)
                pending = null // 收口同步摘卡（bug 修复：原只 complete Future，卡面永挂「已超时」）
                f.complete(GateDecision(approved = false, reason = "确认超时（45s）"))
            }
        }
        return f
    }

    /** 用户裁决回填（弹卡按钮回调）。 */
    fun decide(decision: GateDecision) {
        pending = null
        timedOut = false
        future?.complete(decision)
        future = null
    }
}

/** 手机屏 L2 确认卡卡面（TC12；标题/工具名/参数/记住勾选均带固定文案，便于测试断言）。 */
@Composable
fun GatewayConsentDialog(
    pending: ToolPendingConfirmation,
    controller: GatewayConsentController,
) {
    val t = LocalConsoleTokens.current
    var rememberSession by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { /* barrierDismissible=false 对位：点外部不裁决 */ },
        title = { Text("PC 远程调用确认（L2 写操作）") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (controller.timedOut) {
                    Text("已超时，将自动拒绝并关闭", style = TextStyle(color = t.danger))
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    text = "工具：${pending.toolName}",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.height(8.dp))
                Text("参数：")
                Text(
                    text = pending.argumentsJson,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.microSm),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberSession, onCheckedChange = { rememberSession = it })
                    Text("本网关会话记住该工具", modifier = Modifier.padding(start = 4.dp))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { controller.decide(GateDecision(approved = false, reason = "用户拒绝")) }) {
                Text("拒绝")
            }
        },
        confirmButton = {
            Button(onClick = { controller.decide(GateDecision(approved = true, rememberSession = rememberSession)) }) {
                Text("批准")
            }
        },
    )
}
