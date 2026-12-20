package com.zzh.goodhub.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import com.zzh.goodhub.EngineStatus
import com.zzh.goodhub.IOnDeviceEngineListener
import com.zzh.goodhub.IOnDeviceEngineService
import com.zzh.goodhub.EngineService
import java.io.FileInputStream

/**
 * 端侧引擎客户端（引擎客户端接线批，旧 Flutter 桥 EngineServiceBridge 的纯
 * Kotlin 对位）：主进程对 `:engine` 的唯一绑定 owner + **initEngine Bundle
 * 管线（KEY_RESIDENCY_STRATEGY 注入单源）**。
 *
 * 旧桥实证修复全量随迁（防回归重踩）：
 * - **绑定上下文统一 applicationContext**（zombie 绑定死锁根治：ServiceDispatcher
 *   按 (Context, connection) 键控，Activity context 重建后配对变化 → 泄漏）；
 * - **bind 幂等判据 = 活引擎在位**（非「是否发起过绑定」——断连后 AMS 自动重启
 *   退避可达 ~11min，必须即时重发 bindService；连接对象缓存复用，Android 按
 *   同 (Context, connection) 复用 ServiceDispatcher，不产生第二套回调）；
 * - **禁加 BIND_ABOVE_CLIENT**（真机实证：ColorOS 把客户端打上 hasAboveClient，
 *   前台主进程 adj 被压成 VISIBLE，装载风暴中先被 LMK 击杀 = 用户感知闪退；
 *   设计稿 BIND_ABOVE_CLIENT 条款由真机对账推翻——本注释即裁决档案）；
 * - **unbind 必须与 bind 同上下文且仅在解绑成功时清引用**（失败保留 = 下次
 *   bind 幂等重绑，否则框架绑定变 zombie 而桥失忆）；
 * - **回调统一 post 主线程**（AIDL oneway 回调在 Binder 线程池，消费方
 *   UI/状态面主线程约束——旧 Flutter 桥实证：跨线程直投消息全丢）。
 *
 * 数据面（S3-6 对位重写）：旧形态 = libgdw native worker + Dart NativePort
 * 投递（Flutter 期）；本件 = **纯 Kotlin 读端**——每生成开一次
 * [EngineControlFace.openDataStream]（fd dup）+ [DataPlaneFrameReader] 解码
 * 线程，EOS 即停即关（单流纪律由 :engine 单执行槽保证，读端生命周期随流
 * 走，天然规避旧 P0-3「数据面死而无人重建」类句柄残留 Bug）。
 *
 * Bundle 管线（on-device-residency S-R0-a + P1 用户面）：握手 initEngine 与
 * 切档重放共用 [residencyInitConfig] 组装单源——策略值 = OnDeviceConfigUiSource
 * 持久化的 `ResidencyPolicy.Strategy` 名（prefs `goodhub_ondevice`/
 * `ondevice.residency`，经 [residencyStrategyReader] 注入）；TTL 走诊断缝
 * （缺省不下发 = 引擎内建 5min 零变化）。:engine 侧两键无条件回填，重放
 * 必须每次组完整 Bundle（缺键 = 复位缺省，禁旧值跨重放残留）。
 */
object EngineClient {

    private const val TAG = "EngineClient"

    /** 就绪事件等待上界（bind 时序竞态收口；旧桥 waitReady 同口径）。 */
    const val READY_WAIT_MS = 10_000L

    // —— 驻留策略注入面（装配方接线；缺省 = 全缺省零行为变化） ——

    /** 驻留策略读取注入位（返回 ResidencyPolicy.Strategy 名；null/blank = 不入键）。 */
    @Volatile
    var residencyStrategyReader: () -> String? = { null }

    /** 驻留 TTL 诊断缝读取注入位（>0 才下发；缺省 0 = 不下发）。 */
    @Volatile
    var residencyTtlReader: () -> Long = { 0L }

