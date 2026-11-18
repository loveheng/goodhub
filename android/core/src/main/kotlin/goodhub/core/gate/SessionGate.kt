package goodhub.core.gate

/**
 * 生成前会话闸门（Dart `on_device_session_gate.dart` 语义镜像，P1 门族抽纯）。
 *
 * 权威在 `:engine`：**票据说未就绪就不许直接生成**。拿不到权威票据 = 状态
 * 未知（I2），未知的唯一正解是「交给装载链路重新对账」，不本地推断、不原地
 * 判死。判定与装载分离：本件只做「取票据 → 非就绪/未知则调 [load]」。
 *
 * 返回 null = 放行；否则返回待上抛的错误对象：
 *  - [OnDeviceLoadException] 终态（不可重试）→ 上层显式报错、不切云（q-1）；
 *  - [EngineDiedException] 可自愈中断 / 装载后仍未就绪 → 上层切云完成本轮。
 */
object SessionGate {
    fun ensureReadyForGenerate(
        connected: Boolean,
        fetch: () -> SessionTicket?,
        load: () -> EngineStatus,
        log: ((String) -> Unit)? = null,
    ): Throwable? {
        if (!connected) {
            // 未连接 → 票据必然取不到（I2）：交装载链路（内含 bind + 有界等待 +
            // 退避重试）接管，绝不原地判死。
            log?.invoke("[on-device] session-gate: :engine 未连接 → 交装载链路重连装载")
            return loadAndVerify(fetch = fetch, load = load, log = log)
        }
        val ticket = try {
            fetch()
        } catch (e: Exception) {
            // M2 判定口径（I2）：通道异常 = 票据取不到 = 未知态——交装载链路
            // 重新对账，不猜测放行。
            log?.invoke("[DEGRADE] session-gate: ticket fetch failed: $e → 交装载链路")
            return loadAndVerify(fetch = fetch, load = load, log = log)
        }
        if (ticket == null) return loadAndVerify(fetch = fetch, load = load, log = log)
        if (ticket.status == EngineStatus.ready || ticket.status == EngineStatus.busy) {
            return null // 权威说就绪 → 放行（零额外开销：一次 AIDL 取票据）
        }
        log?.invoke(
            "[on-device] session-gate: :engine=${ticket.status.name} " +
                "(ticket=${ticket.instanceId}#${ticket.seq}) → 装载后再生成",
        )
        return loadAndVerify(fetch = fetch, load = load, log = log)
    }

    /** 装载 + 复核（I1：装载完仍以**权威票据**裁定，不信本地态）。 */
    private fun loadAndVerify(
        fetch: () -> SessionTicket?,
        load: () -> EngineStatus,
        log: ((String) -> Unit)?,
    ): Throwable? {
        try {
            load()
        } catch (e: OnDeviceLoadException) {
            // 可自愈（进程中断 / 热降级）→ 切云信号；终态 → 原样显式报错。
            return if (e.retryable || e.degraded) {
                EngineDiedException("端侧装载未完成：${e.reason} → cloud fallback")
            } else {
                e
            }
        } catch (e: Exception) {
            return IllegalStateException("端侧装载失败：$e", e)
        }
        try {
            val after = fetch()
            if (after != null &&
                after.status != EngineStatus.ready &&
                after.status != EngineStatus.busy
            ) {
                return EngineDiedException(
                    "端侧装载后仍未就绪（:engine=${after.status.name}）→ cloud fallback",
                )
            }
        } catch (e: Exception) {
            log?.invoke("[DEGRADE] session-gate: post-load verify failed: $e")
        }
        return null
    }
}
