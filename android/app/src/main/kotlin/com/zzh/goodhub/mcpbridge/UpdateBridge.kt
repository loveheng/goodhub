package com.zzh.goodhub.mcpbridge

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** 键值存取镜像（Dart SharedPreferences 用到的三方法面；生产接 android.content.SharedPreferences）。 */
interface SharedPreferencesMirror {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/**
 * 自更新服务（语义源 lib/update/update_service.dart + update_manifest.dart，
 * self-update epic，契约逐位镜像；native-migration P3｜2 宿主服务归位）。
 *
 * - 一个可配置静态源放一份 goodhub-update.json，检查/下载/校验全在此完成；
 * - F14 完整性链：更新源/apkUrl 强制 https（回环 http 豁免）+ sha256 必填；
 * - 包身份校验：清单 applicationId 与本机包名不一致即拒（防串包）；
 * - 三挂起点超时覆盖：TCP 连接 / 响应头 / 响应体无推进（stall 看门狗）；
 * - 下载原子落位：update.apk.part → rename；取消删半成品（取消≠失败）。
 */
class UpdateBridge(
    private val prefs: SharedPreferencesMirror,
    private val packageName: String,
    private val httpTimeoutMs: Long = 30_000,
) {

    data class Manifest(
        val versionCode: Long,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val changelog: String?,
        val applicationId: String?,
    ) {
        fun isNewerThan(currentVersionCode: Long) = versionCode > currentVersionCode
    }

    open class UpdateException(message: String) : Exception(message)
    class UpdateCancelled : UpdateException("下载已取消")

    companion object {
        const val MANIFEST_FILE_NAME = "goodhub-update.json"
        private const val PREF_SOURCE_URL = "update_source_url"

        /** 回环 http 豁免（本地调试/单测地基，不可被远程劫持）。 */
        fun isLoopbackHttp(uri: URI?): Boolean = uri != null &&
            uri.scheme == "http" && (uri.host == "127.0.0.1" || uri.host == "localhost")

        /** F14：更新源只收 https（明文源可被劫持投递整包）；回环 http 豁免。 */
        fun validateSourceUrl(trimmed: String) {
            val uri = try {
                URI.create(trimmed)
            } catch (_: Exception) {
                null
            }
            val loopback = isLoopbackHttp(uri)
            if (uri == null || ((uri.scheme != "https") && !loopback)) {
                throw UpdateException("更新源必须是合法的 https URL（明文源可被劫持，已拒绝）")
            }
        }

        /** 清单解析 + F14 完整性链校验（versionCode 整数/apkUrl https/sha256 必填）。 */
        fun parseManifest(raw: String): Manifest {
            val json = try {
                com.google.gson.JsonParser.parseString(raw).asJsonObject
            } catch (e: Exception) {
                throw UpdateException("清单格式错误：${e.message}")
            }
            val versionCode = json.get("versionCode")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asLong ?: throw UpdateException("清单格式错误：versionCode 必须是整数")
            val versionName = (json.get("versionName")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: throw UpdateException("清单格式错误：versionName / apkUrl 缺失或类型错误"))
            val apkUrl = (json.get("apkUrl")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: throw UpdateException("清单格式错误：versionName / apkUrl 缺失或类型错误"))
            val apkUri = try {
                URI.create(apkUrl)
            } catch (_: Exception) {
                null
            }
            if (apkUri == null || (apkUri.scheme != "https" && !isLoopbackHttp(apkUri))) {
                throw UpdateException("清单格式错误：apkUrl 必须为 https 源（明文源拒绝：可被劫持投递任意包）")
            }
            val sha256 = json.get("sha256")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: throw UpdateException("清单格式错误：sha256 必填（缺失即无完整性校验，拒绝该清单）")
            if (sha256.isEmpty()) {
                throw UpdateException("清单格式错误：sha256 必填（缺失即无完整性校验，拒绝该清单）")
            }
            return Manifest(
                versionCode = versionCode,
                versionName = versionName,
                apkUrl = apkUrl,
                sha256 = sha256,
                changelog = json.get("changelog")?.takeIf { it.isJsonPrimitive }?.asString,
                applicationId = json.get("applicationId")?.takeIf { it.isJsonPrimitive }?.asString,
            )
        }

        fun manifestUri(sourceUrl: String): String {
            val base = if (sourceUrl.endsWith("/")) sourceUrl else "$sourceUrl/"
            return "${base}$MANIFEST_FILE_NAME"
        }
    }

    /** 当前更新源：优先用户手动保存值，否则回退编译期内置默认源（可空）。 */
    fun sourceUrl(defaultSourceUrl: String): String? {
        val saved = prefs.getString(PREF_SOURCE_URL)
        if (!saved.isNullOrBlank()) return saved
        return defaultSourceUrl.ifEmpty { null }
    }

    fun setSourceUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            prefs.remove(PREF_SOURCE_URL)
            return
        }
        validateSourceUrl(trimmed)
        prefs.putString(PREF_SOURCE_URL, trimmed)
    }

    /** 拉取最新清单；源未配置或网络异常抛 UpdateException；包身份不符拒更。 */
    fun check(defaultSourceUrl: String): Manifest {
        val source = sourceUrl(defaultSourceUrl)
            ?: throw UpdateException("尚未配置更新源")
        val body = httpGet(manifestUri(source)) { conn ->
            conn.connectTimeout = httpTimeoutMs.toInt()
            conn.readTimeout = httpTimeoutMs.toInt()
        }
        val manifest = parseManifest(body)
        // 包身份校验：多 app 共用统一更新源时防串包；旧清单无该字段宽容跳过。
        if (manifest.applicationId != null && manifest.applicationId != packageName) {
            throw UpdateException(
                "更新包身份不符（疑似串包，已拒绝）：清单=${manifest.applicationId} 本机=$packageName"
            )
        }
        return manifest
    }

    /**
     * 流式下载 APK，边下边算 sha256；[expectedSha256] 非空时下载完成即校验。
     * 返回落盘文件。[isCancelled] 每 chunk 轮询：true 即删半成品抛 UpdateCancelled。
     */
    fun downloadApk(
        url: String,
        to: File,
        expectedSha256: String? = null,
        onProgress: ((received: Int, total: Int?) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): File {
        to.mkdirs()
        val dest = File(to, "update.apk.part")
        val hasher = MessageDigest.getInstance("SHA-256")
        try {
            val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
            conn.connectTimeout = httpTimeoutMs.toInt()
            conn.readTimeout = httpTimeoutMs.toInt() // 响应体无推进看门狗（stall 即断）
            if (conn.responseCode != 200) {
                throw UpdateException("APK 下载失败：HTTP ${conn.responseCode}")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 }?.toInt()
            var received = 0
            conn.inputStream.use { input ->
                dest.outputStream().use { sink ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (isCancelled?.invoke() == true) {
                            // 半成品删除失败无害：下次下载同路径截断重写。
                            runCatching { dest.delete() }
                            throw UpdateCancelled()
                        }
                        hasher.update(buf, 0, n)
                        sink.write(buf, 0, n)
                        received += n
                        onProgress?.invoke(received, total)
                    }
                    sink.flush()
                }
            }
            val digest = hasher.digest().joinToString("") { "%02x".format(it) }
            if (!expectedSha256.isNullOrEmpty() && expectedSha256.lowercase() != digest) {
                dest.delete()
                throw UpdateException("SHA-256 校验失败，安装包可能被篡改或下载不完整")
            }
            val finalPath = File(to, "update-${System.currentTimeMillis()}.apk")
            if (!dest.renameTo(finalPath)) {
                throw UpdateException("下载异常：rename 失败")
            }
            return finalPath
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("下载异常：$e")
        }
    }

    private fun httpGet(url: String, configure: (HttpURLConnection) -> Unit): String {
        return try {
            val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
            configure(conn)
            if (conn.responseCode != 200) {
                throw UpdateException("清单拉取失败：HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("网络异常：$e")
        }
    }
}