    /** 前台态探针（startGenerate foreground 注入：单执行槽策略 B 判据；缺省 = 前台）。 */
    @Volatile
    var isForegroundProbe: () -> Boolean = { true }

    // —— 事件收口（消费方 = EngineDeviceFace / 装配层） ——

    /** onEngineReady / bind 重放 initEngine 成功（装配层就绪通告位）。 */
    @Volatile
    var onEngineReady: ((EngineStatus) -> Unit)? = null

    /** :engine 进程死亡（binder 断）。 */
    @Volatile
    var onProcessDied: (() -> Unit)? = null

    /** :engine 自报死亡（onEngineDied）。 */
    @Volatile
    var onEngineDied: (() -> Unit)? = null

    /** IPC 死锁（写超时切云沿，:engine 已 abort 在途并关数据面）。 */
    @Volatile
    var onIpcDeadlock: (() -> Unit)? = null

    /** :engine 自发驱逐（TTL/trim/护栏/释放；evictingRequestId 非空 = 打断在途）。 */
    @Volatile
    var onEngineEvicted: ((reason: String, evictingRequestId: String?) -> Unit)? = null

    /** 生成收尾（finishReason：0=stop / 1=cancelled）。 */
    @Volatile
    var onGenerateFinished: ((requestId: String, finishReason: Int) -> Unit)? = null

    /** 装载阶段推进（活体打点：LOAD_PHASE_PARSING/ALLOCATING）。 */
    @Volatile
    var onLoadPhaseChanged: ((phase: Int) -> Unit)? = null

    // —— 绑定状态（旧桥同名语义随迁） ——

    @Volatile
    private var control: EngineControlFace? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var bindContext: Context? = null

    /** 就绪闸（core/gate 纯件：noteReady/noteGone/waitReady 10s）。 */
    val readyGate = goodhub.core.gate.EngineReadyGate()

    /** 控制面（null = 未连接；消费方判空快速失败，禁死等）。 */
    val engineControl: EngineControlFace?
        get() = control

    /** 活引擎在位否（bind 幂等判据单源）。 */
    val isBound: Boolean
        get() = control != null

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun <T> onMain(body: () -> T) {
        if (Looper.myLooper() == Looper.getMainLooper()) body() else mainHandler.post { body() }
    }

