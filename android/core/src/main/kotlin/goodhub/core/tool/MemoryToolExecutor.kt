package goodhub.core.tool

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * 记忆读写内部工具面（语义源 lib/coordinator/memory_tool_executor.dart，
 * M4-T2，契约逐位镜像）——update_memory / query_memory，D8 三层作用域的宿主侧
 * 消费口。位置纪律：挂在 PermissionGateway 内侧（update_memory 是写操作 → L2
 * 确认卡，裁决先于执行；query_memory 只读 → L1 静默+药丸）。
 *
 * - 写入门槛（D8）：description 明示「只记稳定事实、禁记会话临时快照/易变数据」；
 * - §7.3 写后必回最新快照：update_memory 返回落库条目全字段 JSON（非成功文案）；
 *   query_memory 空命中返回结构化空集（不 isError，非错误）；
 * - 审计（N4）：自身调用写 ops.log（server='local'），失败 DEGRADE 留痕不阻断；
 *   透传调用不在此审计。
 */

/** 记忆条目镜像（MemoryStore 条目对位）。 */
data class MemoryEntryMirror(
    val id: String? = null,
    val scope: String,
    val tags: List<String>,
    val ts: String? = null,
    val content: String,
)

/** 记忆沙盒端口（生产实现 = :app 桥对 MemoryStore 的最小消费面）。 */
interface MemoryStoreMirror {
    /** 写入一条事实（scope 形态错误抛 IllegalArgumentException——模型可自纠分支）。 */
    fun remember(content: String, tags: Set<String>, scope: String): MemoryEntryMirror

    /** 全量条目（query 侧包含匹配过滤）。 */
    fun listMemories(): List<MemoryEntryMirror>

    /** ops.log 审计（server='local'）。 */
    fun audit(server: String, tool: String, ok: Boolean, error: String?)
}

class MemoryToolExecutor(
    private val inner: ToolExecutor,
    private val store: MemoryStoreMirror,
    /** 当前装配的服务绑定（仅作上下文标识，单 Server 阶段恒 goodshare）。 */
    private val serverId: String = "goodshare",
) : ToolExecutor {

    override fun execute(call: AssembledToolCall): ToolExecutionResult = when (call.name) {
        UPDATE_TOOL_NAME -> audited(call) { update(call) }
        QUERY_TOOL_NAME -> audited(call) { query(call) }
        else -> inner.execute(call)
    }

    /** 本地记忆工具的审计包装：成功/失败都落 ops.log（server='local'）。 */
    private fun audited(call: AssembledToolCall, block: () -> ToolExecutionResult): ToolExecutionResult {
        val result = block()
        try {
            store.audit(
                server = "local",
                tool = call.name,
                ok = !result.isError,
                error = if (result.isError) clip(result.content) else null,
            )
        } catch (_: Exception) {
            // DEGRADE: memory-tool: ops audit failed（审计完整性让位业务可用性）
        }
        return result
    }

    private fun update(call: AssembledToolCall): ToolExecutionResult {
        val args = parseArgs(call) ?: return badJson(UPDATE_TOOL_NAME)
        val content = args.strOr("content")
        if (content.isNullOrEmpty() || content.isBlank()) {
            return ToolExecutionResult(content = "update_memory 缺少非空 content 参数", isError = true)
        }
        val tags = mutableSetOf<String>()
        (args.get("tags") as? JsonArray)?.forEach { t ->
            if (t.isJsonPrimitive && t.asJsonPrimitive.isString && t.asString.isNotBlank()) {
                tags.add(t.asString.trim())
            }
        }
        val scope = args.strOr("scope") ?: "user"
        return try {
            val entry = store.remember(content, tags = tags, scope = scope)
            ToolExecutionResult(content = entryJson(entry).toString(), isError = false)
        } catch (e: IllegalArgumentException) {
            // §7.4 错误契约带 hint：scope 形态错误是模型可自纠分支。
            ToolExecutionResult(
                content = "update_memory 参数无效: ${e.message}（scope 须为 user 或 srv:服务名）",
                isError = true,
            )
        }
    }

    private fun query(call: AssembledToolCall): ToolExecutionResult {
        val args = parseArgs(call) ?: return badJson(QUERY_TOOL_NAME)
        val q = (args.strOr("q") ?: "").trim().lowercase()
        val scope = args.strOr("scope")
        val hits = store.listMemories().filter { e ->
            (scope == null || e.scope == scope) &&
                (q.isEmpty() || e.content.lowercase().contains(q) ||
                    e.tags.any { it.lowercase().contains(q) })
        }
        return ToolExecutionResult(content = entriesJson(hits).toString(), isError = false)
    }

    private fun parseArgs(call: AssembledToolCall): JsonObject? {
        if (call.argumentsJson.trim().isEmpty()) return JsonObject()
        return try {
            val decoded = JsonParser.parseString(call.argumentsJson)
            if (decoded.isJsonObject) decoded.asJsonObject else null
        } catch (_: Exception) {
            null
        }
    }

    private fun JsonObject.strOr(key: String): String? {
        val v = get(key) ?: return null
        return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
    }

    private fun badJson(toolName: String) = ToolExecutionResult(
        content = "$toolName 入参 JSON 损坏（请修正后重试）",
        isError = true,
    )

    private fun clip(text: String): String =
        if (text.length <= CLIP_LIMIT) text else text.substring(0, CLIP_LIMIT) + "…"

    companion object {
        const val UPDATE_TOOL_NAME = "update_memory"
        const val QUERY_TOOL_NAME = "query_memory"
        private const val CLIP_LIMIT = 200

        /** §7.3 写后必回最新快照：落库条目全字段 JSON。 */
        fun entryJson(e: MemoryEntryMirror): JsonObject = JsonObject().apply {
            addProperty("status", "ok")
            add("entry", JsonObject().apply {
                e.id?.let { addProperty("id", it) }
                addProperty("scope", e.scope)
                add("tags", JsonArray().apply { e.tags.forEach { add(JsonPrimitive(it)) } })
                e.ts?.let { addProperty("ts", it) }
                addProperty("content", e.content)
            })
        }

        fun entriesJson(hits: List<MemoryEntryMirror>): JsonObject = JsonObject().apply {
            addProperty("status", "ok")
            add("entries", JsonArray().apply {
                hits.forEach { add(entryJson(it).get("entry").asJsonObject) }
            })
            if (hits.isEmpty()) addProperty("note", "无匹配记忆条目")
        }
    }
}
