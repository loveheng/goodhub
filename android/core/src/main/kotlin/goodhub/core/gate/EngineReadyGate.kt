package goodhub.core.gate

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 就绪闸（Dart `on_device_ready_gate.dart` 语义镜像，P1 门族抽纯）：bind 时序
 * 竞态的正式收口。
 *
 * 竞态本质：`bind()` 返回 ≠ 已连接——`onServiceConnected` 异步，其内
 * `initEngine` 同步完成后主进程才发 `onEngineReady`。本闸以**就绪事件**为
 * 唯一收口点：
 * - [noteReady]：onEngineReady 到达 → 完成（携带初始 EngineStatus 序数；幂等）；
 * - [noteGone]：进程死亡/致命事件 → 作废（下一次 [waitReady] 须等新事件，
 *   禁止以过期就绪态放行）；
 * - [waitReady]：已就绪即时返回；未就绪挂起至 timeout——超时返回 null
 *   （调用方按不可用快速失败/DEGRADE，禁死等）。
 */
class EngineReadyGate {
    private val lock = Any()
    private var pending: CompletableFuture<EngineStatus>? = null

    /** 是否已就绪（已完成且未作废）。 */
    val isReady: Boolean
        get() = synchronized(lock) { pending?.isDone == true }

    /** onEngineReady 事件到达（幂等：已完成后忽略重复事件）。 */
    fun noteReady(statusOrdinal: Int) {
        val c = synchronized(lock) {
            pending ?: CompletableFuture<EngineStatus>().also { pending = it }
        }
        synchronized(lock) { if (!c.isDone) c.complete(EngineStatus.fromOrdinal(statusOrdinal)) }
    }

    /** 进程死亡 / 致命事件：就绪态作废（换新 pending 闸）。 */
    fun noteGone() {
        synchronized(lock) { pending = CompletableFuture() }
    }

    /**
     * 等待就绪。已就绪 → 记录态；未就绪 → 挂起至 timeout，超时返回 null。
     */
    fun waitReady(timeoutMs: Long = 10_000L): EngineStatus? {
        val c = synchronized(lock) {
            pending ?: CompletableFuture<EngineStatus>().also { pending = it }
        }
        return try {
            c.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }
}
