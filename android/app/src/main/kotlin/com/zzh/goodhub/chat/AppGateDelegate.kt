package com.zzh.goodhub.chat

import android.content.Context
import goodhub.core.tool.GateDecision
import goodhub.core.tool.GateDelegate
import goodhub.core.tool.ToolPendingConfirmation
import com.zzh.goodhub.GatewayConsentBridge
import com.zzh.goodhub.ui.chat.GatewayConsentController

/**
 * 应用侧 L2 确认卡 GateDelegate（架构债 #29 补线；对位 Dart DialogGateDelegate +
 * NativeConsentDelegate 双路合流——语义源 lib/gateway/gateway_security.dart 尾件）：
 *
 * - **前台**（[foreground] = true 且控制器挂载）→ 应用内 Compose 确认卡
 *   [GatewayConsentController]（45s 卡内超时示明后自动拒绝）；
 * - **后台/息屏** → [GatewayConsentBridge.requestConsent] 全屏醒目呼叫
 *   （L2AlertActivity 亮屏 + 震动 + 45s 倒计时，裁决经 resolve 收口 Future）；
 * - **fail-closed 契约**：双路均 45s+5s 调用面超时兜底（TC12 双保险：卡内/Guard
 *   侧先收，此处为最外带）；异常/超时/通道不可达一律 `approved: false`——
 *   严禁静默放行、严禁悬挂等待。
 *
 * 阻塞语义：AgentLoop 执行面跑在 IO 调度器（ChatRunBridge 切 IO），本 delegate
 * 同步阻塞等裁决与 Dart Future await 同构；UI 裁决在主线程完成 Future。
 */
class AppGateDelegate(
    private val context: Context,
    /** 应用内确认卡控制器（页面层挂载渲染；null = 应用内路不可用，恒走全屏呼叫）。 */
    private val controller: GatewayConsentController?,
    /** 前台判定注入位（生产 = GoodhubApplication.resumedActivity != null；测试注入假面）。 */
    private val foreground: () -> Boolean,
) : GateDelegate {

    override fun confirm(pending: ToolPendingConfirmation): GateDecision {
        // 前台：应用内 Compose 卡（控制器自带 45s 超时自动拒绝；此处最外带兜底防悬挂）。
        val ui = controller
        if (ui != null && foreground()) {
            return try {
                ui.confirm(pending).get(GatewayConsentBridge.DEFAULT_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                GateDecision(approved = false, reason = "确认界面异常: $e")
            }
        }
        // 后台/息屏：全屏醒目呼叫（TC12），45s 卡内倒计时 + 调用面超时双保险
        // （超时摘除待决在 Bridge 内收口）。
        return GatewayConsentBridge.requestConsent(context, pending.toolName, pending.argumentsJson)
    }
}
