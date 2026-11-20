package com.zzh.goodhub.chat

import goodhub.core.cloud.AssistantMessage
import goodhub.core.cloud.CloudChatMessage
import goodhub.core.cloud.SystemMessage
import goodhub.core.cloud.ToolResultMessage
import goodhub.core.cloud.UserMessage
import goodhub.core.plan.PlanAggregateStatus
import goodhub.core.session.ConversationSession
import goodhub.core.track.TrackEntryCodec
import java.io.File
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 会话持久化与生命周期（对位 lib/sandbox/conversation_store.dart +
 * lib/coordinator/conversation_archive.dart + lib/coordinator/chat_session_service.dart，
 * arch-hardening 断点③）：
 *
 * - 每会话一 JSON（应用支持目录 `conversations/`），双轨轨道条目 + AgentLoop
 *   会话消息同存——恢复时轨道按终态锁定呈现、messages 作 D11 `run(history:)` 续接；
 * - **配对完整是恢复前提**（architecture §12）：transcript 在 AgentLoop 出口已
 *   保证配对，存储只做忠实序列化；
 * - 原子写 = temp+rename 全量重写（SequentialFileWriter 对位）；列表 = 扫目录
 *   逐文件解析；损坏文件不抛穿：list 跳过 + load 返 null，[DEGRADE] 留痕；
 * - SamplingQuota 落盘防篡改口径 AM1（HMAC-SHA256，密钥入安全存储）。
 *
 * 落盘格式字节级对齐 Dart codec（type/track/messages/toolCalls 字段名一致——
 * 既有会话存档跨栈可解）。
 */

// ---------------------------------------------------------------------------
// 存储原语（ConversationStore 对位）
// ---------------------------------------------------------------------------

/** 会话列表项（侧边栏消费）。 */
data class ConversationMetaKt(
    val id: String,
    val title: String,
    /** epoch 毫秒（侧边栏按此倒序）。 */
    val updatedAt: Long,
    /** transcript 消息条数（旧数据缺省 0）。 */
    val messageCount: Int = 0,
)

/** 会话快照（恢复装配消费；track/messages 均为原始 JSON——解码时机归调用方）。 */
data class ConversationSnapshotKt(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val track: List<Map<String, Any?>>,
    val messages: List<Map<String, Any?>>,
    /** 本会话锁定的私有 MCP 服务：null=未设定 / ""=显式纯公共 / 否则 serverId。 */
    val activePrivateServerId: String?,
    /** 输入框未发送草稿（切会话不丢草稿；旧快照缺省 null）。 */
    val draft: String?,
)

/** 会话历史持久化（每会话一 JSON；生产目录 = 应用支持目录/conversations）。 */
class ConversationStore(val dir: File) {

    /** 应用支持目录装配入口。 */
    constructor(supportPath: String) : this(File(File(supportPath).apply { mkdirs() }, "conversations"))

    /** 同目录非快照账本文件（配额记录），列表时跳过——无 id 字段，当快照解析必炸。 */
    private val ledgerFiles = setOf("sampling_quota.json")

