package com.zzh.goodhub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import goodhub.core.tool.GateDecision
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/// 网关 L2 醒目呼叫通道（TC12）：原生发高优先级全屏通知（FULL_SCREEN_INTENT）
/// 拉起 [L2AlertActivity]；用户决定后经 [resolve] 收口。
///
/// 架构债 #29 补线（2026-11-20）：pending Future 登记面补齐——[requestConsent]
/// 阻塞等待裁决并返回 GateDecision（后台/息屏路径的 GateDelegate 消费面），
/// [resolve] 由确认卡裁决终态完成对应 Future（原 P5｜4 改写只留 logcat 留痕，
/// 裁决无人消费 = requestConsent 全仓零调用方的根因之一）。
///
/// 每个请求分配独立 reqId，支持并发 L2 互不串扰；调用面超时经 [drop] 摘除
/// 待决防悬挂（此后到达的裁决为孤儿 no-op，安全侧不静默补裁决）。
object GatewayConsentBridge {

    const val EXTRA_REQ_ID = "req_id"
    const val EXTRA_TOOL = "tool"
    const val EXTRA_ARGS = "args"
    private const val TAG = "GatewayConsent"
    private const val CHANNEL_ID = "goodhub_consent"

    /** reqId → 裁决 Future（GateDelegate 阻塞等待面）。 */
    private val pending = ConcurrentHashMap<Int, CompletableFuture<GateDecision>>()

    /// 后台/息屏 L2 确认入口（GateDelegate 全屏呼叫路径）：发高优先级全屏通知
    /// 拉起 [L2AlertActivity]，阻塞等待裁决；超时/异常主动拒绝并摘除待决
    /// （TC12：PC 立即停转不悬挂，fail-closed 恒 approved:false）。
    fun requestConsent(
        context: Context,
        toolName: String,
        argumentsJson: String,
        waitMs: Long = DEFAULT_WAIT_MS,
    ): GateDecision {
        val (id, future) = requestConsentAsync(context, toolName, argumentsJson)
        return try {
            future.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            drop(id)
            GateDecision(approved = false, reason = "确认超时或界面异常（45s 主动拒绝，TC12）: ${e.message}")
        }
    }

    /// 异步登记面（测试/扩展注入）：返回 reqId 与裁决 Future，等待策略归调用方。
    fun requestConsentAsync(
        context: Context,
        toolName: String,
        argumentsJson: String,
    ): Pair<Int, CompletableFuture<GateDecision>> {
        val id = System.currentTimeMillis().toInt()
        val future = CompletableFuture<GateDecision>()
        pending[id] = future
        Log.d(TAG, "L2 请求登记 reqId=$id tool=$toolName pending=${pending.size}")
        postConsentNotification(context, id, toolName, argumentsJson)
        return id to future
    }

    /// 由 [L2AlertActivity] 调用：完成某个待决请求的裁决收口（原生确认卡消费）。
    fun resolve(reqId: Int, approved: Boolean, remember: Boolean, reason: String?) {
        Log.d(TAG, "L2 裁决收口 reqId=$reqId approved=$approved remember=$remember reason=$reason")
        val future = pending.remove(reqId)
        if (future == null) {
            Log.w(TAG, "L2 孤儿裁决 reqId=$reqId（无待决面，已忽略）")
            return
        }
        future.complete(
            GateDecision(approved = approved, reason = reason, rememberSession = remember),
        )
    }

    /// 调用面超时兜底：摘除待决防悬挂（TC12 调用侧主动拒绝）。
    fun drop(reqId: Int) {
        pending.remove(reqId)
    }

    private fun postConsentNotification(context: Context, id: Int, tool: String, args: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "PC 远程确认", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val intent = Intent(context, L2AlertActivity::class.java).apply {
            putExtra(EXTRA_REQ_ID, id)
            putExtra(EXTRA_TOOL, tool)
            putExtra(EXTRA_ARGS, args)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        @Suppress("DEPRECATION")
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(context.applicationInfo.icon)
            .setContentTitle("PC 远程调用确认（L2 写操作）")
            .setContentText("工具：$tool —— 请在手机上确认")
            .setPriority(Notification.PRIORITY_MAX)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()
        nm.notify(id, notification)
    }

    /// 调用面最外带等待缺省（卡内/Guard 45s 先收，+5s 收尾余量）。
    const val DEFAULT_WAIT_MS = 50_000L
}
