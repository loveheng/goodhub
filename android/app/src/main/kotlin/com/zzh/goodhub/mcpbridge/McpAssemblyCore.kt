package com.zzh.goodhub.mcpbridge

/**
 * McpAssembly Kotlin 对位（语义源 lib/coordinator/mcp_runtime.dart McpAssembly，
 * 生命周期契约逐位镜像；native-migration §4.2 合流三步之「装配枢纽重写」）。
 *
 * 装配依赖（AgentLoop/ToolRouter/RefStore/PlanRunState 等 coordinator 类型）的
 * 原生化分批推进——本件以镜像端口承载 **Run 收口生命周期契约**，具体类型由
 * 装配方 implements 注入：
 * - abort 遍历**全部** face 取消在途（不依赖「当前哪个 face 在跑」的偶然性）；
 * - close 幂等（多次调用仅首次生效）：abort → connections.stop → 借用面摘监听
 *   （不关 client——client 归共享能力源所有）→ faces client.close → refStore 释放；
 * - 内部失败 DEGRADE 留痕、不抛穿 finally。
 */

/** face 镜像端口（生产实现 = coordinator 侧 McpToolFace 对位）。 */
interface FaceMirror {
    /** 中断在途（同步完成、可重复）；reason 只用于 cancel notify。 */
    fun cancelActiveRequest(reason: String)
    /** 借用面摘除监听器（close 专用；client 归源，禁 close）。 */
    fun removeProgressListener(listener: ProgressCallback)
    /** 释放底层 client（close 专用）。 */
    fun closeClient()
}

/** 进度监听器句柄（ToolProgressCallback 对位；测试用可辨识假件）。 */
fun interface ProgressCallback {
    fun onProgress(toolName: String, progress: Double, total: Double?, message: String?)
}

/** 连接镜像端口（生产实现 = McpConnection 对位；stop 不关底层传输为既有债）。 */
interface ConnectionMirror {
    fun stop()
}

/** Run 级资源镜像端口（RefStore 对位：expireAll + dispose）。 */
interface RefStoreMirror {
    suspend fun expireAll()
    fun dispose()
}

/** 会话级编排状态镜像端口（PlanRunState 对位：endRun 幂等，无活跃计划 no-op）。 */
fun interface PlanRunStateMirror {
    fun endRun()
}

class McpAssemblyCore(
    /** 中断在途：loop.abort() 无参（T5a 契约）；reason 只用于 cancel notify。 */
    private val abortLoop: () -> Unit,
    private val faces: List<FaceMirror>,
    private val connections: List<ConnectionMirror>,
    /** 借用面 → 本会话进度监听器（Contract 件）：close 摘除；client 归源。 */
    private val borrowedListeners: Map<FaceMirror, ProgressCallback> = emptyMap(),
    private val refStore: RefStoreMirror,
    /** Run 收口（编排 B1，含 abort 路径）；null = 无编排态。 */
    private val planState: PlanRunStateMirror? = null,
) {
    private var closed = false

    val isClosed: Boolean get() = closed

    /**
     * 中断在途（同步完成、可重复）：遍历全部 face 发 cancel notify + loop.abort()。
     * 实现约束（T5a）：cancelActiveRequest 同步 void（内部异步禁等待）。
     */
    fun abort(reason: String) {
        if (closed) return
        for (f in faces) {
            f.cancelActiveRequest(reason)
        }
        abortLoop()
    }

    /**
     * 释放（幂等，多次调用仅首次生效）：abort → connections.stop() → 借用面摘
     * 监听（不关 client）→ client.close() → refStore 释放。内部失败 DEGRADE
     * 留痕、不抛穿 finally。
     */
    suspend fun close() {
        if (closed) return
        closed = true
        abort(reason = "closed")
        // Run 收口（编排 B1，含 abort 路径）：planGrant 销毁 + pending→skipped + 聚合卡。
        planState?.endRun()
        for (c in connections) {
            try {
                c.stop()
            } catch (e: Exception) {
                // DEGRADE: connection.stop failed（不抛穿 finally）
            }
        }
        // 借用面（Contract 件）：只摘本会话监听器，**不 close**——client 归共享
        // 能力源所有，源侧统一管理释放。
        for ((face, listener) in borrowedListeners) {
            try {
                face.removeProgressListener(listener)
            } catch (e: Exception) {
                // DEGRADE: borrowed listener remove failed
            }
        }
        for (f in faces) {
            try {
                f.closeClient()
            } catch (e: Exception) {
                // DEGRADE: client.close failed
            }
        }
        try {
            refStore.expireAll()
            refStore.dispose()
        } catch (e: Exception) {
            // DEGRADE: refStore release failed
        }
    }
}