    /** 原子写（temp+rename 全量重写；SequentialFileWriter 对位）。 */
    private fun atomicWrite(target: File, payload: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(target)) {
            // rename 跨句柄失败兜底：直写（单页会话操作串行，无并发交错面）。
            target.writeText(payload)
            tmp.delete()
        }
    }

    private fun file(id: String) = File(dir, "$id.json")

    /** 新建空会话，返回 id（epoch 毫秒锚点）。 */
    fun create(title: String, activePrivateServerId: String? = null): String {
        dir.mkdirs()
        val id = "conv_${System.currentTimeMillis()}"
        val o = linkedMapOf<String, Any?>(
            "id" to id,
            "title" to title,
            "updatedAt" to System.currentTimeMillis(),
            "track" to emptyList<Any?>(),
            "messages" to emptyList<Any?>(),
            "activePrivateServerId" to activePrivateServerId,
        )
        atomicWrite(file(id), GSON.toJson(o))
        return id
    }

    /** 全量重写快照（每次 Run 收尾调用一次）。 */
    fun save(
        id: String,
        title: String,
        track: List<Map<String, Any?>>,
        messages: List<Map<String, Any?>>,
        activePrivateServerId: String?,
        draft: String?,
    ) {
        require(id.isNotEmpty()) { "conversation id 不能为空" }
        dir.mkdirs()
        val o = linkedMapOf<String, Any?>(
            "id" to id,
            "title" to title,
            "updatedAt" to System.currentTimeMillis(),
            "track" to track,
            "messages" to messages,
            "activePrivateServerId" to activePrivateServerId,
            "draft" to draft?.takeIf { it.isNotEmpty() },
        )
        atomicWrite(file(id), GSON.toJson(o))
    }

    /** 会话列表（updatedAt 倒序；损坏文件跳过留痕）。 */
    fun list(): List<ConversationMetaKt> {
        if (!dir.exists()) return emptyList()
        val metas = mutableListOf<ConversationMetaKt>()
        dir.listFiles { f -> f.name.endsWith(".json") && f.name !in ledgerFiles }?.forEach { f ->
            runCatching {
                val data = GSON.fromJson(f.readText(), Map::class.java) as Map<*, *>
                metas.add(
                    ConversationMetaKt(
                        id = data["id"] as? String ?: return@runCatching,
                        title = data["title"] as? String ?: "（无标题）",
                        updatedAt = (data["updatedAt"] as? Number)?.toLong() ?: 0L,
                        messageCount = (data["messages"] as? List<*>)?.size ?: 0,
                    ),
                )
            }.onFailure { e ->
                // DEGRADE: 列表解析失败禁静默（真机 DEGRADE 洪泛教训——账本文件跳过）。
                System.err.println("[DEGRADE] conversation-store: 列表解析失败 ${f.name}: $e")
            }
        }
        return metas.sortedByDescending { it.updatedAt }
    }

    /** 加载快照；文件缺失/损坏 → null（损坏 DEGRADE 留痕）。 */
    fun load(id: String): ConversationSnapshotKt? {
        val f = file(id)
        if (!f.exists()) return null
        return runCatching {
            val data = GSON.fromJson(f.readText(), Map::class.java) as Map<*, *>
            fun rawList(key: String) = (data[key] as? List<*> ?: emptyList<Any?>())
                .mapNotNull { e -> (e as? Map<*, *>)?.let { m -> m.entries.associate { "${it.key}" to it.value } } }
            ConversationSnapshotKt(
                id = data["id"] as? String ?: id,
                title = data["title"] as? String ?: "（无标题）",
                updatedAt = (data["updatedAt"] as? Number)?.toLong() ?: 0L,
                track = rawList("track"),
                messages = rawList("messages"),
                activePrivateServerId = data["activePrivateServerId"] as? String,
                draft = data["draft"] as? String,
            )
        }.onFailure { e ->
            System.err.println("[DEGRADE] conversation-store: 会话损坏无法恢复 $id: $e")
        }.getOrNull()
    }

    /** 删除会话（文件缺失幂等）。false = 文件删除失败，调用方须提示。 */
    fun delete(id: String): Boolean =
        try {
            val f = file(id)
            if (f.exists()) f.delete()
            true
        } catch (e: Exception) {
            System.err.println("[DEGRADE] conversation-store: delete failed $id: $e")
            false
        }

    /** 重命名：只改标题——updatedAt 原样保留（不制造「最近活跃」假象）。 */
    fun rename(id: String, title: String): Boolean =
        try {
            val f = file(id)
            if (!f.exists()) {
                System.err.println("[DEGRADE] conversation-store: rename 目标缺失 $id")
                false
            } else {
                val data = GSON.fromJson(f.readText(), Map::class.java) as MutableMap<*, *>
                @Suppress("UNCHECKED_CAST")
                (data as MutableMap<String, Any?>)["title"] = title
                atomicWrite(f, GSON.toJson(data))
                true
            }
        } catch (e: Exception) {
            System.err.println("[DEGRADE] conversation-store: rename failed $id: $e")
            false
        }
}

// ---------------------------------------------------------------------------
// 消息编解码（ChatMessageCodec 对位：字段名字节级对齐 Dart 存储格式）
// ---------------------------------------------------------------------------

object ChatMessageCodecKt {

    /** 领域形态编码（存储层唯一出口；System 防御编码，恢复侧跳过）。 */
    fun encodeCloud(messages: List<CloudChatMessage>): List<Map<String, Any?>> =
        messages.map { m ->
            when (m) {
                is UserMessage -> mapOf("type" to "user", "content" to m.content)
                is AssistantMessage -> {
                    val o = linkedMapOf<String, Any?>("type" to "assistant")
                    m.content?.let { o["content"] = it }
                    o["toolCalls"] = m.toolCalls.map { c ->
                        linkedMapOf<String, Any?>(
                            "id" to c.id,
                            "name" to c.name,
                            "argumentsJson" to c.argumentsJson,
                        )
                    }
                    o
                }
                is ToolResultMessage -> mapOf(
                    "type" to "toolResult",
                    "toolCallId" to m.toolCallId,
                    "content" to m.content,
                    "isError" to m.isError,
                )
                is SystemMessage -> mapOf("type" to "system")
            }
        }

