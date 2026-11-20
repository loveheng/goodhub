package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.EngineStatus
import com.zzh.goodhub.engine.DataStream
import com.zzh.goodhub.engine.EngineControlFace
import com.zzh.goodhub.engine.GenerationParams
import com.zzh.goodhub.engine.SessionTicket
import goodhub.core.gate.EngineReadyGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 端侧引擎生产面向量（引擎客户端接线批）：
 *
 * - 未就绪/未连接/票据异常 → 空产出 + unavailableReason（DeviceLeg EngineDied 切云沿）；
 * - startGenerate 拒绝分码：SESSION_EPOCH_MISMATCH 刷新重试 / SESSION_LOADING
 *   有界等待 / SERVICE_BUSY → EngineDied（白话切云）/ 其余 → InferenceException；
 * - 数据面收流：token 帧序列 + EOS 收口 / EOF 无 EOS → EngineDied / finished 兜底；
 * - enable 冷装载：就绪幂等跳过 / 装载受理轮询转就绪 / 超时可自愈 / 资产缺失终态。
 */
class EngineDeviceFaceTest {

    // —— 假面族 ——

    private class FakeControl : EngineControlFace {
        var ticket: SessionTicket = readyTicket()

        /** loadModel 受理后切换的票据（轮询就绪场景）。 */
        var ticketAfterLoad: SessionTicket? = null

        val startGenerateCalls = mutableListOf<GenerationParams>()
        var startGenerateException: Exception? = null

        /** 逐次受理异常队列（空队列 = 用 [startGenerateException]）。 */
        var startGenerateExceptionPerAttempt: MutableList<Exception?> = mutableListOf()

        val loadModelCalls = mutableListOf<Pair<String, String>>()
        var loadModelResult = EngineStatus.loading.ordinal
        val cancelCalls = mutableListOf<String?>()
        var dataStream: DataStream? = null

        fun readyTicket(instanceId: String = "inst-1", seq: Long = 1, modelId: String = "model-a") =
            SessionTicket(
                instanceId = instanceId, seq = seq, status = EngineStatus.ready,
                modelId = modelId, runtime = "qairt", issuedAtMs = 0L,
            )

        override fun initEngine(): Int = EngineStatus.ready.ordinal

        override fun checkSession(): SessionTicket = ticket

        override fun loadModel(modelDir: String, modelId: String, backendHint: String): Int {
            loadModelCalls.add(modelDir to modelId)
            ticketAfterLoad?.let { ticket = it }
            return loadModelResult
        }

        override fun startGenerate(
            requestId: String,
            promptJson: String,
            params: GenerationParams,
            expectInstanceId: String,
            expectSeq: Long,
            expectModelId: String,
        ) {
            startGenerateCalls.add(params)
            val per = if (startGenerateExceptionPerAttempt.isNotEmpty()) {
                startGenerateExceptionPerAttempt.removeAt(0)
            } else {
                startGenerateException
            }
            per?.let { throw it }
        }

        override fun cancelGenerate(requestId: String?) {
            cancelCalls.add(requestId)
        }

        override fun openDataStream(): DataStream =
            dataStream ?: error("data stream not staged")
    }

    /** 字节队列假数据流（EOS/EOF 语义由测试面投递；空队列短超时 = EOF）。 */
    private class QueueDataStream : DataStream {
        val chunks = LinkedBlockingQueue<ByteArray>()

        @Volatile
        var closed = false

        override fun read(buf: ByteArray): Int {
            val c = chunks.poll(200, TimeUnit.MILLISECONDS) ?: return -1
            val n = minOf(c.size, buf.size)
            System.arraycopy(c, 0, buf, 0, n)
            return n
        }

        override fun close() {
            closed = true
        }
    }

    private fun tokenFrame(text: String): ByteArray {
        val payload = text.toByteArray(Charsets.UTF_8)
        return byteArrayOf(
            0x5A, 0xA5.toByte(),
            0x00, 0x01, // TOKEN_CHUNK
            (payload.size shr 24).toByte(), (payload.size shr 16).toByte(),
            (payload.size shr 8).toByte(), payload.size.toByte(),
        ) + payload
    }

    private fun eosFrame(): ByteArray =
        byteArrayOf(0x5A, 0xA5.toByte(), 0x00, 0x0F, 0, 0, 0, 0)

    /** face 工厂（就绪闸预置就绪 + 各超时注入短值防真机时钟长等待）。 */
    private fun newFace(
        control: FakeControl,
        readyGate: EngineReadyGate = EngineReadyGate().also { it.noteReady(0) },
        modelsRoot: File = File("/tmp/nonexistent"),
        modelResolver: () -> RouteProbes.ModelOption? = { RouteProbes.ModelOption("model-a", 4096) },
        loadTimeoutMs: Long = 500,
        sleepMs: (Long) -> Unit = {},
    ): EngineDeviceFace = EngineDeviceFace(
        controlOf = { control },
        readyGate = readyGate,
        modelsRoot = modelsRoot,
        modelResolver = modelResolver,
        registerFinished = {},
        registerDied = {},
        loadTimeoutMs = loadTimeoutMs,
        readyWaitMs = 50,
        epochWaitTimeoutMs = 500,
        sleepMs = sleepMs,
    )

