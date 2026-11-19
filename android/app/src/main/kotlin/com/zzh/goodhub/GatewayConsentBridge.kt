package com.zzh.goodhub

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.util.Log

/// 网关 L2 醒目呼叫通道（TC12）：原生发高优先级全屏通知（FULL_SCREEN_INTENT）
/// 拉起 [L2AlertActivity]；用户决定后经 [resolve] 收口（P5｜4 宿主类退役改写：
/// 原 MethodChannel↔Dart Future 通道随 Flutter 宿主摘除，裁决收口改由原生
/// 确认卡直接消费——见 ui/chat GatewayConsentDialog/TrackConfirm）。
///
/// 每个请求分配独立 reqId，支持 PC 并发 L2（背压 max 4）互不串扰。
object GatewayConsentBridge {

    const val EXTRA_REQ_ID = "req_id"
    const val EXTRA_TOOL = "tool"
    const val EXTRA_ARGS = "args"
    private const val TAG = "GatewayConsent"
    private const val CHANNEL_ID = "goodhub_consent"

    private lateinit var activity: Activity

    /// 原生直调入口（P5｜4 改写）：发高优先级全屏通知拉起 [L2AlertActivity]。
    fun requestConsent(activity: Activity, toolName: String, argumentsJson: String): Int {
        this.activity = activity
        val id = System.currentTimeMillis().toInt()
        postConsentNotification(id, toolName, argumentsJson)
        return id
    }

    /// 由 [L2AlertActivity] 调用：完成某个待决请求的裁决收口（原生确认卡消费）。
    fun resolve(reqId: Int, approved: Boolean, remember: Boolean, reason: String?) {
        // P5｜4 改写：原 MethodChannel.Result 回投 Dart Future 已随宿主摘除；
        // 裁决终态由确认卡原生面（TrackConfirm/ChatRunDeps 编排桥）消费。
        Log.d(TAG, "L2 裁决收口 reqId=$reqId approved=$approved remember=$remember reason=$reason")
    }

    private fun postConsentNotification(id: Int, tool: String, args: String) {
        val nm = activity.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "PC 远程确认", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val intent = Intent(activity, L2AlertActivity::class.java).apply {
            putExtra(EXTRA_REQ_ID, id)
            putExtra(EXTRA_TOOL, tool)
            putExtra(EXTRA_ARGS, args)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            activity,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        @Suppress("DEPRECATION")
        val notification = Notification.Builder(activity, CHANNEL_ID)
            .setSmallIcon(activity.applicationInfo.icon)
            .setContentTitle("PC 远程调用确认（L2 写操作）")
            .setContentText("工具：$tool —— 请在手机上确认")
            .setPriority(Notification.PRIORITY_MAX)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()
        nm.notify(id, notification)
    }
}
