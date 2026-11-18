package goodhub.core.actor

/**
 * 调用主体一级值对象（语义源 lib/core/actor.dart，契约逐位镜像）。
 *
 * 推导纪律（coding-standards §6.2）：主体**只在鉴权层推导**——Bearer 配对
 * Token / Binder 同签名 / 信任白名单；**严禁从请求载荷字段读取**（否则外部
 * AI 在 JSON 里自称 "actor":"local" 即越权）。
 *
 * 与投影正交：主体是每请求动态的运行时裁决维度；policy 投影与能力上限是
 * 场景级——三层各管各的，不得合并。
 */
sealed class Actor {

    /** 展示标签（排查卡 / 错误文案用）。 */
    abstract val label: String

    /** 宿主本机用户（聊天 UI 发起的调用）。 */
    object Owner : Actor() {
        override val label: String get() = "owner"
        override fun toString(): String = "Actor(owner)"
    }

    /** 经接入通道进来的外部调用方：id = 通道标识（如 gateway / Binder 包名）。 */
    data class External(val id: String) : Actor() {
        override val label: String get() = "external:$id"
        override fun toString(): String = "Actor($label)"
    }

    /**
     * 同机调用方 App 身份档（W1-S06）：packageName + signatureSha256，与信任
     * 白名单判据同源。只在鉴权层推导，严禁从请求载荷构造。
     */
    data class App(
        val packageName: String,
        val signatureSha256: String = "",
    ) : Actor() {
        override val label: String get() = "app:$packageName"
        override fun toString(): String = "Actor($label)"
    }

    companion object {
        val owner: Actor = Owner
    }
}