    private fun stageStream(c: FakeControl, vararg chunks: ByteArray) {
        val ds = QueueDataStream()
        chunks.forEach { ds.chunks.add(it) }
        c.dataStream = ds
    }

    // —— 不可用沿（空产出 + 归因，DeviceLeg 按 EngineDied 切云） ——

    @Test
    fun `未连接返回空产出并携带归因`() {
        val f = EngineDeviceFace(
            controlOf = { null },
            readyGate = EngineReadyGate().also { it.noteReady(0) },
            modelsRoot = File("/tmp/x"),
            modelResolver = { RouteProbes.ModelOption("model-a", 4096) },
            registerFinished = {},
            registerDied = {},
            readyWaitMs = 50,
        )
        val deltas = f.generateStream("[]", 512)
        assertTrue(deltas.isEmpty())
        assertEquals("端侧引擎未连接", f.unavailableReason())
    }

    @Test
    fun `就绪闸未开返回空产出`() {
        val f = newFace(FakeControl(), readyGate = EngineReadyGate())
        val deltas = f.generateStream("[]", 512)
        assertTrue(deltas.isEmpty())
        assertTrue(f.unavailableReason()!!.contains("未就绪"))
    }

    @Test
    fun `票据非就绪返回空产出并附装载失败真因`() {
        val c = FakeControl().apply {
            ticket = SessionTicket(
                instanceId = "inst-1", seq = 1, status = EngineStatus.loading,
                modelId = "model-a", runtime = "qairt",
                loadError = "runtime missing", issuedAtMs = 0L,
            )
        }
        val f = newFace(c)
        assertTrue(f.generateStream("[]", 512).isEmpty())
        assertTrue(f.unavailableReason()!!.contains("runtime missing"))
    }

    // —— startGenerate 拒绝分码 ——

    @Test
    fun `epoch 失配刷新票据后重试成功`() {
        val c = FakeControl()
        c.startGenerateExceptionPerAttempt.addAll(
            listOf(
                UnsupportedOperationException(
                    "SESSION_EPOCH_MISMATCH: current=inst-1#2 (expected=inst-1#1)",
                ),
                null,
            ),
        )
        stageStream(c, tokenFrame("你好"), eosFrame())
        val f = newFace(c)
        assertEquals(listOf("你好"), f.generateStream("[]", 512))
        assertEquals(2, c.startGenerateCalls.size)
    }

    @Test
    fun `loading 受理有界等待转就绪后成功`() {
        val c = FakeControl()
        c.startGenerateExceptionPerAttempt.addAll(
            listOf(UnsupportedOperationException("SESSION_LOADING: model loading"), null),
        )
        // awaitSessionReady 首轮 checkSession 即 ready → 立即解除。
        stageStream(c, tokenFrame("ok"), eosFrame())
        val f = newFace(c)
        assertEquals(listOf("ok"), f.generateStream("[]", 512))
    }

    @Test
    fun `SERVICE_BUSY 映射 EngineDied 切云沿`() {
        val c = FakeControl()
        c.startGenerateException = UnsupportedOperationException(
            "SERVICE_BUSY: engine busy (strategy B)",
        )
        val f = newFace(c)
        val e = assertThrows(DeviceLeg.EngineDiedException::class.java) {
            f.generateStream("[]", 512)
        }
        assertTrue(e.message!!.contains("engine busy"))
        assertTrue(f.lastFailureReason()!!.contains("busy"))
    }

    @Test
    fun `未知拒绝映射显式 InferenceException`() {
        val c = FakeControl()
        c.startGenerateException = UnsupportedOperationException("data plane not initialized")
        val f = newFace(c)
        assertThrows(InferenceException::class.java) {
            f.generateStream("[]", 512)
        }
    }

    // —— 数据面收流 ——

    @Test
    fun `多 token 帧 + EOS 收口`() {
        val c = FakeControl()
        stageStream(c, tokenFrame("你") + tokenFrame("好"), tokenFrame("，世界"), eosFrame())
        val f = newFace(c)
        assertEquals(listOf("你", "好", "，世界"), f.generateStream("[]", 512))
        assertNull(f.unavailableReason())
    }

    @Test
    fun `EOF 无 EOS 映射 EngineDied`() {
        val c = FakeControl()
        stageStream(c, tokenFrame("half"))
        val f = newFace(c)
        val e = assertThrows(DeviceLeg.EngineDiedException::class.java) {
            f.generateStream("[]", 512)
        }
        assertTrue(e.message!!.contains("eof"))
    }

