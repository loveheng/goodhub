package com.zzh.goodhub.chat

import goodhub.core.cloud.CloudToolSchema
import goodhub.core.loop.AgentLoop
import goodhub.core.loop.AgentLoopEvent
import goodhub.core.loop.ToolResult
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.CatalogEntry
import goodhub.core.tool.GateDelegate
import goodhub.core.tool.MemoryStoreMirror
import goodhub.core.tool.MemoryToolExecutor
import goodhub.core.tool.PermissionGateway
import goodhub.core.tool.ToolExecutor
import goodhub.core.tool.ToolExecutorLayer
import goodhub.core.tool.ToolNotice
import goodhub.core.tool.composeToolExecutorChain
import com.zzh.goodhub.mcpbridge.composeLocalToolChain
import com.zzh.goodhub.ui.chat.ChatRunExecutor
import com.zzh.goodhub.ui.chat.ChatStatusController
import kotlinx.coroutines.Dispatchers

/**
 * ChatRunExecutor 生产装配（P5｜3 混合推理接线 + 架构债 #29 Guarded 层补线）：
 *
 * - 引擎面 = [ChatRunEngineAdapter]（EngineFace hybrid send → :core Engine 轮接口，
 *   轮间 transcript 自持 + ToolResult 回填配对）；
 * - 执行面 = **composeLocalToolChain 装配的 Guarded 链**（T6 链路序唯一 owner，
 *   L2 裁决先于执行）：Guarded → Discovery → SkillActivation(直通) →
 *   Hydration(直通) → **Gateway(PermissionGateway)** → MemoryTool → ToolRouter 兜底
 *   （未挂载服务的前缀工具显式拒绝，禁静默透传）；
 * - 记忆工具面（update_memory=L2 确认卡 / query_memory=L1 静默）为当前生产链
 *   首个真实可执行工具族——L2 触发链经 [GateDelegate] 弹真实确认卡（AppGateDelegate）；
 * - 注解目录（classify 裁决源）：update_memory readOnlyHint=false（Dart 口径
 *   F4.4 镜像）/ query_memory readOnlyHint=true；
 * - Skill 覆写/Hydration/$ref 面**直通**（未随收口批接线，挂位已留）；
 * - 端路（DeviceLeg）随混合路由接线后并入同一适配器面。
 *
 * 装配依赖以注入位承载（引擎面工厂由装配面提供；本类不持引擎单例——
 * EngineSlot 单槽纪律见 memory 2026-11-05 口径）。
 */
object ChatRunExecutorFactory {

