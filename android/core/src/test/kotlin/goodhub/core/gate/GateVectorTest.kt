package goodhub.core.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 门族向量对拍（P1｜6，向量候选以 Dart 源测试行为为锚，待人工过目固化）：
 * 覆盖 MemGate 三档/ReadyGate 竞态序列/SessionGate 六条判定路径。
 */
class GateVectorTest {
    // —— MemGate：三档判定 + 边界（候选向量，逐条实测行为锚定） ——

    @Test
    fun mem_gate_probe_unknown_goes() {
        assertEquals(MemGate.Decision.go, MemGate.decide(null, MemGate.LOAD_MIN_AVAIL_RAM_BYTES))
    }

    @Test
    fun mem_gate_three_bands_and_boundary() {
        val t = MemGate.LOAD_MIN_AVAIL_RAM_BYTES
        assertEquals(MemGate.Decision.go, MemGate.decide(t, t)) // 恰达起跑线 → go
        assertEquals(MemGate.Decision.wait, MemGate.decide(t - 1, t)) // 起跑线下 1 字节 → wait（非硬失败线）
        assertEquals(
            MemGate.Decision.hardFail,
            MemGate.decide(MemGate.LOAD_HARD_FAIL_AVAIL_RAM_BYTES - 1, t),
        )
        // 恰在硬失败线上 → wait（< 才硬失败）
        assertEquals(
            MemGate.Decision.wait,
            MemGate.decide(MemGate.LOAD_HARD_FAIL_AVAIL_RAM_BYTES, t),
        )
    }

    @Test
    fun mem_gate_hard_fail_reason() {
        assertEquals(
            "可用内存不足（当前 0MB，需 ≥900MB），请清理后台应用后重试",
            MemGate.hardFailReason(null),
        )
        assertEquals(
            "可用内存不足（当前 100MB，需 ≥900MB），请清理后台应用后重试",
            MemGate.hardFailReason(100 shl 20),
        )
    }

    // —— EngineReadyGate：竞态序列（候选向量） ——

    @Test
    fun ready_gate_note_then_wait_immediate() {
        val gate = EngineReadyGate()
        gate.noteReady(0)
        assertTrue(gate.isReady)
        assertEquals(EngineStatus.ready, gate.waitReady(100))
    }

    @Test
    fun ready_gate_timeout_returns_null() {
        val gate = EngineReadyGate()
        assertNull(gate.waitReady(50)) // 未就绪超时 → null（禁死等）
    }

    @Test
    fun ready_gate_gone_invalidates_stale_ready() {
        val gate = EngineReadyGate()
        gate.noteReady(2) // 过期就绪（assetMissing）
        gate.noteGone() // 作废：换新 pending 闸，禁以过期就绪态放行
        assertTrue(!gate.isReady)
        val done = CompletableFuture<Unit>()
        Thread {
            gate.noteReady(0)
            done.complete(Unit)
        }.start()
        assertEquals(EngineStatus.ready, gate.waitReady(1000))
    }

    @Test
    fun ready_gate_note_ready_idempotent_and_ordinal_fenced() {
        val gate = EngineReadyGate()
        gate.noteReady(4)
        gate.noteReady(7) // 已完成后忽略重复事件
        assertEquals(EngineStatus.circuitBroken, gate.waitReady(100))
        assertEquals(EngineStatus.unknownNeedReconcile, EngineStatus.fromOrdinal(99)) // 越界收容
    }

    // —— SessionGate：六条判定路径（候选向量） ——

    private fun ticket(status: EngineStatus) = SessionTicket("inst-1", 3, status)

    @Test
    fun session_gate_ticket_ready_passes_without_load() {
        var loads = 0
        assertNull(
            SessionGate.ensureReadyForGenerate(
                connected = true,
                fetch = { ticket(EngineStatus.ready) },
                load = { loads++; EngineStatus.ready },
            ),
        )
        assertEquals(0, loads) // 权威就绪 → 零装载开销
    }

    @Test
    fun session_gate_ticket_busy_passes_too() {
        assertNull(
            SessionGate.ensureReadyForGenerate(
                connected = true,
                fetch = { ticket(EngineStatus.busy) },
                load = { EngineStatus.ready },
            ),
        )
    }

    @Test
    fun session_gate_disconnected_never_local_death_verdict() {
        var fetches = 0
        val verdict = SessionGate.ensureReadyForGenerate(
            connected = false,
            fetch = { fetches++; null },
            load = { EngineStatus.ready },
        )
        assertNull(verdict) // 未连接 → 交装载链路 → 装载后复核取不到票据 → 放行
        assertEquals(1, fetches)
    }

    @Test
    fun session_gate_fetch_throws_routes_to_load_chain() {
        // fetch 前后皆抛 → 判定入口交装载链路；装载后复核异常被收容（DEGRADE
        // 留痕）→ 放行（Dart 实测行为锚定，:engine 权威兜底）
        var calls = 0
        val verdict = SessionGate.ensureReadyForGenerate(
            connected = true,
            fetch = { calls++; throw IllegalStateException("通道断") },
            load = { EngineStatus.loading },
        )
        assertNull(verdict)
        assertEquals(2, calls) // 判定入口 + 装载后复核各取一次
    }

    @Test
    fun session_gate_post_load_not_ready_falls_to_cloud() {
        // 装载后复核取到非就绪票据 → 切云信号
        val notReady = SessionGate.ensureReadyForGenerate(
            connected = true,
            fetch = { ticket(EngineStatus.loading) },
            load = { EngineStatus.loading },
        )
        assertTrue(notReady is EngineDiedException, "装载后仍未就绪 → cloud fallback")
        // 装载后 fetch 返回 null → 复核不命中非就绪分支 → 放行
        assertNull(
            SessionGate.ensureReadyForGenerate(
                connected = false,
                fetch = { null },
                load = { EngineStatus.ready },
            ),
        )
    }

    @Test
    fun session_gate_terminal_load_error_not_swallowed() {
        val terminal = OnDeviceLoadException("资产缺失", retryable = false, degraded = false)
        val verdict = SessionGate.ensureReadyForGenerate(
            connected = true,
            fetch = { null },
            load = { throw terminal },
        )
        assertSame(terminal, verdict) // 终态 → 原样显式报错、不切云（q-1）
    }

    @Test
    fun session_gate_retryable_load_error_becomes_cloud_fallback() {
        val verdict = SessionGate.ensureReadyForGenerate(
            connected = true,
            fetch = { null },
            load = { throw OnDeviceLoadException("进程中断", retryable = true) },
        )
        assertTrue(verdict is EngineDiedException && verdict.message!!.contains("cloud fallback"))
    }

    @Test
    fun session_gate_unknown_load_error_wrapped() {
        val verdict = SessionGate.ensureReadyForGenerate(
            connected = true,
            fetch = { null },
            load = { throw ArithmeticException("/ by zero") },
        )
        assertTrue(verdict is IllegalStateException && verdict.message!!.contains("端侧装载失败"))
    }
}
