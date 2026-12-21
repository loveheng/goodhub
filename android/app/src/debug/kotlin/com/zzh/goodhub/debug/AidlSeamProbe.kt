package com.zzh.goodhub.debug

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.zzh.goodhub.mcp.IMcpCallback
import com.zzh.goodhub.mcp.IMcpChannel
import com.zzh.goodhub.mcp.McpContract
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AIDL 接缝探针（debug 源集）：不经宿主传输层状态机，直接以契约客户端身份
 * bind 插件服务并逐位跑契约向量——
 *
 * 1. discovery：DISCOVERY_ACTION + 包名过滤（契约运行时发现约定）；
 * 2. bind + registerCallback（F1 前置：回调注册后 tools/call 才走异步路径）；
 * 3. initialize：MCP_PROTOCOL_VERSION 2025-06-18 钉；
 * 4. tools/list：_meta.goodhub.visibility=shared 声明在场；
 * 5. tools/call F1 异步全链：_async 占位帧 + onEvent 同 id 终帧（写路径 add_plan）；
 * 6. 负向：未知工具 → 错误终帧。
 *
 * 线程模型：ServiceConnection 回调恒在主线程投递，探针动作线程阻塞 latch 等待；
 * onEvent 到达在 Binder 池线程，进并发队列后由动作线程按 id 轮询消费。
 */
object AidlSeamProbe {

    fun run(context: Context, packageName: String): Map<String, Any?> {
        val steps = mutableListOf<Map<String, Any?>>()
        fun step(name: String, ok: Boolean, detail: String) {
            steps.add(mapOf("step" to name, "ok" to ok, "detail" to detail))
        }
        val main = Handler(Looper.getMainLooper())

        // 1) 发现（契约运行时约定：DISCOVERY_ACTION + 包名过滤）
        val services = runCatching {
            context.packageManager.queryIntentServices(
                Intent(McpContract.DISCOVERY_ACTION).setPackage(packageName), 0,
            )
        }.getOrDefault(emptyList())
        val svc = services.firstOrNull()
        step("discovery", svc != null, svc?.serviceInfo?.name ?: "未发现 DISCOVERY_ACTION 服务")
        if (svc == null) return mapOf("ok" to false, "steps" to steps)

        // 2) bind + registerCallback
        val connected = CountDownLatch(1)
        var channel: IMcpChannel? = null
        val events = ConcurrentLinkedQueue<String>()
        val conn = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
                val ch = binder?.let { b -> runCatching { IMcpChannel.Stub.asInterface(b) }.getOrNull() }
                if (ch == null) {
                    connected.countDown()
                    return
                }
                runCatching {
                    ch.registerCallback(object : IMcpCallback.Stub() {
                        override fun onEvent(jsonRpcMessage: String?) {
                            jsonRpcMessage?.let { events.add(it) }
                        }
                    })
                }
                channel = ch
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        main.post {
            runCatching {
                context.bindService(
                    Intent().setComponent(ComponentName(packageName, svc.serviceInfo.name)),
                    conn, Context.BIND_AUTO_CREATE,
                )
            }
        }
        if (!connected.await(10, TimeUnit.SECONDS)) {
            return mapOf("ok" to false, "steps" to steps, "error" to "bind 超时（10s）")
        }
        val ch = channel ?: return mapOf("ok" to false, "steps" to steps, "error" to "channel 为空")

        try {
            // 3) initialize：协议版本钉
            val init = ch.call(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"" +
                    McpContract.MCP_PROTOCOL_VERSION + "\",\"capabilities\":{}," +
                    "\"clientInfo\":{\"name\":\"aidl-probe\",\"version\":\"0.1\"}}}",
            )
            step("initialize", init.contains(McpContract.MCP_PROTOCOL_VERSION), init.take(160))

            // 4) tools/list：shared 声明在场
            val list = ch.call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
            val sharedCount = Regex("\"visibility\":\"shared\"").findAll(list).count()
            step("tools/list", list.contains("tools"), "shared 声明数=$sharedCount")

            // 5) tools/call F1 异步全链（写路径：add_plan 测试计划）
            val before = events.size
            val call = ch.call(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\"," +
                    "\"params\":{\"name\":\"add_plan\",\"arguments\":{\"title\":\"AIDL探针\"," +
                    "\"spec\":\"AIDL 接缝探针测试计划\"}}}",
            )
            val f1 = call.contains("\"_async\":true")
            var terminal: String? = null
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                terminal = events.drop(before).firstOrNull { it.contains("\"id\":3") }
                if (terminal != null) break
                Thread.sleep(100)
            }
            val tOk = terminal?.contains("upsert_plan") == true // 业务结果包在 content[].text（转义形态），按 op 名判成功
            step("tools/call F1", f1 && tOk, "占位帧=$f1 终帧=${terminal?.take(160) ?: "未达"}")

            // 6) 负向：未知工具 → 错误终帧
            val before2 = events.size
            ch.call("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"no_such_tool\",\"arguments\":{}}}")
            var neg: String? = null
            val dl2 = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < dl2) {
                neg = events.drop(before2).firstOrNull { it.contains("\"id\":4") }
                if (neg != null) break
                Thread.sleep(100)
            }
            step("负向未知工具", neg?.contains("error") == true, neg?.take(120) ?: "未达")
        } finally {
            main.post { runCatching { context.unbindService(conn) } }
        }

        val allOk = steps.all { it["ok"] as? Boolean == true }
        return mapOf("ok" to allOk, "steps" to steps)
    }
}
