package goodhub.core.tool

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * activate_skill 元工具执行器（语义源 lib/coordinator/skill_activation_executor.dart，
 * M2.5-T5，ToolExecutor 装饰器，契约逐位镜像）——拦截 `activate_skill` 调用做
 * 宿主本地激活（§7 JIT 语义：L1 静默），其余工具原样透传 inner。
 * C-2 同轨：未知 Skill → isError 回填（不抛不挂起）。
 * M4-T2 审计：拦截分支落 ops.log（server='local'，N4 全链路）；审计失败
 * DEGRADE 留痕不阻断。透传调用不在此审计（remote 归 McpToolFace 自审计）。
 */

/** Skill 激活注册表镜像（生产实现 = SkillRegistry 对位：activate 返回 false = 未知或不可激活）。 */
fun interface SkillRegistryMirror {
    fun activate(name: String): Boolean
}

/** ops.log 审计端口（M4-T2；null = 不审计——测试/无沙盒路径）。 */
fun interface OpsAuditPort {
    fun audit(ok: Boolean, error: String?)
}

class SkillActivationExecutor(
    private val inner: ToolExecutor,
    private val registry: SkillRegistryMirror,
    private val opsLog: OpsAuditPort? = null,
) : ToolExecutor {

    override fun execute(call: AssembledToolCall): ToolExecutionResult {
        if (call.name != TOOL_NAME) return inner.execute(call)
        val name: String = try {
            val args = if (call.argumentsJson.trim().isEmpty()) JsonObject()
            else JsonParser.parseString(call.argumentsJson)
            if (args.isJsonObject) {
                val v = args.asJsonObject.get("name")
                if (v != null && v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else ""
            } else ""
        } catch (e: Exception) {
            audit(false, "入参 JSON 损坏: ${e.message}")
            return ToolExecutionResult(content = "activate_skill 入参 JSON 损坏: ${e.message}", isError = true)
        }
        if (name.isEmpty()) {
            audit(false, "缺少 name 参数")
            return ToolExecutionResult(content = "activate_skill 缺少 name 参数", isError = true)
        }
        val ok = registry.activate(name)
        audit(ok, if (ok) null else "未知或不可激活的 Skill: $name")
        if (!ok) {
            return ToolExecutionResult(
                content = "未知或不可激活的 Skill: $name（可激活项见系统提示「可激活」清单）",
                isError = true,
            )
        }
        return ToolExecutionResult(content = "Skill「$name」已激活，本会话后续轮次生效。", isError = false)
    }

    private fun audit(ok: Boolean, error: String?) {
        try {
            opsLog?.audit(ok, error)
        } catch (_: Exception) {
            // DEGRADE: skill-activation: ops audit failed（不阻断激活语义）
        }
    }

    companion object {
        const val TOOL_NAME = "activate_skill"
    }
}
