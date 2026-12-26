package com.zzh.goodhub.mcpbridge

import android.content.Context

/**
 * 宿主装配抽出件（架构债 #22 续：NativeShellActivity 体量治理——安全存储 / BYOK 云
 * 装配 / M1 后台排空三块不依赖 Activity 实例态的装配逻辑独立成件，Activity 只留
 * 接线一行）。
 */

/** SharedPreferences → [StringStore] 最小适配（安全存储双侧共用）。 */
fun hostSpStore(context: Context, name: String): StringStore =
    object : StringStore {
        private val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        override fun getString(key: String): String? = sp.getString(key, null)
        override fun putString(key: String, value: String) {
            sp.edit().putString(key, value).apply()
        }
        override fun remove(key: String) {
            sp.edit().remove(key).apply()
        }
    }

/** 远程端点令牌安全存储生产装配（接线③：F1.12 密钥纪律——明文走安全面，JSON 只存 hasKey）。P0-1：Keystore AES/GCM + 存量明文 lazy 迁移。 */
fun hostSecureMirror(context: Context): SecureKeyValue =
    MigratingSecureStore(
        cipher = KeystoreAesGcmCipher("goodhub_keyring_endpoint"),
        legacy = hostSpStore(context, "goodhub_secure"),
        target = hostSpStore(context, "goodhub_secure_enc"),
    )

/** BYOK 配置仓构造单源（会话接线批②：聊天链与资源中心段共用同 prefs/secure 文件）。 */
fun buildHostByokStore(context: Context): ByokStoreBridge {
    val prefs = object : SharedPreferencesMirror {
        private val sp = context.getSharedPreferences("goodhub_byok", Context.MODE_PRIVATE)
        override fun getString(key: String): String? = sp.getString(key, null)
        override fun putString(key: String, value: String) {
            sp.edit().putString(key, value).apply()
        }
        override fun remove(key: String) {
            sp.edit().remove(key).apply()
        }
    }
    // P0-1：Keystore AES/GCM 加密承载 + 存量明文 lazy 迁移（读一次清一处）。
    val secure = MigratingSecureStore(
        cipher = KeystoreAesGcmCipher("goodhub_keyring_byok"),
        legacy = hostSpStore(context, "goodhub_byok_secure"),
        target = hostSpStore(context, "goodhub_byok_secure_enc"),
    )
    return ByokStoreBridge(prefs, secure)
}

/**
 * 云路动态引擎面构造单源（反向 sampling 接线批提取，消第二副本）：每次 send
 * 读 preferred profile 动态构造 BYOK 引擎（保真A｜2 语义随迁）；BYOK profile
 * 缺席 → null（消费方降级，禁静默）。
 */
fun hostByokEngineFace(context: Context): CloudLlmEngineFace? {
    val byok = buildHostByokStore(context)
    val profiles = byok.load()
    val preferredId = byok.preferredProfileId() ?: profiles.firstOrNull()?.id
    val profile = profiles.firstOrNull { it.id == preferredId } ?: return null
    val key = byok.apiKey(profile.id)
    if (key.isNullOrEmpty()) return null
    val cloudProfile = ByokStoreBridge.ByokProfile(
        id = profile.id, name = profile.name, protocol = profile.protocol,
        baseUrl = profile.baseUrl, model = profile.model,
    )
    return object : CloudLlmEngineFace {
        private fun current(): ByokCloudEngine {
            val preferredId = byok.preferredProfileId()
            val p = profiles.firstOrNull { it.id == preferredId } ?: cloudProfile
            return ByokCloudEngine(p, byok.apiKey(p.id) ?: key)
        }
        override val name: String get() = current().name
        override fun send(
            request: goodhub.core.cloud.CloudChatRequest,
            onActivity: (() -> Unit)?,
        ): Sequence<goodhub.core.cloud.CloudStreamEvent> = current().send(request, onActivity)
    }
}

/**
 * M1 认领消费排空（ai-app-split §3 Notify-then-Pull 的 Pull 面）：循环
 * claim_ai_task → 按任务动作路由推理（llm_tags = 云端单发）→ apply_ai_result
 * 回写，直到 idle/出错。云端未装配或动作不支持时按契约 apply note
 * （failed 收尾），禁任务留 processing 僵尸。apply 失败即退出本轮（下轮
 * 周期再试），防同任务死循环。
 */
