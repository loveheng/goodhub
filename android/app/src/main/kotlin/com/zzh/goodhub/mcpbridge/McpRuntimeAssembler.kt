package com.zzh.goodhub.mcpbridge

import goodhub.core.cloud.CloudChatRequest
import goodhub.core.cloud.CloudStreamEvent
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolSchemaMirror

/**
 * McpRuntime.assemble 主入口编排面 Kotlin 对位（语义源
 * lib/coordinator/mcp_runtime.dart assemble/_assembleInner 主编排段，契约逐位
 * 镜像；native-migration P3 剩余面之「McpRuntime.assemble 主入口编排」增量件，
 * design §4.2 合流三步之「装配枢纽重写」）。
 *
 * 编排序（与 Dart 同构）：
 * 1. 端点/本地插件挂载（[MountAssembler]：协商 + 能力目录 + 失败即关内聚）；
 * 2. Run 级 `$ref` 池（close 即焚）；
 * 3. 本机工具执行链（composeLocalToolChain 对位，注入端口）；
 * 4. hybrid 引擎装配（engineAssembler 注入位——ByokStore/PiiFence/
 *    FencedCloudEngine/DeviceLeg 族已抽纯，平台面经此单点接线；
 *    每次 Run 一次围栏映射会话，D2）；
 * 5. AgentLoop 构造（loopFactory 注入位，:core loop 镜像消费）；
 * 6. 产出 McpAssembly 快照（abort/close 生命周期契约由 McpAssemblyCore 承载）。
 *
 * **装配中途失败回收契约**（Dart assemble try-finally 语义）：第 N 步抛错 →
 * 回收已建 clients/refStore → 原样上抛。借用面（Contract 件）不入回收表——
 * 失败清理不碰源侧 client（跨消费者取消是踩踏）。
 *
 * path_provider 渗透（tempDir/documentsDir）一律构造注入（design §4.2 纪律），
 * 本件零平台 API 直连。
 */
class McpRuntimeAssembler(
    /** 挂载循环装配器（端点/本地插件 mount 单源；partialClients/borrowed 面内聚）。 */
    private val mountAssembler: MountAssembler,
    /** 本机工具执行链装配（composeLocalToolChain 对位）。 */
    private val chainComposer: () -> ToolChain,
    /** Run 级 $ref 池供给（RefStore 对位；close 即焚）。 */
    private val refStoreFactory: () -> RefStoreMirror,
    /** hybrid 引擎装配注入位（每次 Run 一次围栏映射会话，D2）。 */
    private val engineAssembler: suspend () -> EngineFace,
    /** AgentLoop 构造注入位（引擎 + 执行链在场的合流点）。 */
    private val loopFactory: (engine: EngineFace, chain: ToolChain) -> LoopFace,
) {

    /** hybrid 引擎最小面（Dart HybridCloudEngine.name/send 镜像）。 */
    interface EngineFace {
        val name: String
        fun send(request: CloudChatRequest, onActivity: (() -> Unit)?): List<CloudStreamEvent>
    }

    /** 本机工具执行链快照（executor + gateway 目录面）。 */
    interface ToolChain {
        fun execute(call: AssembledToolCall): ToolExecutionResult
        fun loadCatalog(schemas: List<ToolSchemaMirror>)
        fun focusedSchemas(): List<ToolSchemaMirror>
    }

    /** AgentLoop 最小消费面（abort/close 生命周期已由 McpAssemblyCore 统一编排）。 */
    interface LoopFace {
        val engineName: String
    }

    /** 装配快照（Run 句柄）：loop + 装配核。 */
    data class McpAssembly(val loop: LoopFace, val core: McpAssemblyCore)

    /**
     * 装配主入口：中途失败回收已建资源后原样上抛（装配异常路径契约）。
     */
    suspend fun assemble(): McpAssembly {
        val partialRefStores = mutableListOf<RefStoreMirror>()
        try {
            // —— T6-2 多连接池：挂载循环（协商 + 能力目录；失败即关已内聚）——
            // 借用面（Contract 件）按 serverId 排除于 assembly faces：close 不关、
            // abort 不取消——client 归共享能力源所有（borrowedListeners 契约）。
            val ownedFaces = mountAssembler.faces
                .filterKeys { it !in mountAssembler.borrowedServerIds }
                .values
            // —— Run 级 $ref 池（短会话，close 即焚）——
            val refStore = refStoreFactory().also { partialRefStores.add(it) }
            // —— 本机工具执行链（链路序唯一 owner = local_tool_chain）——
            val chain = chainComposer()
            // —— hybrid 引擎装配（每次 Run 一次围栏映射会话）——
            val engine = engineAssembler()
            // —— AgentLoop 合流 ——
            val loop = loopFactory(engine, chain)
            val assembly = McpAssemblyCore(
                abortLoop = {},
                faces = ownedFaces.toList(),
                connections = emptyList(),
                refStore = refStore,
            )
            return McpAssembly(loop, assembly)
        } catch (e: Exception) {
            // 装配中途失败：回收已建客户端/RefStore（connection stop 由
            // MountAssembler 失败即关内聚）；内部失败 DEGRADE 留痕不抛穿。
            for (c in mountAssembler.partialClients) {
                try {
                    c.close()
                } catch (ce: Exception) {
                    // DEGRADE: partial client.close failed（不抛穿 finally）
                }
            }
            for (r in partialRefStores) {
                try {
                    r.expireAll()
                    r.dispose()
                } catch (re: Exception) {
                    // DEGRADE: partial refStore release failed（不抛穿 finally）
                }
            }
            throw e
        }
    }
}