    /** 云路直连执行器（EngineFace 注入：生产 = CloudLeg hybrid send 面）。 */
    fun cloudDirect(
        engineFace: ChatRunEngineAdapter.EngineFace,
        /** L2 确认卡委托（生产 = AppGateDelegate；null = headless fail-closed 恒拒绝）。 */
        gateDelegate: GateDelegate? = null,
        /** 记忆沙盒（null = 不挂记忆工具面）。 */
        memoryStore: MemoryStoreMirror? = null,
        /** L1 放行/会话豁免药丸通告（null = 静默）。 */
        onNotice: ((ToolNotice) -> Unit)? = null,
        /** 中止联动钩子（余项接线批：abort → :engine cancelActive 链；null = 仅 Loop 中止）。 */
        onAbort: (() -> Unit)? = null,
    ): ChatRunExecutor {
        val chainExecutor = buildGuardedChain(gateDelegate, memoryStore, onNotice)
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
                    tools = if (memoryStore != null) memoryToolSchemas() else emptyList(),
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                )
                adapterRef[0] = adapter
                val loop = AgentLoop(
                    engine = adapter,
                    executor = { call ->
                        // Loop ToolCall → 链 AssembledToolCall 形状适配（#29 补线：
                        // argumentsJson 随聚合结算帧全量透传，禁再截断为 "{}"）。
                        val r = chainExecutor.execute(
                            AssembledToolCall(id = call.id, name = call.name, argumentsJson = call.argumentsJson),
                        )
                        ToolResult(content = r.content, isError = r.isError)
                    },
                )
                loopRef[0] = loop
                return loop.run(systemPrompt, userPrompt)
            }

            override fun abort() {
                loopRef[0]?.abort()
                // abort → cancelActive 链（余项接线批）：Loop 中止只停止轮推进，
                // 端侧在途生成仍在 :engine 单执行槽跑——同步取消防孤儿生成空跑
                // （Dart on_device_engine_adapter 双层控制器取消联动同语义）。
                onAbort?.invoke()
            }

            /** ToolResult 回填钩子（桥面 LoopToolCallFinished 映射时调用：配对语义）。 */
            override fun appendToolResult(call: goodhub.core.loop.ToolCall, result: goodhub.core.loop.ToolResult) {
                adapterRef[0]?.appendToolResult(call, result)
            }
        }
    }

    /**
     * Guarded 链装配（链路序唯一 owner = composeLocalToolChain，禁调用点手工包裹）。
     * 服务连接面当前为空（插件挂载随 mcpbridge 装配批接线）；ToolRouter 空面兜底 =
     * 前缀工具显式拒绝（话术带自纠指引）。
     */
    /** internal = 向量测试可见（链路序与 L2 裁决先于执行断言面）。 */
    internal fun buildGuardedChain(
        gateDelegate: GateDelegate?,
        memoryStore: MemoryStoreMirror?,
        onNotice: ((ToolNotice) -> Unit)?,
    ): ToolExecutor {
        val router = goodhub.core.tool.ToolRouter(emptyMap())
        val gatewayRef = arrayOfNulls<PermissionGateway>(1)
        val chain = composeLocalToolChain(
            connections = emptyMap(),
            router = router,
            // Skill 覆写面 / $ref 注水面未随收口批接线：直通层占位（挂位已留）。
            skillActivation = ToolExecutorLayer { inner -> inner },
            hydration = ToolExecutorLayer { inner -> inner },
            gatewayFactory = { inner ->
                PermissionGateway(inner = inner, delegate = gateDelegate, onNotice = onNotice)
                    .also { gatewayRef[0] = it }
            },
            memoryTool = if (memoryStore != null) {
                ToolExecutorLayer { inner -> MemoryToolExecutor(inner = inner, store = memoryStore) }
            } else {
                ToolExecutorLayer { inner -> inner }
            },
        )
        // 注解目录（classify 裁决源）：本地记忆工具族 hints（Dart memory_tool_executor
        // 声明口径镜像——update_memory 写操作 → L2 确认卡；query_memory 只读 → L1）。
        gatewayRef[0]?.loadCatalog(memoryCatalog())
        return chain.executor
    }

    /** 记忆工具注解目录（CatalogEntry 最小面）。 */
    private fun memoryCatalog(): List<CatalogEntry> = listOf(
        object : CatalogEntry {
            override val name = MemoryToolExecutor.UPDATE_TOOL_NAME
            override val annotations = mapOf<String, Any?>("readOnlyHint" to false)
        },
        object : CatalogEntry {
            override val name = MemoryToolExecutor.QUERY_TOOL_NAME
            override val annotations = mapOf<String, Any?>("readOnlyHint" to true)
        },
    )

    /** 记忆工具 schema 声明（Dart memory_tool_executor.tools 口径镜像，description 原样）。 */
    private fun memoryToolSchemas(): List<CloudToolSchema> = listOf(
        CloudToolSchema(
            name = MemoryToolExecutor.UPDATE_TOOL_NAME,
            description = "把一条稳定事实写入宿主长期记忆。适用：用户偏好、既往教训、" +
                "环境约束。严禁记录会话临时状态与易变数据快照（如「刚修改了某条目」——" +
                "数据类信息应让用户经资源实时读取，写入记忆会过时误导）；同主题多条事实" +
                "优先合并为一次调用，勿逐条碎写；scope 按事实归属填：与任何服务无关填 " +
                "user，专属于某服务填 srv:服务名。",
            parametersSchema = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "content" to mapOf(
                        "type" to "string",
                        "description" to "一条独立事实（一句话为宜，自含上下文）",
                    ),
                    "tags" to mapOf(
                        "type" to "array",
                        "items" to mapOf("type" to "string"),
                        "description" to "可选标签（如 pref / ui / task）",
                    ),
                    "scope" to mapOf(
                        "type" to "string",
                        "description" to "作用域：user（默认，全局事实）或 srv:服务名（服务专属事实，该服务卸载时会随之清除）",
                    ),
                ),
                "required" to listOf("content"),
            ),
        ),
        CloudToolSchema(
            name = MemoryToolExecutor.QUERY_TOOL_NAME,
            description = "按关键词检索宿主长期记忆（只读）。适用：回忆用户偏好、" +
                "既往教训、检索注入预算外被截断的早期记忆。实时数据不要查记忆——" +
                "用资源读取拿当前值。",
            parametersSchema = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "q" to mapOf(
                        "type" to "string",
                        "description" to "关键词（对正文与标签做包含匹配；缺省 = 全部）",
                    ),
                    "scope" to mapOf(
                        "type" to "string",
                        "description" to "可选过滤：user 或 srv:服务名",
                    ),
                ),
            ),
        ),
    )

    /** 主线程调度统一面（真机 UI 流在主线程；loop.run 为阻塞语义，调用面自持协程上下文）。 */
    val mainDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Main
}
