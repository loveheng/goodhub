package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import goodhub.core.plugin.PluginTrustGate

/**
 * 本地插件信任白名单持久化桥（语义源 pre-p5-dart-archive `lib/mcp/trusted_plugins.dart`
 * 契约逐位镜像；native-migration 插件接线批）。实现 :core `PluginTrustGate` 只读面。
 *
 * - 存储 = SharedPreferencesMirror 单键 JSON map：pkg → {sha256, title, at}；
 * - F13：包名命中后须签名指纹一致（记录缺指纹/不一致 = 不信任走信任卡）；
 *   调用方无指纹（空串）= 维持包名口径（渐进迁移，不阻断无指纹扫描面）；
 * - 白名单按包名，不按 SERVER_ID（§5）；add 以最新指纹覆盖（§6 换签名更新重确认）；
 * - 脏数据 = 空白名单（fail-safe，与 Dart `on Object` 同口径）。
 *   写串行队列不随迁：Kotlin prefs 内存写同步（apply 仅异步落盘），复合读改写
 *   在主线程串行发生，无 Dart 异步交错形态。
 *
 * 注 ①：Dart 时代白名单（FlutterSharedPreferences）不迁移——同签名私有生态零依赖
 * 白名单；第三方插件升级后需重新信任（一次性事件）。
 * 注 ②：JSON 面用 Gson——JVM 单测环境 org.json 是 android.jar 桩
 * （returnDefaultValues 下 put 返 null 即 NPE）。
 */
class PluginTrustStore(
    private val prefs: SharedPreferencesMirror,
    private val key: String = KEY,
) : PluginTrustGate {

    private fun map(): MutableMap<String, JsonObject> {
        val raw = prefs.getString(key)
        if (raw.isNullOrEmpty()) return mutableMapOf()
        return try {
            val obj = JsonParser.parseString(raw).asJsonObject
            val out = mutableMapOf<String, JsonObject>()
            for ((k, v) in obj.entrySet()) out[k] = v.asJsonObject
            out
        } catch (e: Exception) {
            mutableMapOf()
        }
    }

    private fun save(m: Map<String, JsonObject>) {
        val obj = JsonObject()
        for ((k, v) in m) obj.add(k, v)
        prefs.putString(key, obj.toString())
    }

    /** F13 口径：包名命中 + 指纹一致（调用方空指纹 = 维持包名口径）。 */
    override fun isTrusted(packageName: String, signatureSha256: String): Boolean {
        val entry = map()[packageName] ?: return false
        if (signatureSha256.isEmpty()) return true
        val sha = entry.get("sha256")
        val recorded = sha?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        return recorded != null && recorded == signatureSha256
    }

    /** 已登记包名集合（管理面展示）。 */
    fun trustedPackages(): Set<String> = map().keys.toSet()

    /** 入白名单（记录指纹/展示名/时间戳，供审计与撤销）；同包覆盖最新指纹。 */
    fun add(packageName: String, sha256: String, title: String) {
        val entry = JsonObject()
        entry.addProperty("sha256", sha256)
        entry.addProperty("title", title)
        entry.addProperty("at", System.currentTimeMillis().toString())
        val m = map()
        m[packageName] = entry
        save(m)
    }

    /** 撤销信任（仅移出白名单，不动连接池——装配期闸门语义）。 */
    fun remove(packageName: String) {
        val m = map()
        m.remove(packageName)
        save(m)
    }

    companion object {
        /** 键名沿用 Dart 常量口径（`goodhub.trusted_plugins`）。 */
        const val KEY = "goodhub.trusted_plugins"
    }
}
