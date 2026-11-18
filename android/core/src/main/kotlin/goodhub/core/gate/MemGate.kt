package goodhub.core.gate

/**
 * 端侧装载「起跑闸」水位常量与判定（Dart `on_device_mem_gate.dart` 语义镜像，
 * P1 门族抽纯）。
 *
 * **配对阈值集（P1-c 水位对账）**：本件三值（1.2/1.6/0.9GB，Dart 装载闸·真机
 * 校准）与 `:engine` `MemoryGuardEvaluator`（6GB/1GB，运行期护栏）为不同层、
 * 不同语义的配对阈值——装载前预检 ↔ 运行期护栏。重校准须两侧同步。
 *
 * 安全线口径 = 整机 `MemAvailable`（Linux 口径，含可回收页缓存），不用进程
 * PSS 峰值（页缓存 + DSP 侧占比会把闸门设得过高——旧水位失义根源）。
 */
object MemGate {
    /** 起跑水位（常规）：低于此值不发起装载，等系统自然回升。 */
    const val LOAD_MIN_AVAIL_RAM_BYTES: Int = 1200 shl 20 // 1.17GB ≈ 1.2GB

    /** 快死棘轮水位：连续快死 ≥2 次后抬到此处，等系统真实恢复再发起。 */
    const val RETRY_HIGH_WATER_BYTES: Int = 1600 shl 20 // 1.56GB ≈ 1.6GB

    /** 硬失败线（场景 C 降级线，用户裁决 0.9GB）：跌破即终态失败，不干等。 */
    const val LOAD_HARD_FAIL_AVAIL_RAM_BYTES: Int = 900 shl 20 // 0.9GB

    /** 起跑闸判定结果。 */
    enum class Decision {
        /** 可起跑（余量达标，或探针不可用 → 放行，沿「未知 = 放行」口径）。 */
        go,

        /** 余量不足但仍高于硬失败线 → 等待（退避重试）。 */
        wait,

        /** 跌破硬失败线 → 放弃本轮装载（终态失败）。 */
        hardFail,
    }

    /**
     * 起跑闸判定（纯函数）。
     * [availRamBytes] = 整机 MemAvailable（字节）；null = 探针不可用 → 放行
     * （沿既有探针口径：未知 ≠ 已知有害）。
     */
    fun decide(availRamBytes: Int?, threshold: Int): Decision {
        if (availRamBytes == null) return Decision.go
        if (availRamBytes >= threshold) return Decision.go
        if (availRamBytes < LOAD_HARD_FAIL_AVAIL_RAM_BYTES) return Decision.hardFail
        return Decision.wait
    }

    /** 装载失败文案（硬失败线专用）——面向用户，白话 + 可行动。 */
    fun hardFailReason(availRamBytes: Int?): String {
        val availMb = (availRamBytes ?: 0) shr 20
        return "可用内存不足（当前 ${availMb}MB，需 ≥${LOAD_HARD_FAIL_AVAIL_RAM_BYTES shr 20}MB），请清理后台应用后重试"
    }
}
