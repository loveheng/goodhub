package goodhub.core.mcp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 远程任务队列契约封装（语义源 lib/mcp/mcp_task_queue.dart，契约逐位镜像；
 * ai-app-split.md §3.2–3.4 / §3.12.4，泛化自 GoodshareTaskApi）。
 * claim_ai_task / touch_ai_task / apply_ai_result——M1 闭环任务原语。
 */

/** 远程任务队列契约工具名单源（探测锚 = claim；禁缝外重抄字面量）。 */
object McpTaskQueueContract {
    const val TOOL_CLAIM = "claim_ai_task"
    const val TOOL_TOUCH = "touch_ai_task"
    const val TOOL_APPLY = "apply_ai_result"
    const val TOOL_RELEASE = "release_ai_task"

    /** 探测锚集：tools/list 含 TOOL_CLAIM 即视为实现了本契约。 */
    const val PROBE_ANCHOR = TOOL_CLAIM
}

/**
 * claim_ai_task 返回：
 * 有任务 {status:"claimed", task_id, item_id, task_action, text, ...}
 * 无任务 {status:"idle"}
 * 条目已删/不可见 {status:"not_found", task_id, item_id, task_action, note}
 * ——宿主按 note 指引用 apply 回写收尾（接缝契约 §3.2）
 */
data class ClaimedTask(
    val taskId: String,
    val itemId: String,
    val taskAction: String,
    val text: String = "",
    val version: Int? = null,
    val humanTags: List<String>? = null,
    val blockKey: String? = null,
    val notFoundNote: String? = null,
) {
    val isIdle: Boolean get() = taskId.isEmpty()

    /** 条目已不可见分支：任务保持 processing，宿主须 apply 回写收尾。 */
    val notFound: Boolean get() = notFoundNote != null

    companion object {
        val idle = ClaimedTask(taskId = "", itemId = "", taskAction = "idle")

        fun parse(result: JsonElement?): ClaimedTask {
            // W4 验收钉·协议版本容错：违约时尽力提取回写锚（taskId/itemId）——
            // 非空锚让消费循环能对该任务单次立即回写不兼容终态（禁重试防坏任务
            // 卡死循环）；连锚都提取不到则 null（兜底=超时回收）。
            fun violation(why: String): McpProtocolException {
                var tid: String? = null
                var iid: String? = null
                if (result != null && result.isJsonObject) {
                    val t = result.asJsonObject.get("task_id")
                    val i = result.asJsonObject.get("item_id")
                    if (t != null && t.isJsonPrimitive && t.asJsonPrimitive.isString && t.asString.isNotEmpty()) tid = t.asString
                    if (i != null && i.isJsonPrimitive && i.asJsonPrimitive.isString && i.asString.isNotEmpty()) iid = i.asString
                }
                return McpProtocolException(why, taskId = tid, itemId = iid)
            }

            if (result == null || !result.isJsonObject) {
                throw violation("claim result is not an object")
            }
            val o = result.asJsonObject
            val status = o.get("status")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (status == "idle") return idle
            val taskId = o.get("task_id")
            val itemId = o.get("item_id")
            val taskAction = o.get("task_action")
            if (taskId == null || !taskId.isJsonPrimitive || !taskId.asJsonPrimitive.isString ||
                itemId == null || !itemId.isJsonPrimitive || !itemId.asJsonPrimitive.isString ||
                taskAction == null || !taskAction.isJsonPrimitive || !taskAction.asJsonPrimitive.isString
            ) {
                throw violation("claim payload violates contract §3.2")
            }
            if (status == "not_found") {
                val note = o.get("note")
                return ClaimedTask(
                    taskId = taskId.asString,
                    itemId = itemId.asString,
                    taskAction = taskAction.asString,
                    notFoundNote = if (note != null && note.isJsonPrimitive && note.asJsonPrimitive.isString) note.asString else "条目已不可见",
                )
            }
            val text = o.get("text")
            val version = o.get("version")
            if (text == null || !text.isJsonPrimitive || !text.asJsonPrimitive.isString ||
                version == null || !version.isJsonPrimitive || !version.asJsonPrimitive.isNumber
            ) {
                throw violation("claim payload violates contract §3.2")
            }
            val humanTags = o.get("human_tags")
            val blockKey = o.get("block_key")
            return ClaimedTask(
                taskId = taskId.asString,
                itemId = itemId.asString,
                taskAction = taskAction.asString,
                text = text.asString,
                version = version.asInt,
                humanTags = if (humanTags != null && humanTags.isJsonArray)
                    humanTags.asJsonArray.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }.map { it.asString }
                else null,
                blockKey = if (blockKey != null && blockKey.isJsonPrimitive && blockKey.asJsonPrimitive.isString) blockKey.asString else null,
            )
        }
    }
}

