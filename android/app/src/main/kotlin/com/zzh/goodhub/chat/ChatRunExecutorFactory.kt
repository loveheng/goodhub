package com.zzh.goodhub.chat

import goodhub.core.loop.AgentLoop
import goodhub.core.loop.AgentLoopEvent
import goodhub.core.loop.ToolResult
import goodhub.core.tool.RejectingFallbackExecutor
import com.zzh.goodhub.ui.chat.ChatRunExecutor
import com.zzh.goodhub.ui.chat.ChatStatusController
import kotlinx.coroutines.Dispatchers

/**
 * ChatRunExecutor 生产装配（P5｜3 混合推理接线）：云路直连面——
 *
 * - 引擎面 = [ChatRunEngineAdapter]（EngineFace hybrid send → :core Engine 轮接口，
 *   轮间 transcript 自持 + ToolResult 回填配对）；
 * - 执行面 = 兜底拒绝链起步（RejectingFallbackExecutor：未接入的工具显式拒绝，
 *   禁静默透传）——LocalToolChain 生产执行面接线随 P5 收口批深化；
 * - 端路（DeviceLeg）随混合路由接线后并入同一适配器面。
 *
 * 装配依赖以注入位承载（引擎面工厂由装配面提供；本类不持引擎单例——
 * EngineSlot 单槽纪律见 memory 2026-11-05 口径）。
 */
object ChatRunExecutorFactory {

    /** 云路直连执行器（EngineFace 注入：生产 = CloudLeg hybrid send 面）。 */
    fun cloudDirect(engineFace: ChatRunEngineAdapter.EngineFace): ChatRunExecutor {
        return object : ChatRunExecutor {
            private val adapterRef = arrayOfNulls<ChatRunEngineAdapter>(1)
            private val loopRef = arrayOfNulls<AgentLoop>(1)

            override fun run(
                systemPrompt: String,
                userPrompt: String,
                sink: ChatStatusController,
            ): List<AgentLoopEvent> {
                val adapter = ChatRunEngineAdapter(
                    engineFace = engineFace,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                )
                adapterRef[0] = adapter
                val loop = AgentLoop(
                    engine = adapter,
                    executor = { call ->
                        // 兜底拒绝链不消费参数：ToolCall → AssembledToolCall 形状适配。
                        val r = RejectingFallbackExecutor().execute(
                            goodhub.core.tool.AssembledToolCall(id = call.id, name = call.name, argumentsJson = "{}"),
                        )
                        ToolResult(content = r.content, isError = r.isError)
                    },
                )
                loopRef[0] = loop
                return loop.run(systemPrompt, userPrompt)
            }

            override fun abort() {
                loopRef[0]?.abort()
            }

            /** ToolResult 回填钩子（桥面 LoopToolCallFinished 映射时调用：配对语义）。 */
            override fun appendToolResult(call: goodhub.core.loop.ToolCall, result: goodhub.core.loop.ToolResult) {
                adapterRef[0]?.appendToolResult(call, result)
            }
        }
    }

    /** 主线程调度统一面（真机 UI 流在主线程；loop.run 为阻塞语义，调用面自持协程上下文）。 */
    val mainDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Main
}
