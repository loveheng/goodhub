package goodhub.core.gate

/**
 * 端侧引擎状态枚举（Dart `lib/llm/on_device_engine.dart` `EngineStatus` 镜像，
 * P1 门族抽纯）。**序数即 AIDL 契约**：与 `:engine` Kotlin 侧同名同序，禁重排；
 * 越界值收容 unknownNeedReconcile（未知 ≠ 终态，交装载链路重对账）。
 */
enum class EngineStatus {
    ready,              // 0 就绪可用
    busy,               // 1 执行中，支持协作式打断（非抢占式）/ 策略 B 驳回
    assetMissing,       // 2 资产缺失（M4 起回归终态语义：真·未导入/校验不过）
    insufficientMemory, // 3 当前可用 RAM 低于门禁
    circuitBroken,      // 4 处于熔断保护期（引擎故障，需熔断器/人工介入）
    unsupportedDevice,  // 5 硬件 / 芯片架构不匹配（D1 中低端）
    thermalCutoff,      // 6 热降级切云期（≥SEVERE；环境降级可自愈，温度回落即恢复）
    loading,            // 7 受理态：模型装载中
    reloading,          // 8 :engine 拒绝同进程重载 → 进程自杀重启装载（可重试中断，非终态）
    unknownNeedReconcile, // 9 越界收容（未知≠终态）
    ;

    companion object {
        /** 由 AIDL 序数还原枚举；越界值收容为 unknownNeedReconcile。 */
        fun fromOrdinal(ordinal: Int): EngineStatus =
            entries.firstOrNull { it.ordinal == ordinal } ?: unknownNeedReconcile
    }
}

/** 会话票据镜像（门族判定所需子集；完整载体归 Dart/Kotlin :engine 侧）。 */
data class SessionTicket(
    val instanceId: String,
    val seq: Int,
    val status: EngineStatus,
)

class EngineDiedException(message: String) : RuntimeException(message)

class OnDeviceLoadException(
    val reason: String,
    val retryable: Boolean = false,
    val degraded: Boolean = false,
    val expectRestart: Boolean = false,
) : RuntimeException(reason)
