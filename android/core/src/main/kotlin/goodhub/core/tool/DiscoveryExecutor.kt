package goodhub.core.tool

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * JIT 两级发现元工具（语义源 lib/coordinator/discovery_executor.dart，M4-T6-3，
 * F1.3，契约逐位镜像）。挂执行链最外层（SkillActivation 之前）——拦截
 * get_connected_apps / activate_server_tools / use_server，其余透传 inner。
 * 工具名无 server 前缀，不进 PermissionGateway（即不触发 L2 确认卡）。
 */

/** 云工具 schema 镜像（CloudToolSchema 对位的最小声明集）。 */
data class DiscoveryToolSchema(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject? = null,
)

class DiscoveryExecutor(
    private val router: ToolRouter,
    private val inner: ToolExecutor,
    /** serverId → 一行摘要（装配层拼，标注自动生成）。 */
    private val serverSummaries: Map<String, String>,
    /** 激活回调（UI 层落 TrackNote 等副作用；null = 无）。 */
    private val onActivation: ((String) -> Unit)? = null,
) : ToolExecutor {

    override fun execute(call: AssembledToolCall): ToolExecutionResult = when (call.name) {
        GET_CONNECTED_APPS -> listApps()
        ACTIVATE_SERVER_TOOLS -> activate(call)
        USE_SERVER -> useServer(call)
        else -> inner.execute(call)
    }

    private fun listApps(): ToolExecutionResult {
        if (router.serverIds.isEmpty()) {
            return ToolExecutionResult(content = "当前未挂载任何服务（在 ⚙ 配置 MCP 服务端点）。", isError = false)
        }
        val lines = router.serverIds.map { id ->
            "- $id: ${serverSummaries[id] ?: "(无摘要)"}${stateMark(id)}"
        }
        return ToolExecutionResult(content = "已挂载服务：\n${lines.joinToString("\n")}", isError = false)
    }

    /** 行尾状态标记：私有看槽位（占槽无标记，未锁 = use_server）；公共看激活集。 */
    private fun stateMark(id: String): String {
        if (id in router.privateServerIds) {
            return if (router.effectiveSlot == id) "" else " ［未锁定，需 use_server］"
        }
        return if (id in router.activatedServers) "" else " ［未激活，需 activate_server_tools］"
    }

    private fun parseServerId(call: AssembledToolCall): String = try {
        val args = if (call.argumentsJson.trim().isEmpty()) JsonObject()
        else JsonParser.parseString(call.argumentsJson)
        if (args.isJsonObject) {
            val v = args.asJsonObject.get("server_id")
            if (v != null && v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else ""
        } else ""
    } catch (_: Exception) {
        ""
    }

    private fun activate(call: AssembledToolCall): ToolExecutionResult {
        val args = try {
            if (call.argumentsJson.trim().isEmpty()) JsonObject()
            else JsonParser.parseString(call.argumentsJson)
        } catch (_: Exception) {
            return ToolExecutionResult(
                content = "activate_server_tools 入参 JSON 损坏（请修正后重试）",
                isError = true,
            )
        }
        val serverId = if (args.isJsonObject) args.asJsonObject.strOr("server_id") ?: "" else ""
        if (serverId.isEmpty()) {
            return ToolExecutionResult(content = "activate_server_tools 缺少 server_id 参数", isError = true)
        }
        if (serverId !in router.serverIds) {
            return ToolExecutionResult(content = "未知 server_id: $serverId（可用 get_connected_apps 查看）", isError = true)
        }
        val already = serverId in router.activatedServers
        if (serverId in router.privateServerIds) {
            // F5：私有激活与 use_server 同事务——走 pending（提交点 = ToolResultMessage
            // 落历史后 commitPendingSlot），与 use_server 同拍。
            val previous = router.activePrivateServerId
            router.commitSlotNow(serverId)
            val count = router.schemasFor(serverId).size
            return ToolExecutionResult(
                content = if (previous == serverId) {
                    "私有服务 $serverId 已在槽位（$count 个工具）。"
                } else {
                    "已激活私有服务 $serverId（$count 个工具，单一私有域）" +
                        (previous?.let { "，替换原私有域 $it" } ?: "") + "；本轮即可调用其工具。"
                },
                isError = false,
            )
        }
        router.activatedServers.add(serverId)
        if (!already) onActivation?.invoke(serverId)
        val count = router.schemasFor(serverId).size
        return ToolExecutionResult(
            content = if (already) {
                "服务 $serverId 已在激活集（$count 个工具）。"
            } else {
                "已激活服务 $serverId（$count 个工具）；后续轮次其工具（${serverId}__*）可用。"
            },
            isError = false,
        )
    }

    /** use_server：private → 抢占单一私有槽位；public → 常驻幂等激活；"all" 清空。 */
    private fun useServer(call: AssembledToolCall): ToolExecutionResult {
        val args = try {
            if (call.argumentsJson.trim().isEmpty()) JsonObject()
            else JsonParser.parseString(call.argumentsJson)
        } catch (_: Exception) {
            return ToolExecutionResult(content = "use_server 入参 JSON 损坏（请修正后重试）", isError = true)
        }
        val serverId = if (args.isJsonObject) args.asJsonObject.strOr("server_id") ?: "" else ""
        if (serverId.isEmpty()) {
            return ToolExecutionResult(content = "use_server 缺少 server_id 参数（传 \"all\" 清空私有槽位）", isError = true)
        }
        if (serverId == USE_SERVER_ALL) {
            // pending：提交点 = ToolResultMessage 落历史后
            val previous = router.activePrivateServerId
            router.commitSlotNow(null)
            return ToolExecutionResult(
                content = previous?.let {
                    "已清空私有槽位（原私有域 $it 工具摘除），本轮即时生效；公共面常驻不变。"
                } ?: "当前无激活私有域，公共面常驻不变。",
                isError = false,
            )
        }
        if (serverId !in router.serverIds) {
            return ToolExecutionResult(content = "未知 server_id: $serverId（可用 get_connected_apps 查看）", isError = true)
        }
        if (serverId !in router.privateServerIds) {
            // public 常驻（§1.6）：无槽位概念，聚焦请求降级为幂等激活。
            val already = router.activatedServers.add(serverId)
            if (already) onActivation?.invoke(serverId)
            val count = router.schemasFor(serverId).size
            return ToolExecutionResult(
                content = "服务 $serverId 为公共面（常驻，无需聚焦），$count 个工具持续可用；此操作仅做激活幂等确认。",
                isError = false,
            )
        }
        // 私有：同轮即时生效（② 2026-12-21 E2E 实证——下一轮语义叠加每轮无
        // 状态上下文，使私有服务首次写任务在对话流内不可单轮完成；提交点前移
        // 到执行点，maskTool 投影仍锚 Run 启动快照不受影响）。
        val previous = router.activePrivateServerId
        router.commitSlotNow(serverId)
        val count = router.schemasFor(serverId).size
        return ToolExecutionResult(
            content = if (previous == serverId) {
                "私有服务 $serverId 已在槽位（$count 个工具）。"
            } else {
                "已切换私有域至 $serverId（$count 个工具）" +
                    (previous?.let { "，替换原私有域 $it" } ?: "") +
                    "；本轮即可调用其工具，公共面不受影响。用 use_server(server_id: \"all\") 清空槽位。"
            },
            isError = false,
        )
    }

    private fun JsonObject.strOr(key: String): String? {
        val v = get(key) ?: return null
        return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
    }

    companion object {
        const val GET_CONNECTED_APPS = "get_connected_apps"
        const val ACTIVATE_SERVER_TOOLS = "activate_server_tools"
        const val USE_SERVER = "use_server"

        /** 解除私有槽位的保留字（公共面不受影响）。 */
        const val USE_SERVER_ALL = "all"

        private fun schema(name: String, description: String, withServerId: Boolean): DiscoveryToolSchema =
            DiscoveryToolSchema(
                name = name,
                description = description,
                parametersSchema = if (!withServerId) JsonObject() else JsonObject().apply {
                    addProperty("type", "object")
                    add("properties", JsonObject().apply {
                        add("server_id", JsonObject().apply {
                            addProperty("type", "string")
                            addProperty("description", "目标服务 id（get_connected_apps 所列）")
                        })
                    })
                    add("required", com.google.gson.JsonArray().apply { add(JsonPrimitive("server_id")) })
                },
            )

        /** 常驻元工具声明（随 AgentLoop tools 下发；L1 静默）。 */
        fun staticSchemas(): List<DiscoveryToolSchema> = listOf(
            schema(
                GET_CONNECTED_APPS,
                "列出当前已挂载的 MCP 服务（server_id 与一行摘要）。某服务的工具使用前须先 " +
                    "activate_server_tools(server_id) 激活，激活后其工具（名带 <server_id>__ 前缀）才进入可用列表。",
                withServerId = false,
            ),
            schema(
                ACTIVATE_SERVER_TOOLS,
                "激活某服务的全部工具，使其进入可用工具列表（L1 静默，后续轮次生效）。" +
                    "server_id 取 get_connected_apps 所列。",
                withServerId = true,
            ),
            schema(
                USE_SERVER,
                "切换私有服务域：私有服务独占单一槽位——激活某私有服务会替换当前私有域" +
                    "（其工具进入可用列表，前一私有域工具被摘除）；公共服务的工具常驻可用，无需切换。" +
                    "server_id 取 get_connected_apps 所列；传 \"all\" 清空私有槽位（仅保留公共面）。",
                withServerId = true,
            ),
        )
    }
}
