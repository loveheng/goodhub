package goodhub.core.ref

import com.google.gson.JsonParser
import goodhub.core.tool.AssembledToolCall
import goodhub.core.tool.ToolExecutionResult
import goodhub.core.tool.ToolExecutor

/**
 * 本地资源读取工具（语义源 lib/coordinator/local_resource_tool_executor.dart，
 * resource-center M1-T3，契约逐位镜像）。链路位置 = Gateway 内侧（L2 裁决先于
 * 执行）。附件全文已在 run 级 $ref 池，本工具按 resource_id 经端口读——**不走
 * 句柄入参**：注水管线会把参数里的 $ref 句柄替换为全文（击穿 RC4 64KB 窗口）。
 *
 * 防死循环契约（RC4，评审三补）：单次仅返回前 64KB，description 与截断宿主注
 * 双处明示「不支持分段/全文重试，严禁对同一 resource_id 重复调用」。
 * 权限：annotations readOnlyHint=false → L2 首读确认卡（C7 会话豁免）。
 */

/** 单次读取窗口（RC4 拍板 64KB）。 */
const val RESOURCE_READ_WINDOW_BYTES = 64 * 1024

/** 资源库领域异常（§5.4：code 机器可读，可纠正分支带 hint）。 */
class ResourceStoreException(val code: String, message: String, val hint: String? = null) :
    Exception(message)

/** 窗口读取结果（截断逻辑在 ResourceStore 内核 readContentWindow）。 */
data class ResourceWindow(val text: String, val truncated: Boolean)

/** ResourceStore 窗口读取端口（生产实现 = :app 桥对 ResourceStore.readContentWindow）。 */
interface ResourceStorePort {
    fun readContentWindow(resourceId: String, maxBytes: Int): ResourceWindow
}

class LocalResourceToolExecutor(
    private val inner: ToolExecutor,
    private val store: ResourceStorePort,
) : ToolExecutor {

    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        if (call.name != TOOL_NAME) return inner.execute(call)
        val resourceId = try {
            val args = JsonParser.parseString(call.argumentsJson.ifEmpty { "{}" })
            if (args.isJsonObject) {
                val v = args.asJsonObject.get("resource_id")
                if (v != null && v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
            } else null
        } catch (_: Exception) {
            return ToolExecutionResult(
                content = "读取失败(bad_request)：参数不是合法 JSON 对象。" +
                    "hint: resource_id 取「用户附加资源」块中标注的 id",
                isError = true,
            )
        }
        if (resourceId.isNullOrEmpty()) {
            return ToolExecutionResult(
                content = "读取失败(bad_request)：缺少必填参数 resource_id。" +
                    "hint: 从「用户附加资源」块取 resource_id= 的值",
                isError = true,
            )
        }
        return try {
            val w = store.readContentWindow(resourceId, maxBytes = RESOURCE_READ_WINDOW_BYTES)
            val note = if (w.truncated) {
                "\n\n[宿主注：文件超单次直读窗口（64KB），已截断；当前不支持分段" +
                    "读取，严禁对同一 resource_id 重复调用本工具——请基于已返回内容" +
                    "作答，或提示用户拆分文件。]"
            } else ""
            ToolExecutionResult(content = w.text + note, isError = false)
        } catch (e: ResourceStoreException) {
            // C-2：立即 isError 回填，禁挂起等待；hint 告知模型下一步（§5.4）。
            ToolExecutionResult(
                content = "读取失败(${e.code})：${e.message}${e.hint?.let { " hint: $it" } ?: ""}",
                isError = true,
            )
        }
    }

    companion object {
        const val TOOL_NAME = "read_local_resource"
    }
}
