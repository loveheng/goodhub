package com.zzh.goodhub.debug

import java.io.File
import org.json.JSONObject

/** token 发现链持久化记录（Q7 对位）。 */
data class DebugTokenRecord(val token: String, val port: Int)

/**
 * 调试桥 token 发现链持久化（debug-bridge 全端口适配批，SDK Q7 端口对位）：
 * token 每次启动轮换且仅经 logcat 输出——logcat 环形缓冲轮转后发现链即断，
 * 本存储把 (token, port) 落 app 私有目录单 JSON 供恢复。损坏/缺失按查无处理
 * 不抛穿（观测面永不干扰业务面）。
 *
 * 主源集纯 Kotlin（org.json 在 android.jar 内），Robolectric 单测可测。
 */
object DebugTokenStore {

    /** 存储文件：`<dir>/session.json`。 */
    fun sessionFile(dir: File): File = File(dir, "session.json")

    /** 保存（覆盖写；父目录不存在即建）。 */
    fun save(dir: File, token: String, port: Int) {
        dir.mkdirs()
        sessionFile(dir).writeText(
            JSONObject()
                .put("token", token)
                .put("port", port)
                .put("savedAt", System.currentTimeMillis())
                .toString(),
        )
    }

    /** 读取；缺失 / 损坏 / 字段非法 → null（DEGRADE 留痕）。 */
    fun load(dir: File): DebugTokenRecord? {
        val file = sessionFile(dir)
        if (!file.exists()) return null
        return try {
            val json = JSONObject(file.readText())
            val token = json.optString("token", "")
            val port = json.optInt("port", -1)
            if (token.isEmpty() || port <= 0) null else DebugTokenRecord(token, port)
        } catch (e: Exception) {
            System.err.println("[DEGRADE] debug-token load: $e")
            null
        }
    }

    /** 删除（会话结束即弃；token 属临时凭据不入日志不入库）。 */
    fun clear(dir: File) {
        sessionFile(dir).delete()
    }
}
