package goodhub.core.plugin

import com.google.gson.JsonObject

/**
 * 本地插件发现/信任纯判定面（语义源 lib/mcp/local_plugin_discovery.dart +
 * trusted_plugins.dart，契约逐位镜像）。平台执行面（PackageManager 扫描、
 * MethodChannel 拉扫、SharedPreferences 持久化、写串行队列）留 :app 桥层。
 */

/** 一个已发现的本地插件（来自宿主 PackageManager 扫描）。 */
data class LocalPluginInfo(
    /** 插件声明的服务 id（路由前缀；物理主键仍是 packageName）。 */
    val serverId: String,
    /** 展示名（meta-data SERVER_TITLE）。 */
    val serverTitle: String,
    /** 物理主键：插件包名（§9.3）。 */
    val packageName: String,
    /** 插件 Service 全限定类名。 */
    val serviceClassName: String,
    /** 插件签名 SHA-256 指纹（宿主提取，信任卡片展示用）。 */
    val signatureSha256: String = "",
    /** 是否与宿主同签名（私有生态零弹窗自动信任，§1.2.6）。 */
    val sameSignature: Boolean = false,
) {
    /** 区分多插件的 transport key（与宿主侧 transports Map 对齐）。 */
    val transportId: String get() = "local:${packageName}_$serverId"

    companion object {
        fun fromJson(j: JsonObject): LocalPluginInfo = LocalPluginInfo(
            serverId = j.strOr("serverId") ?: "",
            serverTitle = j.strOr("serverTitle") ?: "",
            packageName = j.strOr("packageName") ?: "",
            serviceClassName = j.strOr("serviceClassName") ?: "",
            signatureSha256 = j.strOr("signatureSha256") ?: "",
            sameSignature = j.get("sameSignature")?.isJsonPrimitive == true &&
                j.get("sameSignature").asJsonPrimitive.asBoolean,
        )

        private fun JsonObject.strOr(key: String): String? {
            val v = get(key) ?: return null
            return if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
        }
    }
}

/** 信任白名单只读面（生产实现 = :app 持久化桥对位 PluginTrustGate）。 */
interface PluginTrustGate {
    /** 该包名是否已入信任白名单（F13：可携签名指纹做一致性复核）。 */
    fun isTrusted(packageName: String, signatureSha256: String = ""): Boolean
}

/**
 * 本地插件挂载信任判定的**单一入口**（task-capability W1-S03 红线：判定逻辑
 * 仅此处一处，消费方禁再内联 sameSignature / isTrusted 组合）。
 *
 * 口径：同签名私有生态零弹窗自动信任；第三方须白名单命中且签名指纹复核一致
 * （F13，签名不匹配 = 不信任走信任卡）。所有挂载路径一律先经本函数。
 */
fun localPluginTrustSatisfied(info: LocalPluginInfo, gate: PluginTrustGate): Boolean {
    if (info.sameSignature) return true
    return gate.isTrusted(info.packageName, signatureSha256 = info.signatureSha256)
}