/**
 * apply_ai_result 的写入载荷（契约 §3.4：至少一个产出字段）。
 * 线上参数键用 `id`（来源工具面条目参数惯例；接缝契约 §3.4 已对齐）。
 */
data class ApplyPayload(
    val taskId: String,
    val itemId: String,
    val expectedVersion: Int? = null,
    val summaryMd: String? = null,
    val tags: List<String>? = null,
    val note: String? = null,
    val blockKey: String? = null,
) {
    fun toParams(): JsonObject = JsonObject().apply {
        addProperty("task_id", taskId)
        addProperty("id", itemId)
        expectedVersion?.let { addProperty("expected_version", it) }
        summaryMd?.let { addProperty("summary_md", it) }
        tags?.let {
            val arr = com.google.gson.JsonArray()
            it.forEach { tag -> arr.add(com.google.gson.JsonPrimitive(tag)) }
            add("tags", arr)
        }
        note?.let { addProperty("note", it) }
        blockKey?.let { addProperty("block_key", it) }
    }
}

/**
 * 任务循环门面：认领 → 心跳 → 回写（远程任务队列契约的 MCP 适配）。
 * 工具契约名不变；client 经 [McpClientFace] 注入。
 */
class McpTaskQueueApi(private val client: McpClientFace) {

    /** 释放底层 client（window-slim P1-D：调用方唯一关闭入口）。 */
    fun close() = client.close()

    /**
     * MCP 工具调用走 `tools/call` 信封（method 固定，工具名在 params.name）。
     * 工具名用来源注册的裸名（如 `claim_ai_task`）。
     *
     * 结果解包（T7 实测修复）：MCP 标准信封 {content:[{type:'text',text}], isError}，
     * 任务载荷 JSON 在首 text 块里；非 JSON 文本（如 touch 的 ok）原样返回。
     */
    fun tool(name: String, params: JsonObject? = null): JsonElement? {
        val envelope = JsonObject().apply {
            addProperty("name", name)
            add("arguments", params ?: JsonObject())
        }
        val result = client.call("tools/call", envelope)
        if (result == null || !result.isJsonObject) return result
        val o = result.asJsonObject
        val content = o.get("content") ?: return result
        if (!content.isJsonArray || content.asJsonArray.size() == 0) return result
        val first = content.asJsonArray[0]
        if (!first.isJsonObject) return result
        val f = first.asJsonObject
        val type = f.get("type")
        val text = f.get("text")
        if (type == null || !type.isJsonPrimitive || type.asString != "text" ||
            text == null || !text.isJsonPrimitive || !text.asJsonPrimitive.isString
        ) {
            return result
        }
        return try {
            JsonParser.parseString(text.asString)
        } catch (_: com.google.gson.JsonParseException) {
            text
        }
    }

    fun claim(): ClaimedTask = ClaimedTask.parse(tool(McpTaskQueueContract.TOOL_CLAIM))

    /** 推理期间每 5s 一次（含模型加载等待期）；30s 无心跳任务被回收。 */
    fun touch(taskId: String) {
        tool(McpTaskQueueContract.TOOL_TOUCH, JsonObject().apply { addProperty("task_id", taskId) })
    }

    /**
     * 放弃认领（Release 原语）：任务回 pending 立即可再认领。
     * released=false = 任务不在 processing 态。
     */
    fun release(taskId: String): Boolean {
        val r = tool(McpTaskQueueContract.TOOL_RELEASE, JsonObject().apply { addProperty("task_id", taskId) })
        return r != null && r.isJsonObject && r.asJsonObject.get("released")?.isJsonPrimitive == true &&
            r.asJsonObject.get("released").asJsonPrimitive.asBoolean
    }

    /** 返回最新条目快照（同 get_item 形状）；version_conflict 由调用方处理重试。 */
    fun apply(payload: ApplyPayload): JsonElement? {
        val hasOutput = payload.summaryMd != null || payload.tags != null || payload.note != null
        if (!hasOutput) {
            throw McpProtocolException("apply requires at least one output")
        }
        return tool(McpTaskQueueContract.TOOL_APPLY, payload.toParams())
    }
}
