package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 本地插件 per-plugin 挂载开关桥（语义源 pre-p5-dart-archive
 * `lib/mcp/local_plugin_switches.dart` 契约逐位镜像；native-migration 插件接线批）。
 *
 * - 开关与信任正交（同签名私有生态也可摘除，§1.7）；
 * - 持久键 `goodhub.local_plugin_enabled`（独立于信任白名单键——同签名不在白名单 map）；
 * - **缺省 true**（未登记 = 零配置自动挂载语义不变）；脏数据/非布尔值按开处理
 *   （禁挡装配，DEGRADE 语义）。
 *
 * JSON 面用 Gson——JVM 单测环境 org.json 是 android.jar 桩
 * （returnDefaultValues 下 put 返 null 即 NPE）。
 */
class PluginSwitchStore(
    private val prefs: SharedPreferencesMirror,
    private val key: String = KEY,
) {

    private fun map(): MutableMap<String, Boolean> {
        val raw = prefs.getString(key)
        if (raw.isNullOrEmpty()) return mutableMapOf()
        return try {
            val obj = JsonParser.parseString(raw).asJsonObject
            val out = mutableMapOf<String, Boolean>()
            for ((k, v) in obj.entrySet()) {
                if (v.isJsonPrimitive && v.asJsonPrimitive.isBoolean) out[k] = v.asBoolean
            }
            out
        } catch (e: Exception) {
            mutableMapOf()
        }
    }

    /** 该插件当前是否启用挂载（未登记 = 缺省开）。 */
    fun isEnabled(packageName: String): Boolean = map()[packageName] ?: true

    /** 写开关（摘除/恢复；装配与网关两处闸门在下次装配生效）。 */
    fun setEnabled(packageName: String, enabled: Boolean) {
        val m = map()
        m[packageName] = enabled
        val obj = JsonObject()
        for ((k, v) in m) obj.addProperty(k, v)
        prefs.putString(key, obj.toString())
    }

    companion object {
        /** 键名沿用 Dart 常量口径（`goodhub.local_plugin_enabled`）。 */
        const val KEY = "goodhub.local_plugin_enabled"
    }
}
