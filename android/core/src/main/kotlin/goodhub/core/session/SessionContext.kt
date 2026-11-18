package goodhub.core.session

import goodhub.core.cloud.CloudChatMessage
import goodhub.core.runtime.DegradationController

/**
 * 会话上下文与状态机（Dart `mcp_runtime.dart` 纯语义面镜像，P1 mcp_runtime 批
 * 抽纯）。装配枢纽本体（McpAssembly/McpRuntime）持平台渗透（path_provider/
 * transport/store），归 P2 合流；本件只承载可 pure JVM 对拍的语义面。
 */

/**
 * Run 级会话快照（不可变）。
 * 私有域绑定三态：null=未绑定（走回退链）/ ''=显式公共 / id=锁定（D-C）。
 */
class SessionContext(
    val activePrivateServerId: String? = null,
    val activatedSkills: List<String> = emptyList(),
    val conversationId: String? = null,
    /** 降级判据（可变控制器按引用传递——快照语义收敛在值字段）。 */
    val degradation: DegradationController? = null,
    /** 上轮 transcript（D11 续接源）。 */
    val transcript: List<CloudChatMessage> = emptyList(),
)

/** 连接回告类别（工厂构造非类型，模式匹配走 [ConnectionReport.kind]）。 */
enum class ConnectionReportKind { disconnect, backlog, resourceUpdated }

/** 连接回告（广播端口 connectionReport 的载荷）。 */
data class ConnectionReport(
    val kind: ConnectionReportKind,
    /** 断连：在途已取消数（不重放语义由连接层保证）。 */
    val inFlightCancelled: Int,
    /** 积压丢弃数。 */
    val droppedCount: Int,
    val uri: String?,
) {
    companion object {
        fun disconnect(inFlightCancelled: Int) =
            ConnectionReport(ConnectionReportKind.disconnect, inFlightCancelled, 0, null)

        /** 重连成功但积压丢弃。 */
        fun backlog(droppedCount: Int) =
            ConnectionReport(ConnectionReportKind.backlog, 0, droppedCount, null)

        /** resources/updated：资源已陈旧。 */
        fun resourceUpdated(uri: String?) =
            ConnectionReport(ConnectionReportKind.resourceUpdated, 0, 0, uri)
    }
}

/**
 * 会话级状态机（Dart ConversationSession 镜像，不含持久化——落盘属
 * ConversationArchive，Dart 侧亦只立签名未实现）。
 *
 * - 配额归 Session：60 分钟窗口跨 Run 共享，是**会话级**不是 Run 级；
 * - transcript 写回唯一通道 = [replaceTranscript]（**全量替换**非 append！
 *   命名成 append 会致 transcript 跨轮翻倍）；
 * - 私有域绑定**三态**（非二态）：null=未绑定走回退链 / ''=曾绑定但显式回
 *   公共（不再回退）/ id=锁定。二态归并会丢「显式公共」（重启后回跳自动
 *   绑定私有）。
 */
class ConversationSession(
    val samplingQuota: goodhub.core.runtime.SamplingQuota = goodhub.core.runtime.SamplingQuota(),
) {
    var activePrivateServerId: String? = null
        private set
    private val transcriptList = mutableListOf<CloudChatMessage>()

    /** 只读视图。 */
    val transcript: List<CloudChatMessage> get() = transcriptList.toList()

    /** **全量替换**（非 append！）：对应原 chat_page 事件循环的 clear()+addAll()。 */
    fun replaceTranscript(replacement: List<CloudChatMessage>) {
        transcriptList.clear()
        transcriptList.addAll(replacement)
    }

    /** 私有域绑定（**三态**，非二态）。 */
    fun bindPrivateServer(id: String?) {
        activePrivateServerId = id
    }

    /** 显式回公共（= bindPrivateServer("")，语义别名）。 */
    fun unbindToPublic() {
        activePrivateServerId = ""
    }
}

/** 会话绑定回退链候选端点（Dart ServerEndpoint 判定所需子集镜像）。 */
data class EndpointMirror(
    val id: String,
    val isPrivate: Boolean,
    val isDefault: Boolean,
)

/**
 * 会话绑定默认回退链（纯函数；步 3 接线替换 chat_page._resolveBinding，
 * 与彼逻辑逐行同构，等价性由测试钉住）。
 *
 * 回退链：已显式绑定直接用（'' → null = 显式公共）→ 全局钉选 isDefault →
 * 首个 private → null（纯公共）。调用方须先过滤 enabled=false。
 */
fun resolveBinding(endpoints: List<EndpointMirror>, bound: String? = null): String? {
    if (bound != null) return bound.ifEmpty { null }
    var firstPrivate: String? = null
    for (e in endpoints) {
        if (!e.isPrivate) continue
        if (e.isDefault) return e.id // 全局钉选优先
        if (firstPrivate == null) firstPrivate = e.id
    }
    return firstPrivate
}
