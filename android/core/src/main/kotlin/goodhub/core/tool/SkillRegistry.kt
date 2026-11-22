package goodhub.core.tool

import com.google.gson.JsonObject

/**
 * 三级 Skill 系统（批六：SkillRegistry 生产实现——语义源
 * lib/coordinator/skill_registry.dart，契约逐位镜像）：
 *
 * - **分层**：Global 常驻（<300 Tokens 预算，注册时硬校验）/ App-Scoped（绑
 *   Server，连接时注入）/ On-Demand（`activate_skill` 元工具按需激活，
 *   会话粒度激活集——§15 会话持有语义）；
 * - **来源收敛**：builtin 官方预置 + cow（goodshare CoW 同步，CowSkillSync 落）
 *   + user（UI 手动编辑）——create_skill 特权工具已剥离；
 * - **注入位**：system prompt 组装（[composeSystemPrompt] 纯函数——前导
 *   System 消息由调用方拼，滑动窗口裁剪保留前导 System）；
 * - **Token 口径**：字符级粗估（CJK 上界）。
 */

/** Global Skill 常驻预算（architecture §3：<300 Tokens，字符级粗估）。 */
const val GLOBAL_SKILL_BUDGET_TOKENS = 300

enum class SkillScope { global, appScoped, onDemand }

enum class SkillSource { builtin, cow, user }

data class Skill(
    val name: String,
    val scope: SkillScope,
    val description: String,
    val content: String,
    val source: SkillSource,
    val serverId: String? = null,
) {
    init {
        require(scope == SkillScope.appScoped || serverId == null) {
            "仅 appScoped 可绑 serverId"
        }
    }
}

/** 字符级粗估（CJK 上界，token 口径与 Dart estimateTokens 同构）。 */
fun estimateSkillTokens(content: String): Int = content.length

class SkillRegistry {
    private val skills = linkedMapOf<String, Skill>()

    /** On-Demand 已激活集（会话粒度——registry 实例随会话建，实例废弃即焚）。 */
    val activated = linkedSetOf<String>()

    /** 注册。Global 超 300 Tokens 拒绝（fail-fast——常驻预算硬约束，禁静默
     *  裁剪）；name 重复拒绝（覆盖语义留给 CoW 显式覆写通道，不做隐式覆盖）。 */
    fun register(skill: Skill) {
        require(skill.name !in skills) { "Skill 重名: ${skill.name}" }
        if (skill.scope == SkillScope.global &&
            estimateSkillTokens(skill.content) > GLOBAL_SKILL_BUDGET_TOKENS
        ) {
            throw IllegalArgumentException(
                "Global Skill「${skill.name}」超预算（${estimateSkillTokens(skill.content)} > $GLOBAL_SKILL_BUDGET_TOKENS tokens）",
            )
        }
        skills[skill.name] = skill
    }

    fun registerAll(all: Iterable<Skill>) = all.forEach { register(it) }

    fun byName(name: String): Skill? = skills[name]

    fun globals(): List<Skill> = skills.values.filter { it.scope == SkillScope.global }

    fun forServer(serverId: String): List<Skill> =
        skills.values.filter { it.scope == SkillScope.appScoped && it.serverId == serverId }

    /** 全部 appScoped Skill（跨 server 全集投影）。 */
    fun appScoped(): List<Skill> = skills.values.filter { it.scope == SkillScope.appScoped }

    fun onDemand(): List<Skill> = skills.values.filter { it.scope == SkillScope.onDemand }

    /** 激活 On-Demand Skill；未知 → false（执行器按 isError 回填）。幂等：已激活再激活返回 true。 */
    fun activate(name: String): Boolean {
        val s = skills[name] ?: return false
        if (s.scope != SkillScope.onDemand) return false
        activated.add(name)
        return true
    }

    /** activate_skill 元工具声明（§7：L1 静默 + 药丸——readOnlyHint true 走网关
     *  建议值；宿主本地工具，不下发 server）。随 tools 列表一并下发。 */
    fun activationToolSchema(): JsonObject = JsonObject().apply {
        addProperty("name", ACTIVATE_SKILL_TOOL_NAME)
        addProperty(
            "description",
            "按需激活一个宿主 Skill（技能指引）。激活后本会话后续轮次生效；可激活项见系统提示中的「可激活」清单。",
        )
        add(
            "parametersSchema",
            JsonObject().apply {
                addProperty("type", "object")
                add(
                    "properties",
                    JsonObject().apply {
                        add(
                            "name",
                            JsonObject().apply {
                                addProperty("type", "string")
                                addProperty("description", "Skill 名（可激活清单内）")
                            },
                        )
                    },
                )
                add("required", com.google.gson.JsonArray().apply { add("name") })
            },
        )
    }

    /**
     * system prompt 组装（纯函数）：base 原样保留在前（前导 System 被滑动窗口
     * 裁剪保护），后接 Global 常驻 → 公共 server appScoped → 激活私有槽位
     * appScoped（易变度宏序，护前缀缓存）→ 已激活 On-Demand，尾部列「可激活」
     * 清单。确定性铁律：段内按 `serverId:name` 字典序排序；无激活私有槽位时
     * 私有块严格空串；段间统一 `\n\n` join，空列表恒返回 base 原文，禁悬挂换行；
     * 禁嵌时间戳等动态量。
     */
    fun composeSystemPrompt(
        base: String,
        publicServerIds: List<String> = emptyList(),
        activePrivateSlotId: String? = null,
        mountedSection: String? = null,
    ): String {
        fun sortKey(s: Skill) = "${s.serverId ?: "global"}:${s.name}"
        fun sorted(list: List<Skill>) = list.sortedBy { sortKey(it) }
        val privateSlot = activePrivateSlotId?.let { forServer(it) } ?: emptyList()
        val publicSkills = publicServerIds.flatMap { forServer(it) }
        val sections = listOf(
            sorted(globals()).map { "### Skill: ${it.name}\n${it.content}" },
            mountedSection?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList(),
            sorted(publicSkills).map { "### Skill: ${it.name}（[${it.serverId}]）\n${it.content}" },
            sorted(privateSlot).map { "### Skill: ${it.name}（[${it.serverId}]）\n${it.content}" },
            sorted(activated.mapNotNull { skills[it] }).map {
                "### Skill: ${it.name}（已激活）\n${it.content}"
            },
        ).flatten()
        val pending = onDemand().filter { it.name !in activated }
            .map { "- ${it.name}: ${it.description}" }
        val b = StringBuilder(base)
        if (sections.isNotEmpty()) {
            b.append("\n\n## 宿主 Skills\n")
            b.append(sections.joinToString("\n\n"))
        }
        if (pending.isNotEmpty()) {
            b.append("\n\n### 可激活（activate_skill）\n")
            b.append(pending.joinToString("\n"))
        }
        return b.toString()
    }

    companion object {
        const val ACTIVATE_SKILL_TOOL_NAME = "activate_skill"
    }
}