    /**
     * 绑定（幂等）。已连接 → no-op；未连接（含断连重绑）→ 复用缓存连接对象
     * 重新 bindService。绑定上下文统一 applicationContext。
     */
    fun bind(context: Context) {
        if (control != null) return
        val appCtx = context.applicationContext
        val conn = connection ?: newServiceConnection().also { connection = it }
        // 防御性解绑历史绑定（同上下文配对纪律；失败留痕不阻断）。
        bindContext?.let {
            runCatching { it.unbindService(conn) }
                .onFailure { e -> Log.w(TAG, "[DEGRADE] pre-rebind unbind: $e") }
        }
        bindContext = appCtx
        val ok = try {
            // 提权旗标 = BIND_AUTO_CREATE | BIND_IMPORTANT（BIND_ABOVE_CLIENT
            // 真机实证禁加——见类注释裁决档案）。
            appCtx.bindService(Intent(appCtx, EngineService::class.java), conn,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        } catch (e: Exception) {
            Log.w(TAG, "[DEGRADE] bindService :engine threw: $e")
            false
        }
        if (!ok) Log.e(TAG, "[DEGRADE] bindService :engine failed")
    }

    /**
     * initEngine 重放（驻留策略切档后即时生效）：Bundle 经组装单源重组，
     * 已连接时幂等重跑（:engine 侧重设 listener + 策略位无条件回填）。未连接
     * = 随下次握手生效。
     */
    fun replayInitEngine(): Boolean {
        val c = control ?: return false
        return runCatching { c.initEngine() }
            .onFailure { e -> Log.w(TAG, "[DEGRADE] initEngine(replay) failed: $e") }
            .isSuccess
    }

    /**
     * 就绪闸恢复（TTL 驱逐 noteGone 后的唯一再生通道）：服务仍绑定（control
     * 在位）时 bind 幂等早退、onServiceConnected 不再发生——此处显式重放
     * initEngine 并补 noteReady，让下一次 waitReady 立即通过。未连接 = false
     * （交由 bind 重连路径）。
     */
    fun reviveReady(): Boolean {
        val c = control ?: return false
        return runCatching { c.initEngine() }
            .onSuccess { readyGate.noteReady(it) }
            .onFailure { e -> Log.w(TAG, "[DEGRADE] initEngine(revive) failed: $e") }
            .isSuccess
    }

    fun unbind(context: Context) {
        val conn = connection ?: return
        // 仅同上下文解绑成功才清引用（失败保留 = 下次 bind 幂等重绑）。
        val ok = bindContext?.let { ctx ->
            try {
                ctx.unbindService(conn)
                true
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind without active binding: $e")
                false
            }
        } ?: true
        if (ok) {
            connection = null
            control = null
            bindContext = null
            readyGate.noteGone()
        }
    }

    /**
     * initEngine Bundle 组装单源（on-device-residency S-R0-a + P1 用户面）。
     * 策略 = Strategy 名字符串（缺失/blank 不入键 = :engine 缺省 smart）；
     * TTL > 0 才入键（诊断缝）。键常量单源 = EngineLifecycle.KEY_*。
     */
    fun residencyInitConfig(strategy: String?, ttlMs: Long): Bundle = Bundle().apply {
        if (ttlMs > 0) {
            putLong(EngineLifecycle.KEY_RESIDENCY_TTL_MS, ttlMs)
        }
        strategy?.takeIf { it.isNotBlank() }?.let {
            putString(EngineLifecycle.KEY_RESIDENCY_STRATEGY, it)
        }
    }

    /**
     * 连接对象工厂（缓存复用）：onServiceConnected 幂等——重设代理 + 重跑
     * initEngine（Bundle 管线单源 = [residencyInitConfig]）。
     */
    private fun newServiceConnection(): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val svc = IOnDeviceEngineService.Stub.asInterface(binder)
            Log.d(TAG, "engine service connected (AIDL proxy)")
            val control = AidlEngineControl(svc, newListener())
            this@EngineClient.control = control
            try {
                // 握手指令（Bundle 管线单源消费点）：策略/TTL 读注入位 → 组装 → initEngine。
                val status = control.initEngine()
                readyGate.noteReady(status)
                val cb = onEngineReady
                if (cb != null) {
                    val st = EngineStatus.values().getOrNull(status)
                        ?: EngineStatus.unknownNeedReconcile
                    onMain { cb(st) }
                }
            } catch (e: Exception) {
                // initEngine 失败不等价熔断（§6.5）：保持云端默认通路，DEGRADE 留痕。
                Log.w(TAG, "[DEGRADE] initEngine remote call failed: $e")
                this@EngineClient.control = null
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            control = null
            readyGate.noteGone()
            Log.w(TAG, "[DEGRADE] engine process died")
            val cb = onProcessDied
            if (cb != null) onMain { cb() }
            // 连接对象不清（断连 ≠ 解绑）——重绑判据由 control != null 承担。
        }
    }

    /** AIDL listener（六回调收口；Binder 线程 → 主线程派发）。 */
    private fun newListener(): IOnDeviceEngineListener = object : IOnDeviceEngineListener.Stub() {
        override fun onLoadPhaseChanged(phase: Int) {
            val cb = onLoadPhaseChanged
            if (cb != null) onMain { cb(phase) }
        }

        override fun onLivenessTick() {
            // 2s 空档心跳：当前无消费方（间隙看门狗随流内 lastActivity 承载）。
        }

        override fun onEngineDied() {
            Log.w(TAG, "[DEGRADE] engine reported onEngineDied")
            readyGate.noteGone()
            val cb = onEngineDied
            if (cb != null) onMain { cb() }
        }

        override fun onIpcDeadlock() {
            Log.w(TAG, "[DEGRADE] ipc deadlock: cloud fallback")
            val cb = onIpcDeadlock
            if (cb != null) onMain { cb() }
        }

        override fun onGenerateFinished(requestId: String?, finishReason: Int) {
            val cb = onGenerateFinished
            if (cb != null) onMain { cb(requestId ?: "", finishReason) }
        }

        override fun onEngineEvicted(reason: String?, evictingRequestId: String?) {
            // 驱逐 = 会话析构（票据作废），在途数据面随写端关闭 EOF 收口。
            Log.w(TAG, "[DEGRADE] engine evicted: reason=$reason evicting=$evictingRequestId")
            readyGate.noteGone()
            val cb = onEngineEvicted
            if (cb != null) onMain { cb(reason ?: "unknown", evictingRequestId) }
        }
    }
}

