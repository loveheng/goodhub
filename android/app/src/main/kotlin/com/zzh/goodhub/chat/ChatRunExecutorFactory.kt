package com.zzh.goodhub.chat

import com.google.gson.JsonObject
import goodhub.core.cloud.CloudToolSchema
import goodhub.core.tool.ToolPendingConfirmation
import goodhub.core.loop.AgentLoop
import goodhub.core.loop.AgentLoopEvent
import goodhub.core.loop.ToolResult
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.CatalogEntry
import goodhub.core.tool.GateDelegate
import goodhub.core.tool.MemoryStoreMirror
import goodhub.core.tool.DiscoveryExecutor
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
        /** 插件运行时（挂载批：每次 Run 消费挂载快照重建链——挂载/摘除/开关下次 Run 生效）。 */
        pluginRuntime: com.zzh.goodhub.mcpbridge.LocalPluginRuntime? = null,
        /** 会话绑定三态读取（会话接线批：会话 activePrivateServerId 原值——null=未绑定回退钉选 / ""=显式公共 / id=绑定）。 */
        sessionBinding: () -> String? = { null },
        /** use_server 占槽写回（2026-11-22 真机缺陷修复：占槽跨轮不持久——per-Run
         *  ToolRouter 的 pending 随 endRun 丢弃且生产 deps 链未接，会话绑定从未写回。
         *  use_server 成功后经此口直接落会话绑定，下一轮 sessionBinding 读到即持久。
         *  serverId=null = use_server("all") 清空=显式公共 ""。null = 不写回）。 */
        onUseServer: ((String?) -> Unit)? = null,
        /** Skill 注册表（批六接线：非空 = activationToolSchema 下发 + composeSystemPrompt
         *  三级 Skill 组装；null = 直通占位——语义源缺失期形状）。 */
        skillRegistry: goodhub.core.tool.SkillRegistry? = null,
        /** $ref 注水面（批七接线：非空 = hydration 层接 HydratingExecutor + localResource
         *  层接 LocalResourceToolExecutor；null = 直通占位——跨源 delegate fail-closed）。 */
        refStore: goodhub.core.ref.RefStoreCore? = null,
        resourceStore: goodhub.core.ref.ResourceStorePort? = null,
        /** 远程端点运行时（接线③：快照与本地插件合并消费——挂载/卸载下次 Run 生效）。 */
        remoteRuntime: com.zzh.goodhub.mcpbridge.RemoteServerRuntime? = null,
    ): ChatRunExecutor {
        return object : ChatRunExecutor {
            private val adapterRef = arrayOfNulls<ChatRunEngineAdapter>(1)
            private val loopRef = arrayOfNulls<AgentLoop>(1)

            override fun run(
                systemPrompt: String,
                userPrompt: String,
                sink: ChatStatusController,
            ): List<AgentLoopEvent> {
                // 每 Run 消费挂载快照（旧 Dart assemble per-Run 同构；快照内 Run 稳定）。
                val snapshot = com.zzh.goodhub.mcpbridge.RemoteServerRuntime.merge(
                    pluginRuntime?.snapshot(),
                    remoteRuntime?.snapshot(),
                )
                val chainExecutor = buildGuardedChain(
                    gateDelegate, memoryStore, onNotice, snapshot, sessionBinding(), null, skillRegistry,
                    refStore, resourceStore,
                )
                // 批六：三级 Skill system prompt 组装（Dart composeSystemPrompt 镜像）——
                // base 前置 + Global/appScoped/已激活 On-Demand 分层注入 + 可激活清单。
                val composedSystem = skillRegistry?.composeSystemPrompt(
                    base = systemPrompt,
                    publicServerIds = snapshot.faces.keys.filter { it !in snapshot.privateServerIds },
                    activePrivateSlotId = sessionBinding()?.takeIf { it.isNotEmpty() },
                ) ?: systemPrompt
                val adapter = ChatRunEngineAdapter(
                    engineFace = engineFace,
                    tools = (if (memoryStore != null) memoryToolSchemas() else emptyList()) +
                        discoveryToolSchemas() +
                        (skillRegistry?.let { activationToolSchema(it) } ?: emptyList()) +
                        snapshotToolSchemas(snapshot),
                    systemPrompt = composedSystem,
                    userPrompt = userPrompt,
                )
                adapterRef[0] = adapter
                val loop = AgentLoop(
                    engine = adapter,
                    // ③（2026-12-21 E2E 实证）：缺省 8 轮在多工具编排（读盘点+私有域
                    // 重试）下不足以收敛，撞上限即整个 run 失败——云端编排提额至 16。
                    maxTurns = 16,
                    executor = { call ->
                        // Loop ToolCall → 链 AssembledToolCall 形状适配（#29 补线：
                        // argumentsJson 随聚合结算帧全量透传，禁再截断为 "{}"）。
                        val r = chainExecutor.execute(
                            AssembledToolCall(id = call.id, name = call.name, argumentsJson = call.argumentsJson),
                        )
                        // use_server 占槽写回（2026-11-22 真机缺陷修复）：成功即落
                        // 会话绑定（跨轮持久）；"all" 清空 = 显式公共（""）。
                        if (call.name == goodhub.core.tool.DiscoveryExecutor.USE_SERVER && !r.isError) {
                            onUseServer?.invoke(parseUseServerTarget(call.argumentsJson))
                        }
                        ToolResult(content = r.content, isError = r.isError)
                    },
                    // 轮内即时回填（2026-11-21 验收③修）：ToolResult 必须在下一轮 send 前
                    // 入 transcript——等 run 返回后重放事件再补挂会缺中间轮结果。
                    onToolResult = { call, result -> adapter.appendToolResult(call, result) },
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
     * 插件面经 [pluginSnapshot] 消费运行时快照（单一 owner = LocalPluginRuntime，
     * 禁消费点就地构造连接）：faces 入 ToolRouter、connections 入 Guarded 层、
     * summaries 入 DiscoveryExecutor；本地插件全部进 privateServerIds（私有≠免
     * 隔离，单槽门控），公共服务（无）默认全激活；钉选默认私有 = 会话绑定。
     */
    /** internal = 向量测试可见（链路序与 L2 裁决先于执行断言面）。 */
    internal fun buildGuardedChain(
        gateDelegate: GateDelegate?,
        memoryStore: MemoryStoreMirror?,
        onNotice: ((ToolNotice) -> Unit)?,
        pluginSnapshot: com.zzh.goodhub.mcpbridge.LocalPluginRuntime.Snapshot? = null,
        /** 会话绑定三态原值（null=未绑定回退钉选 / ""=显式公共 / id=会话覆盖钉选）。 */
        sessionBound: String? = null,
        /** 外置会话豁免集（网关会话批：跨请求共享「记住该工具」，owner=网关生命周期）。 */
        sharedSessionGrants: MutableSet<String>? = null,
        /** Skill 注册表（批六接线：null = skillActivation 直通——语义源缺失期形状）。 */
        skillRegistry: goodhub.core.tool.SkillRegistry? = null,
        /** $ref 注水面（批七接线：非空 = hydration 层接 HydratingExecutor + localResource
         *  层接 LocalResourceToolExecutor；null = 直通占位——跨源 delegate fail-closed）。 */
        refStore: goodhub.core.ref.RefStoreCore? = null,
        resourceStore: goodhub.core.ref.ResourceStorePort? = null,
    ): ToolExecutor {
        val router = goodhub.core.tool.ToolRouter(
            pluginSnapshot?.faces ?: emptyMap(),
            privateServerIds = pluginSnapshot?.privateServerIds ?: emptySet(),
        )
        // 默认激活全部非私有服务（§1.6 常驻口径；本地插件走私有单槽门控）。
        router.activatedServers.addAll(router.serverIds.filter { it !in router.privateServerIds })
        // 会话绑定三态合并（Dart ConversationSession 语义镜像）：
        // 显式公共（""）→ 解除私有槽；会话绑定（id）→ 覆盖钉选；未绑定（null）→ 钉选回退。
        router.activePrivateServerId = when {
            sessionBound == null -> pluginSnapshot?.defaultPrivateId
            sessionBound.isEmpty() -> null
            else -> sessionBound
        }
        val gatewayRef = arrayOfNulls<PermissionGateway>(1)
        val chain = com.zzh.goodhub.mcpbridge.composeLocalToolChain(
            connections = pluginSnapshot?.connections ?: emptyMap(),
            router = router,
            // 批六接线：skillRegistry 非空时 SkillActivation 层接实现（activate_skill
            // 拦截）；null 保持直通（语义源缺失期形状）。Hydration 层另批（RefStoreCore
            // 生产实现缺口）。
            skillActivation = if (skillRegistry != null) {
                ToolExecutorLayer { inner ->
                    goodhub.core.tool.SkillActivationExecutor(
                        inner = inner,
                        registry = { name -> skillRegistry.activate(name) },
                    )
                }
            } else {
                ToolExecutorLayer { inner -> inner }
            },
            hydration = if (refStore != null) {
                ToolExecutorLayer { inner ->
                    // 跨源 delegate（批八：L2 确认卡对接——展示注水后摘要禁盲签，
                    // GateDelegate 同源复用；gateDelegate null = 无人值守 fail-closed，
                    // D4 同构口径；同源静默注水不受影响）。
                    goodhub.core.ref.HydratingExecutor(
                        inner = inner,
                        refStore = refStore,
                        crossSourceDelegate = gateDelegate?.let { gate ->
                            goodhub.core.ref.CrossSourceDelegate { handle, from, to, preview ->
                                val args = JsonObject().apply {
                                    addProperty("handle", handle)
                                    addProperty("from_server", from)
                                    addProperty("to_server", to)
                                    addProperty("preview", preview)
                                }
                                gate.confirm(
                                    ToolPendingConfirmation(
                                        toolName = "跨源注水（$from → $to）",
                                        argumentsJson = args.toString(),
                                    ),
                                ).approved
                            }
                        },
                    )
                }
            } else {
                ToolExecutorLayer { inner -> inner }
            },
            localResource = resourceStore?.let { store ->
                ToolExecutorLayer { i -> goodhub.core.ref.LocalResourceToolExecutor(inner = i, store = store) }
            },
            gatewayFactory = { inner ->
                PermissionGateway(
                    inner = inner,
                    delegate = gateDelegate,
                    onNotice = onNotice,
                    sessionGrantsStore = sharedSessionGrants,
                ).also { gatewayRef[0] = it }
            },
            memoryTool = if (memoryStore != null) {
                ToolExecutorLayer { inner -> MemoryToolExecutor(inner = inner, store = memoryStore) }
            } else {
                ToolExecutorLayer { inner -> inner }
            },
            serverSummaries = pluginSnapshot?.summaries ?: emptyMap(),
        )
        // 注解目录（classify 裁决源）：本地记忆工具族 hints + 插件工具 annotations
        // 原文（前缀名对齐调用面——readOnlyHint=false 写操作 → L2 确认卡）。
        gatewayRef[0]?.loadCatalog(memoryCatalog() + pluginCatalog(pluginSnapshot))
        return chain.executor
    }

    /** 插件工具注解目录（前缀名 → annotations 原文；网关 classify 裁决源）。 */
    private fun pluginCatalog(
        snapshot: com.zzh.goodhub.mcpbridge.LocalPluginRuntime.Snapshot?,
    ): List<CatalogEntry> {
        snapshot ?: return emptyList()
        return snapshot.faces.flatMap { (sid, face) ->
            face.cachedSchemas.map { s ->
                object : CatalogEntry {
                    override val name = goodhub.core.tool.ToolRouter.prefixed(sid, s.name)
                    override val annotations = s.annotations
                }
            }
        }
    }

    /** 插件工具 → 引擎声明面（前缀名 + inputSchema 反序列化；G5 规范序列化由 schema 层承载）。 */
    fun snapshotToolSchemas(
        snapshot: com.zzh.goodhub.mcpbridge.LocalPluginRuntime.Snapshot?,
    ): List<CloudToolSchema> {
        snapshot ?: return emptyList()
        val gson = com.google.gson.Gson()
        return snapshot.faces.flatMap { (sid, face) ->
            face.cachedSchemas.map { s ->
                CloudToolSchema(
                    name = goodhub.core.tool.ToolRouter.prefixed(sid, s.name),
                    description = s.description,
                    parametersSchema = s.parametersSchema?.let {
                        runCatching { @Suppress("UNCHECKED_CAST") gson.fromJson<Map<String, Any?>>(it, MutableMap::class.java) }.getOrNull()
                    } ?: emptyMap(),
                )
            }
        }
    }

    /** PC 网关 tools/list 投影（海关 F1.9：只回 shared；前缀名 + inputSchema）。
     *  ②③：[sessionPrivateId] 非空 = 该连接已占槽该私有域——其全量工具进面
     *  （绑定即信任边界，Dart 版投影管道豁免一同语义；宿主内部机主视图除外）。 */
    fun gatewayToolSchemas(
        snapshot: com.zzh.goodhub.mcpbridge.LocalPluginRuntime.Snapshot?,
        sessionPrivateId: String? = null,
    ): List<goodhub.core.tool.ToolSchemaMirror> {
        snapshot ?: return emptyList()
        return snapshot.faces.flatMap { (sid, face) ->
            face.cachedSchemas
                .filter { it.visibility == "shared" || (sessionPrivateId != null && sid == sessionPrivateId) }
                .map { s ->
                    s.copy(name = goodhub.core.tool.ToolRouter.prefixed(sid, s.name))
                }
        }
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

    /** activate_skill 元工具声明 → CloudToolSchema（:core JsonObject 形状转换；
     *  description 与参数 schema 原样透传——§7 L1 静默 readOnlyHint 由网关注解目录承载）。 */
    private fun activationToolSchema(registry: goodhub.core.tool.SkillRegistry): List<CloudToolSchema> {
        val gson = com.google.gson.Gson()
        val s = registry.activationToolSchema()
        val params = runCatching {
            @Suppress("UNCHECKED_CAST")
            gson.fromJson<Map<String, Any?>>(
                s.getAsJsonObject("parametersSchema"),
                MutableMap::class.java,
            ) as? Map<String, Any?>
        }.getOrNull() ?: emptyMap()
        return listOf(
            CloudToolSchema(
                name = s.get("name").asString,
                description = s.get("description").asString,
                parametersSchema = params,
            ),
        )
    }

    /** use_server 参数解析：server_id → 会话绑定目标（"all" → null 清空 = 显式公共）。
     *  仅在调用成功后调用（失败路径 isError 已把守，非法形状兜底显式公共）。 */
    internal fun parseUseServerTarget(argumentsJson: String): String? {
        val args = runCatching {
            com.google.gson.JsonParser.parseString(argumentsJson.trim().ifEmpty { "{}" }).asJsonObject
        }.getOrNull() ?: return ""
        val v = args.get("server_id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        return when {
            v == DiscoveryExecutor.USE_SERVER_ALL -> null // 清空槽位 = 显式公共
            v == null -> "" // 缺 server_id：兜底显式公共（不回退钉选）
            else -> v
        }
    }

    /** 发现元工具 schema 声明（Dart discovery_executor staticSchemas 契约镜像：
     * 常驻下发不条件化——listApps 自带「未挂载任何服务」诚实回告）。 */
    private fun discoveryToolSchemas(): List<CloudToolSchema> {
        val gson = com.google.gson.Gson()
        return goodhub.core.tool.DiscoveryExecutor.staticSchemas().map { s ->
            CloudToolSchema(
                name = s.name,
                description = s.description,
                parametersSchema = s.parametersSchema?.let {
                    @Suppress("UNCHECKED_CAST")
                    runCatching { gson.fromJson<Map<String, Any?>>(it, MutableMap::class.java) }.getOrNull()
                } ?: emptyMap(),
            )
        }
    }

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
