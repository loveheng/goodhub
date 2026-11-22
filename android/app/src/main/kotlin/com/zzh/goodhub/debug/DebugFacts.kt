package com.zzh.goodhub.debug

/**
 * 调试事实源（debug-bridge 全端口适配批）：宿主运行态事实的纯 Kotlin 承载——
 * 装配壳/聊天/网关/引擎各处置入写入钩子，debug 源集装配面读它注入
 * conditionsProvider / idlingProvider / overlayStackProvider / stateProvider。
 *
 * 主源集零 SDK 类型依赖（app-debug-bridge 是 debugImplementation，release 不打包）；
 * 派生逻辑（[conditions]）为纯函数，JVM 单测可测。
 */
object DebugFacts {

    /** Run 期前台保活在挂（聊天流式生成中）——idlingProvider 反相口径。 */
    @Volatile
    var runActive: Boolean = false

    /** PC 网关服务面运行中（网关D）。 */
    @Volatile
    var gatewayRunning: Boolean = false

    /** 导航抽屉展开中（GoodhubShell snapshotFlow 回填）。 */
    @Volatile
    var drawerOpen: Boolean = false

    /** L2 确认卡在挂读取钩子（NativeShellActivity 装配注入；null = 不可观测）。 */
    @Volatile
    var consentShowing: (() -> Boolean)? = null

    /** 端侧引擎驻留票据探测钩子（NativeShellActivity 装配注入；null = 不可观测）。 */
    @Volatile
    var engineResident: (() -> Boolean)? = null

    /** dogfood 渠道闸（批九：BuildConfig.DOGFOOD 装配注入——实验特性白名单挂位）。 */
    @Volatile
    var dogfood: Boolean = false

    fun consentPending(): Boolean = safeProbe { consentShowing?.invoke() } ?: false

    fun engineResidentNow(): Boolean = safeProbe { engineResident?.invoke() } ?: false

    /**
     * 状态标签派生（纯函数，conditionsProvider 口径）：宿主已满足状态的事实清单，
     * 供能力图 B5 剪枝与 AI 缓存失效判断；只报事实不替 AI 决策。
     */
    fun conditions(
        runActive: Boolean,
        gatewayRunning: Boolean,
        consentPending: Boolean,
        engineResident: Boolean,
    ): List<String> = buildList {
        if (runActive) add("run:active")
        if (gatewayRunning) add("gateway:running")
        if (consentPending) add("consent:pending")
        if (engineResident) add("engine:resident")
    }

    /** 探针钩子异常隔离（观测面永不干扰业务面），失败留痕返回 null 由调用方兜底。 */
    private inline fun safeProbe(block: () -> Boolean?): Boolean? = try {
        block()
    } catch (e: Exception) {
        System.err.println("[DEGRADE] debug-facts probe: $e")
        null
    }
}