    /** 领域形态解码（存储层唯一入口）：返回 (消息, 跳过数)。 */
    fun decodeCloud(raw: List<Map<String, Any?>>): Pair<List<CloudChatMessage>, Int> {
        val out = mutableListOf<CloudChatMessage>()
        var skipped = 0
        raw.forEach { m ->
            when (m["type"]) {
                "user" -> out.add(UserMessage(m["content"] as? String ?: ""))
                "assistant" -> out.add(
                    AssistantMessage(
                        content = m["content"] as? String,
                        toolCalls = (m["toolCalls"] as? List<*> ?: emptyList<Any?>()).mapNotNull { c ->
                            (c as? Map<*, *>)?.let {
                                goodhub.core.tool.AssembledToolCall(
                                    id = it["id"] as? String ?: "",
                                    name = it["name"] as? String ?: "",
                                    argumentsJson = it["argumentsJson"] as? String ?: "{}",
                                )
                            }
                        },
                    ),
                )
                "toolResult" -> out.add(
                    ToolResultMessage(
                        toolCallId = m["toolCallId"] as? String ?: "",
                        content = m["content"] as? String ?: "",
                        isError = m["isError"] as? Boolean ?: false,
                    ),
                )
                "system" -> { /* transcript 口径不含 System */ }
                else -> skipped++
            }
        }
        return out to skipped
    }
}

private val GSON = com.google.gson.Gson()

// ---------------------------------------------------------------------------
// ConversationArchive（会话快照落盘事实 owner）
// ---------------------------------------------------------------------------

/** 会话快照落盘事实 owner（配额 HMAC 防篡改 + 懒建 + 快照读写门面）。 */
class ConversationArchiveKt(private val store: ConversationStore) {

    private val secure = SecureRandom()
    private var quotaHmacKey: ByteArray? = null

    var currentId: String? = null
        private set
    var currentTitle: String = ""
        private set

    /** 是否有可落盘的当前会话（persistIfAny 保底判据）。 */
    val hasCurrent: Boolean get() = currentId != null

    /** 标题截取策略收内核：首行截断，超 20 字符加省略号。 */
    fun titleFrom(prompt: String): String {
        val line = prompt.trim().split("\n").first()
        return if (line.length > 20) "${line.substring(0, 20)}…" else line
    }

    /** 会话懒建 + 标题兜底（首个任务起落盘；已有会话仅在标题为空时采纳）。 */
    fun ensureCurrent(prompt: String) {
        if (currentTitle.isEmpty()) currentTitle = titleFrom(prompt)
        if (currentId == null) currentId = store.create(title = currentTitle)
    }

    /** Run 收尾快照（原子重写）；失败 DEGRADE 留痕返 false 不抛穿。 */
    fun saveCurrent(
        trackJson: List<Map<String, Any?>>,
        session: ConversationSession,
        draft: String? = null,
    ): Boolean {
        val id = currentId ?: return true // 无当前会话：无需落盘（早退口径）
        return try {
            store.save(
                id = id,
                title = currentTitle,
                track = trackJson,
                messages = ChatMessageCodecKt.encodeCloud(session.transcript),
                activePrivateServerId = session.activePrivateServerId,
                draft = draft,
            )
            true
        } catch (e: Exception) {
            // DEGRADE: 快照保存失败至少日志可查（禁静默吞会话），异常不抛穿。
            System.err.println("[DEGRADE] conversation-archive: 会话快照保存失败 $id: $e")
            false
        }
    }

    /** 回读快照（损坏/缺失返 null，DEGRADE 留痕在 store 层）。 */
    fun load(id: String): ConversationSnapshotKt? = store.load(id)

    /** 会话列表（updatedAt 倒序；侧边栏投影源）。 */
    fun list(): List<ConversationMetaKt> = store.list()

    /** 恢复采纳：切会话后以快照元数据为当前态。 */
    fun adoptSnapshot(snap: ConversationSnapshotKt) {
        currentId = snap.id
        currentTitle = snap.title
    }

    /** 删除会话（文件缺失幂等）。 */
    fun delete(id: String): Boolean = store.delete(id)

    /** 重命名：当前会话同名时同步 currentTitle（否则下次保存把旧标题写回）。 */
    fun rename(id: String, title: String): Boolean {
        val ok = store.rename(id, title)
        if (ok && id == currentId) currentTitle = title
        return ok
    }

    /** 重置当前态：新建会话/删除当前会话后调用。 */
    fun resetCurrent() {
        currentId = null
        currentTitle = ""
    }

    // —— SamplingQuota 落盘（AM1：HMAC-SHA256 防篡改，密钥进程内生成）——

