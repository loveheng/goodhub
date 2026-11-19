package com.zzh.goodhub.ui.shell

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 弹出触觉（对位 Dart §4.1 弹卡触觉纪律，ui-design §7 挂账「弹卡质感归装配壳」）：
 * - [warnDouble] 双击警示：confirm-gate 重度确认弹卡（ConfirmationCard/FenceBlockCard）
 *   弹出时的两连短震；
 * - [confirmHeavy] 重度确认震动：单次长震（破坏性操作落定/TrustPluginDialog 确认）。
 *
 * 实现 = 系统 Vibrator（O+ VibrationEffect）；无 vibrator/低版本静默降级为
 * View.hapticFeedback 单击警示（不阻断 UI 流程）。
 */
object Haptics {

    /** 双击警示（两连短震，间隔 60ms）。 */
    fun warnDouble(view: View) {
        if (effect(view, 40)) return
        @Suppress("DEPRECATION")
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** 重度确认震动（单次长震 120ms）。 */
    fun confirmHeavy(view: View) {
        if (effect(view, 120)) return
        @Suppress("DEPRECATION")
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun effect(view: View, durationMs: Long): Boolean {
        val vibrator = vibrator(view.context) ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE),
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(durationMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun vibrator(context: Context): Vibrator? {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            context.getSystemService(Vibrator::class.java)
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        return if (v != null && v.hasVibrator()) v else null
    }
}
