package goodhub.core.ref

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor

/**
 * $ref 注水拦截（语义源 lib/coordinator/ref_hydrator.dart，M2.5-T4，
 * ToolExecutor 装饰器，契约逐位镜像）。
 *
 * - 语义写死：句柄是模型侧行话，翻译责任在网关——目标 Server 永只见真实
 *   数据、永不见 `$ref` 字符串（注水在内存内完成，重编码后零句柄残留）；
 * - 同源：静默注水；跨源：挂 [CrossSourceDelegate] 联合授权（展示注水后摘要，
 *   禁盲签）——delegate 缺省或拒绝一律 fail-closed 不执行；
 * - 查无/过期/伪造句柄：立即 isError 回填不执行（C-2 定案：禁挂起等待）；
 * - 整值匹配口径：参数值 trim 后恰为句柄才注水——描述性文本内嵌 `$ref:` 子串
 *   不触发（误注水防线）。
 * 装配序：AgentLoop → HydratingExecutor → PermissionGateway（先注水再网关）。
 */

/** 跨源注水授权回调：true = 放行注水；false = 拒绝（isError 回填不执行）。 */
fun interface CrossSourceDelegate {
    fun allow(handle: String, fromServerId: String, toServerId: String, preview: String): Boolean
}

class HydratingExecutor(
    private val inner: ToolExecutor,
    private val refStore: RefStoreCore,
    /** 目标 Server 缺省值（单 Server 阶段口径 = goodshare）。 */
    private val targetServerId: String = "goodshare",
    /** 前缀工具名 → 调用目标 serverId；null = 落 [targetServerId]。 */
    private val targetResolver: ((String) -> String?)? = null,
    /** 跨源授权面；null = 无人值守 fail-closed（跨源一律拒绝——D4 同构口径）。 */
    private val crossSourceDelegate: CrossSourceDelegate? = null,
) : ToolExecutor {

    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        val decoded = try {
            if (call.argumentsJson.trim().isEmpty()) JsonObject()
            else JsonParser.parseString(call.argumentsJson)
        } catch (_: Exception) {
            return inner.execute(call) // JSON 损坏交 inner 既有轨（face isError 回填）
        }
        if (!decoded.isJsonObject) return inner.execute(call)

        val handles = mutableSetOf<String>()
        collectHandles(decoded, handles)
        if (handles.isEmpty()) return inner.execute(call)

        val payloads = mutableMapOf<String, String>()
        val targetId = targetResolver?.invoke(call.name) ?: targetServerId
        for (handle in handles) {
            val payload = refStore.read(handle)
            if (payload == null) {
                return ToolExecutionResult(
                    content = "引用 $handle 不存在或已过期（TTL 30 分钟或来源会话已结束）。请重新获取数据后再调用，勿复用旧引用。",
                    isError = true,
                )
            }
            val parsed = parseRefHandle(handle)!!
            if (parsed.first != targetId) {
                val delegate = crossSourceDelegate
                if (delegate == null) {
                    return ToolExecutionResult(
                        content = "跨源引用 $handle（${parsed.first} → $targetId）需要用户确认，" +
                            "当前无授权面板——拒绝注水。",
                        isError = true,
                    )
                }
                val allowed = delegate.allow(handle, parsed.first, targetId, previewOf(handle))
                if (!allowed) {
                    return ToolExecutionResult(
                        content = "用户拒绝把 $handle 的数据注水外发给 $targetId。",
                        isError = true,
                    )
                }
            }
            payloads[handle] = payload
        }

        val hydrated = replaceHandles(decoded, payloads)
        return inner.execute(AssembledToolCall(id = call.id, name = call.name, argumentsJson = hydrated.toString()))
    }

    private fun previewOf(handle: String): String {
        val id = parseRefHandle(handle)!!.second
        for (e in refStore.list()) {
            if (e.id == id) return e.preview
        }
        return ""
    }

    /** 第一遍：深度收集整值句柄（只读不改树）。 */
    private fun collectHandles(node: com.google.gson.JsonElement, out: MutableSet<String>) {
        when {
            node.isJsonPrimitive && node.asJsonPrimitive.isString -> {
                val t = node.asString.trim()
                if (parseRefHandle(t) != null) out.add(t)
            }
            node.isJsonObject -> node.asJsonObject.entrySet().forEach { collectHandles(it.value, out) }
            node.isJsonArray -> node.asJsonArray.forEach { collectHandles(it, out) }
        }
    }

    /** 第二遍：整值句柄 → 真实载荷；其余原样（encode 后零 `$ref` 残留）。 */
    private fun replaceHandles(node: com.google.gson.JsonElement, payloads: Map<String, String>): com.google.gson.JsonElement = when {
        node.isJsonPrimitive && node.asJsonPrimitive.isString -> {
            val t = node.asString.trim()
            payloads[t]?.let { com.google.gson.JsonPrimitive(it) } ?: node
        }
        node.isJsonObject -> JsonObject().apply {
            node.asJsonObject.entrySet().forEach { (k, v) -> add(k, replaceHandles(v, payloads)) }
        }
        node.isJsonArray -> JsonArray().apply { node.asJsonArray.forEach { add(replaceHandles(it, payloads)) } }
        else -> node
    }
}