fun drainPluginAiTasks(
    face: LocalPluginFace,
    cloudFaceOf: () -> CloudLlmEngineFace?,
) {
    while (true) {
        val claimed = runCatching {
            face.execute(goodhub.core.tool.AssembledToolCall("m1", "claim_ai_task", "{}"))
        }.getOrElse { return }
        if (claimed.isError) return
        val payload = runCatching {
            com.google.gson.JsonParser.parseString(claimed.content).asJsonObject
        }.getOrNull() ?: return
        val status = payload.get("status")?.takeIf { it.isJsonPrimitive }?.asString ?: return
        if (status != "claimed") return // idle / not_found = 排空完成
        val taskId = payload.get("task_id")?.asString ?: return
        val itemId = payload.get("item_id")?.asString ?: return
        val taskAction = payload.get("task_action")?.asString ?: return
        val text = payload.get("text")?.asString ?: ""
        // 动作类型归一（"template_apply:<id>" 类带后缀动作取冒号前主类型）
        when (val actionKind = taskAction.substringBefore(":")) {
            "llm_tags" -> {
                val engine = cloudFaceOf()
                val tags: List<String>? = engine?.let { cloud ->
                    runCatching {
                        val texts = CloudSamplingEngineFace(cloud).sendText(
                            listOf(
                                goodhub.core.mcp.SystemChatMessage("你是标签提取器。输出严格为 JSON 字符串数组。"),
                                goodhub.core.mcp.UserChatMessage(
                                    "从以下条目内容提取 3~5 个贴合内容的中文短语标签，只返回一个 JSON 字符串数组，不要输出其他文字。\n\n正文：\n$text",
                                ),
                            ),
                            maxTokens = 256,
                        )
                        val raw = texts.joinToString("")
                            .trim()
                            .removePrefix("```json").removePrefix("```")
                            .removeSuffix("```").trim()
                        com.google.gson.JsonParser.parseString(raw).asJsonArray.map { it.asString }
                    }.getOrNull()
                }
                if (tags.isNullOrEmpty()) {
                    applyM1Result(face, taskId, itemId, note = "宿主云端推理未产出标签（云端未装配或解析失败）")
                } else {
                    applyM1Result(face, taskId, itemId, tags = tags)
                }
            }
            "template_apply" -> {
                // 模板任务（ai-template.md §6）：claim 显式回 template_id + 正文 text；
                // 宿主 resources/read 取派生 skill → 云端按 skill 处理正文 → 回写模板三列
                //（apply_ai_result 契约：只写 template_id/template_output/template_output_anchor，原文不动）。
                val templateId = payload.get("template_id")?.takeIf { it.isJsonPrimitive }?.asString
                val engine = cloudFaceOf()
                val output: String? = if (templateId.isNullOrBlank()) null else engine?.let { cloud ->
                    runCatching {
                        val skill = face.readResource("goodshare://templates/$templateId")
                        if (skill.isBlank()) return@runCatching null
                        val texts = CloudSamplingEngineFace(cloud).sendText(
                            listOf(
                                goodhub.core.mcp.SystemChatMessage(
                                    "你是内容生产助手。严格按照给定模板的要求处理内容，直接输出处理结果正文，" +
                                        "不要输出解释、前言或代码块包裹。\n\n模板要求：\n$skill",
                                ),
                                goodhub.core.mcp.UserChatMessage(text),
                            ),
                            maxTokens = 2048,
                        )
                        texts.joinToString("")
                            .trim()
                            .removePrefix("```markdown").removePrefix("```")
                            .removeSuffix("```").trim()
                            .ifBlank { null }
                    }.getOrNull()
                }
                if (output.isNullOrBlank()) {
                    applyM1Result(face, taskId, itemId, note = "宿主云端推理未产出模板结果（云端未装配/模板读取失败/解析失败）")
                } else {
                    applyM1Result(face, taskId, itemId, templateOutput = output, templateId = templateId)
                }
            }
            else -> applyM1Result(face, taskId, itemId, note = "宿主暂不支持任务动作: $taskAction")
        }
    }
}

/** M1 apply 回写（ai-app-split §3.4：summary_md / tags / template_output / note 至少一项）。 */
private fun applyM1Result(
    face: LocalPluginFace,
    taskId: String,
    itemId: String,
    tags: List<String>? = null,
    note: String? = null,
    templateOutput: String? = null,
    templateId: String? = null,
) {
    val argsJson = com.google.gson.JsonObject().apply {
        addProperty("task_id", taskId)
        addProperty("id", itemId)
        if (!tags.isNullOrEmpty()) {
            add("tags", com.google.gson.JsonArray().apply { tags.forEach { add(it) } })
        }
        if (!templateOutput.isNullOrBlank()) addProperty("template_output", templateOutput)
        if (!templateId.isNullOrBlank()) addProperty("template_id", templateId)
        if (!note.isNullOrBlank()) addProperty("note", note)
    }.toString()
    val r = face.execute(goodhub.core.tool.AssembledToolCall("m1", "apply_ai_result", argsJson))
    if (r.isError) {
        System.err.println("[DEGRADE] m1 apply_ai_result failed: ${r.content.take(200)}")
        throw IllegalStateException("apply_ai_result 回写失败") // 中断本轮排空，防同任务死循环
    }
}