    @Test
    fun `finished 兜底收口在 EOS 丢失场景生效`() {
        val c = FakeControl()
        c.dataStream = QueueDataStream() // 空队列：200ms 后 EOF（finished 先达兜底）
        var finishedCb: ((String, Int) -> Unit)? = null
        val f = EngineDeviceFace(
            controlOf = { c },
            readyGate = EngineReadyGate().also { it.noteReady(0) },
            modelsRoot = File("/tmp/x"),
            modelResolver = { RouteProbes.ModelOption("model-a", 4096) },
            registerFinished = { finishedCb = it },
            registerDied = {},
            readyWaitMs = 50,
            streamGapTimeoutMs = 10_000,
        )
        // 读线程无 EOS（空队列 200ms 后 EOF）；主线程 finished 回调先达兜底收口。
        Thread {
            repeat(200) {
                val cb = finishedCb ?: return@repeat Thread.sleep(5)
                cb("chat-1", 0) // face 实例级 requestSeq：首流 = chat-1
            }
        }.start()
        val deltas = f.generateStream("[]", 512)
        assertTrue(deltas.isEmpty())
    }

    // —— enable 冷装载 ——

    @Test
    fun `enable 幂等——同资产已驻留跳过装载`() {
        val c = FakeControl()
        val f = newFace(c, modelsRoot = File("/tmp/models"))
        f.enable()
        assertTrue(c.loadModelCalls.isEmpty())
    }

    @Test
    fun `enable 装载受理后轮询转就绪`() {
        val c = FakeControl().apply {
            ticket = SessionTicket(
                instanceId = "inst-1", seq = 1, status = EngineStatus.assetMissing,
                modelId = "", runtime = "", issuedAtMs = 0L,
            )
            loadModelResult = EngineStatus.loading.ordinal
            ticketAfterLoad = readyTicket()
        }
        val f = newFace(c, modelsRoot = File("/tmp/models"))
        f.enable() // 轮询首轮 checkSession → ready + 资产匹配 → 解除
        assertEquals(listOf("/tmp/models/model-a" to "model-a"), c.loadModelCalls)
    }

    @Test
    fun `enable 装载超时可自愈类`() {
        val c = FakeControl().apply {
            ticket = SessionTicket(
                instanceId = "inst-1", seq = 1, status = EngineStatus.assetMissing,
                modelId = "", runtime = "", issuedAtMs = 0L,
            )
            loadModelResult = EngineStatus.loading.ordinal
        }
        val f = newFace(c, modelsRoot = File("/tmp/models"), loadTimeoutMs = 200)
        val e = assertThrows(DeviceLoadCoordinator.OnDeviceLoadException::class.java) {
            f.enable()
        }
        assertTrue(e.message!!.contains("装载超时"))
        assertTrue(e.retryable)
        assertEquals(1, c.loadModelCalls.size)
        assertEquals("model-a", c.loadModelCalls[0].second)
    }

    @Test
    fun `enable 资产缺失终态不重试`() {
        val c = FakeControl().apply {
            ticket = SessionTicket(
                instanceId = "inst-1", seq = 1, status = EngineStatus.assetMissing,
                modelId = "", runtime = "", issuedAtMs = 0L,
            )
            loadModelResult = EngineStatus.assetMissing.ordinal
        }
        val f = newFace(c, modelsRoot = File("/tmp/models"))
        val e = assertThrows(DeviceLoadCoordinator.OnDeviceLoadException::class.java) {
            f.enable()
        }
        assertTrue(e.message!!.contains("资产缺失"))
        assertEquals(false, e.degraded)
        assertEquals(false, e.retryable)
    }

    @Test
    fun `enable 模型未导入终态`() {
        val c = FakeControl().apply {
            ticket = SessionTicket(
                instanceId = "inst-1", seq = 1, status = EngineStatus.assetMissing,
                modelId = "", runtime = "", issuedAtMs = 0L,
            )
        }
        val f = newFace(c, modelsRoot = File("/tmp/models"), modelResolver = { null })
        val e = assertThrows(DeviceLoadCoordinator.OnDeviceLoadException::class.java) {
            f.enable()
        }
        assertTrue(e.message!!.contains("未导入"))
    }

    // —— 状态投影与取证 ——

    @Test
    fun `loadState 三态投影`() {
        val c = FakeControl()
        val f = newFace(c)
        assertEquals(DeviceLoadCoordinator.LoadState.ready, f.loadState)
        c.ticket = SessionTicket(
            instanceId = "inst-1", seq = 1, status = EngineStatus.loading,
            modelId = "", runtime = "", issuedAtMs = 0L,
        )
        assertEquals(DeviceLoadCoordinator.LoadState.loading, f.loadState)
        c.ticket = SessionTicket(
            instanceId = "inst-1", seq = 1, status = EngineStatus.assetMissing,
            modelId = "", runtime = "", issuedAtMs = 0L,
        )
        assertEquals(DeviceLoadCoordinator.LoadState.idle, f.loadState)
    }

    @Test
    fun `residentTicketModelId 取证`() {
        val c = FakeControl()
        val f = newFace(c)
        assertNull(f.residentTicketModelId())
        stageStream(c, eosFrame())
        f.generateStream("[]", 512) // 触发票据缓存
        assertEquals("model-a", f.residentTicketModelId())
    }

    @Test
    fun `资产身份匹配含 digest 前缀形态`() {
        assertTrue(EngineDeviceFace.modelMatches("model-a@v2", "model-a"))
        assertTrue(EngineDeviceFace.modelMatches("model-a", "model-a"))
        assertEquals(false, EngineDeviceFace.modelMatches("model-b", "model-a"))
    }
}