/**
 * 控制面接缝（AIDL 代理薄适配面；JVM 测试注入 fake——AIDL 类型不出现在
 * 接缝内，纯逻辑编排件零 Android 依赖可测）。
 */
interface EngineControlFace {
    /** 握手/重放：Bundle 组装由实现方经 EngineClient.residencyInitConfig 单源。 */
    fun initEngine(): Int

    /** 会话票据查询（checkSession 唯一状态查询面）。 */
    fun checkSession(): SessionTicket?

    /** 装载受理（backendHint 空 = Runner 自裁；返回 EngineStatus 序数）。 */
    fun loadModel(modelDir: String, modelId: String, backendHint: String): Int

    /** 生成受理（epoch 复合键原子比对；拒绝以 UnsupportedOperationException 抛出）。 */
    fun startGenerate(
        requestId: String,
        promptJson: String,
        params: GenerationParams,
        expectInstanceId: String,
        expectSeq: Long,
        expectModelId: String,
    )

    /** 协作式取消（幂等；未绑定无生成可取消）。 */
    fun cancelGenerate(requestId: String?)

    /** 数据面读端（每次 dup；调用方随流关闭）。 */
    fun openDataStream(): DataStream
}

/** 数据面读端最小面（-1 = EOF；实现方承载 fd 生命周期）。 */
interface DataStream : AutoCloseable {
    fun read(buf: ByteArray): Int
}

/** 生产 AIDL 适配（EngineClient 私有；见类注释线程/异常口径）。 */
private class AidlEngineControl(
    private val svc: IOnDeviceEngineService,
    private val listener: IOnDeviceEngineListener,
) : EngineControlFace {

    override fun initEngine(): Int =
        svc.initEngine(
            EngineClient.residencyInitConfig(
                EngineClient.residencyStrategyReader(),
                EngineClient.residencyTtlReader(),
            ),
            listener,
        )

    override fun checkSession(): SessionTicket? = runCatching {
        SessionTicketWire.ticketFromBundle(svc.checkSession())
    }.onFailure { e ->
        Log.w("EngineClient", "[DEGRADE] checkSession: $e")
    }.getOrNull()

    override fun loadModel(modelDir: String, modelId: String, backendHint: String): Int =
        svc.loadModel(modelDir, modelId, backendHint)

    override fun startGenerate(
        requestId: String,
        promptJson: String,
        params: GenerationParams,
        expectInstanceId: String,
        expectSeq: Long,
        expectModelId: String,
    ) {
        svc.startGenerate(
            requestId, promptJson, params.toBundle(),
            expectInstanceId, expectSeq, expectModelId,
        )
    }

    override fun cancelGenerate(requestId: String?) {
        runCatching { svc.cancelGenerate(requestId) }
            .onFailure { e -> Log.w("EngineClient", "[DEGRADE] cancelGenerate: $e") }
    }

    override fun openDataStream(): DataStream {
        val pfd = svc.getDataSocketFd()
        val input = FileInputStream(pfd.fileDescriptor)
        return object : DataStream {
            override fun read(buf: ByteArray): Int = input.read(buf)
            override fun close() {
                runCatching { input.close() }
                runCatching { pfd.close() }
            }
        }
    }
}
