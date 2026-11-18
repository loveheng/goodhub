package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonParser

/** 云端协议族镜像（Dart CloudProtocol 双值）。 */
enum class ByokProtocol { openaiCompatible, anthropic }

/** 安全键值存取镜像（Dart SecureKeyValue 三方法面；生产接加密存储）。 */
interface SecureKeyValue {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}

/**
 * BYOK 配置仓（语义源 lib/llm/cloud/byok_store.dart，契约逐位镜像；
 * native-migration P3｜2 宿主服务归位第四件切片一）。
 *
 * - profile 列表住 KV `cloud_byok_profiles`（JSON 数组）；坏条目跳过不拖垮整表；
 * - 生效位 `cloud_byok_preferred_profile_id`（null = 未选，装配回退首位）；
 * - 密钥住安全存储 `cloud_byok_key.<id>`；save 时被移除 profile 的密钥连带
 *   删除（防孤儿密钥滞留），生效位指向已删 profile 时一并清理；
 * - engineFor 按协议路由组装云端引擎（openaiCompatible / anthropic 双族，
 *   :core CloudTypes 承载协议映射）。
 */
class ByokStoreBridge(
    private val prefs: SharedPreferencesMirror,
    private val secure: SecureKeyValue,
) {

    data class ByokProfile(
        val id: String,
        val name: String,
        val protocol: ByokProtocol,
        val baseUrl: String,
        val model: String,
        val temperature: Double? = null,
    )

    fun load(): List<ByokProfile> {
        val raw = prefs.getString(PROFILES_PREF) ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        val decoded = try {
            JsonParser.parseString(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        if (!decoded.isJsonArray) return emptyList()
        val out = mutableListOf<ByokProfile>()
        for (e in decoded.asJsonArray) {
            if (!e.isJsonObject) continue
            try {
                out.add(fromJson(e.asJsonObject))
            } catch (_: Exception) {
                // 单条损坏跳过：不能让一条坏数据毁掉整个配置表
            }
        }
        return out
    }

    fun save(profiles: List<ByokProfile>) {
        val knownIds = profiles.map { it.id }.toSet()
        val previousIds = load().map { it.id }.toSet()
        prefs.putString(PROFILES_PREF, renderProfiles(profiles))
        for (stale in previousIds - knownIds) {
            secure.delete(keyFor(stale))
        }
        val preferred = prefs.getString(PREFERRED_PREF)
        if (preferred != null && preferred !in knownIds) {
            prefs.remove(PREFERRED_PREF)
        }
    }

    fun preferredProfileId(): String? = prefs.getString(PREFERRED_PREF)

    fun setPreferredProfileId(id: String?) {
        if (id == null) prefs.remove(PREFERRED_PREF) else prefs.putString(PREFERRED_PREF, id)
    }

    fun apiKey(profileId: String): String? = secure.read(keyFor(profileId))

    fun setApiKey(profileId: String, key: String) = secure.write(keyFor(profileId), key)

    fun deleteApiKey(profileId: String) = secure.delete(keyFor(profileId))

    private fun fromJson(o: com.google.gson.JsonObject): ByokProfile {
        fun str(key: String): String =
            o.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: throw Exception("$key 缺失")
        if (str("id").isEmpty()) throw Exception("id 缺失")
        if (str("name").isEmpty()) throw Exception("name 缺失")
        if (str("baseUrl").isEmpty()) throw Exception("baseUrl 缺失")
        if (str("model").isEmpty()) throw Exception("model 缺失")
        val protocolName = str("protocol")
        val protocol = ByokProtocol.entries.firstOrNull { it.name == protocolName }
            ?: throw Exception("protocol 未知: $protocolName")
        val temp = o.get("temperature")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
        return ByokProfile(
            id = str("id"),
            name = str("name"),
            protocol = protocol,
            baseUrl = str("baseUrl"),
            model = str("model"),
            temperature = temp,
        )
    }

    private fun renderProfiles(profiles: List<ByokProfile>): String = buildString {
        append("[")
        profiles.forEachIndexed { i, p ->
            append("""{"id":${jsonStr(p.id)},"name":${jsonStr(p.name)},"protocol":${jsonStr(p.protocol.name)},"baseUrl":${jsonStr(p.baseUrl)},"model":${jsonStr(p.model)}""")
            p.temperature?.let { append(",\"temperature\":$it") }
            append("}")
            if (i < profiles.size - 1) append(",")
        }
        append("]")
    }

    private fun jsonStr(s: String): String = "\"" + s
        .replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    companion object {
        const val PROFILES_PREF = "cloud_byok_profiles"
        const val PREFERRED_PREF = "cloud_byok_preferred_profile_id"
        fun keyFor(id: String) = "cloud_byok_key.$id"
    }
}