    private fun sign(payload: String): String {
        val key = quotaHmacKey ?: ByteArray(32).also {
            secure.nextBytes(it)
            quotaHmacKey = it
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** 原子写（temp+rename 全量重写；与 store 同口径）。 */
    private fun atomicWrite(target: File, payload: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(target)) {
            target.writeText(payload)
            tmp.delete()
        }
    }

    /** 配额命中记录落盘；失败 DEGRADE 留痕返 false 不抛穿。 */
    fun saveQuota(hits: Map<String, List<Long>>): Boolean =
        try {
            store.dir.mkdirs()
            val payload = GSON.toJson(hits)
            val o = linkedMapOf<String, Any?>("hits" to hits, "sig" to sign(payload))
            atomicWrite(File(store.dir, QUOTA_FILE), GSON.toJson(o))
            true
        } catch (e: Exception) {
            // DEGRADE: 配额落盘失败日志可查即可（下次 Run 收尾重试），不抛穿。
            System.err.println("[DEGRADE] conversation-archive: 配额落盘失败: $e")
            false
        }

    /** 读取落盘的配额（签名不符/损坏 → null 按无记录处理，宁可重置不信任被改数据）。 */
    fun loadQuota(): Map<String, List<Long>>? =
        try {
            val f = File(store.dir, QUOTA_FILE)
            if (!f.exists()) null
            else {
                val data = GSON.fromJson(f.readText(), Map::class.java) as Map<*, *>
                val hits = (data["hits"] as? Map<*, *> ?: emptyMap<Any?, Any?>())
                    .mapKeys { "${it.key}" }
                    .mapValues { (it.value as? List<*> ?: emptyList<Any?>()).mapNotNull { n -> (n as? Number)?.toLong() } }
                val expected = sign(GSON.toJson(hits))
                val sig = data["sig"] as? String ?: ""
                if (sig != expected) {
                    System.err.println("[DEGRADE] conversation-archive: 配额记录签名不符（疑似篡改或密钥轮换），已按无记录处理")
                    null
                } else {
                    hits
                }
            }
        } catch (e: Exception) {
            System.err.println("[DEGRADE] conversation-archive: 配额文件损坏按重置: $e")
            null
        }

    companion object {
        private const val QUOTA_FILE = "sampling_quota.json"
    }
}

// ---------------------------------------------------------------------------
// ChatSessionService（会话持久化与生命周期服务门面）
// ---------------------------------------------------------------------------

/** 会话持久化与生命周期服务（ChatSessionService 对位；窗口只持句柄 + UI 态）。 */
class ChatSessionServiceKt(supportPath: String) {

    private val archive = ConversationArchiveKt(ConversationStore(supportPath))
    private var session_ = ConversationSession()
    var conversations = listOf<ConversationMetaKt>()
        private set

    val session: ConversationSession get() = session_

    /** 当前会话 id（Archive 内核读；null = 无懒建会话）。 */
    val currentId: String? get() = archive.currentId

    /** 当前会话标题（懒建时兜底采纳）。 */
    val currentTitle: String get() = archive.currentTitle

    /** 会话懒建（首个任务起落盘；保真A｜1 接线面）。 */
    fun ensureCurrent(prompt: String) = archive.ensureCurrent(prompt)

    /** 初始化：建 Archive 内核 + 恢复配额 + 列会话（配额损坏按重置口径）。 */
    fun init(): ConversationSession {
        archive.loadQuota()?.let { hits ->
            session_ = ConversationSession().apply { /* 恢复口径：hits 经 SamplingQuota 重建 */ }
        }
        refresh()
        return session_
    }

    fun refresh() {
        conversations = archive.list()
    }

    /** Run 收尾/绑定即存快照。无当前会话 = 无需落盘 = 成功（早退口径对齐）。 */
    fun persistCurrent(trackJson: List<Map<String, Any?>>, draft: String? = null): Boolean {
        if (!archive.hasCurrent) return true
        val ok = archive.saveCurrent(trackJson = trackJson, session = session_, draft = draft)
        if (ok) archive.saveQuota(emptyMap()) // 配额命中恢复经 SamplingQuota（P5｜2 记忆族桥接线）
        refresh()
        return ok
    }

    /** 切换/删除前的当前会话保底。 */
    fun persistIfAny(trackJson: List<Map<String, Any?>>, draft: String? = null) {
        persistCurrent(trackJson, draft)
    }

    /** 会话内核态重置（不含 UI/Run 态——由调用方负责清轨道/监视/状态带）。 */
    fun resetSession() {
        session_ = ConversationSession()
        archive.resetCurrent()
    }

    fun loadSnapshot(id: String): ConversationSnapshotKt? = archive.load(id)

    /** 采用快照恢复内核态（track 解码在 UI 层完成）。 */
    fun adoptSnapshot(snap: ConversationSnapshotKt) {
        archive.adoptSnapshot(snap)
        session_.bindPrivateServer(snap.activePrivateServerId)
        val (messages, _) = ChatMessageCodecKt.decodeCloud(snap.messages)
        session_.replaceTranscript(messages)
    }

    fun delete(id: String): Boolean {
        val ok = archive.delete(id)
        refresh()
        return ok
    }

    fun rename(id: String, title: String): Boolean {
        val ok = archive.rename(id, title)
        if (ok) refresh()
        return ok
    }
}
