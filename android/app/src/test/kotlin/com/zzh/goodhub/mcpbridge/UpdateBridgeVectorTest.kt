package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

/** P3｜2 自更新宿主服务向量候选（源 = update_service/manifest.dart 实测行为锚定；待人工过目固化）。 */
class UpdateBridgeVectorTest {

    private fun bridge(prefs: MutableMap<String, String>) =
        UpdateBridge(prefs = object : SharedPreferencesMirror {
            override fun getString(key: String) = prefs[key]
            override fun putString(key: String, value: String) { prefs[key] = value }
            override fun remove(key: String) { prefs.remove(key) }
        }, packageName = "com.zzh.goodhub")

    private fun throwsUpdate(block: () -> Unit): UpdateBridge.UpdateException {
        val e = runCatching(block).exceptionOrNull()
            ?: throw AssertionError("expected UpdateException, no throw")
        return e as? UpdateBridge.UpdateException
            ?: throw AssertionError("expected UpdateException but was $e")
    }

    /** 最小回环 HTTP 桩（android 单测类路径无 com.sun.httpserver）：逐连接应答固定 body。 */
    private fun serve(vararg responses: Pair<String, ByteArray>): Pair<ServerSocket, String> {
        val socket = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${socket.localPort}"
        thread {
            try {
                var idx = 0
                while (true) {
                    val client = socket.accept() ?: break
                    client.use { c ->
                        // 读掉请求头（到空行），逐连接应答
                        val reader = c.getInputStream().bufferedReader()
                        while (reader.readLine()?.isNotEmpty() == true) { /* drain */ }
                        if (idx >= responses.size) return@use
                        val (path, body) = responses[idx++]
                        c.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body)
                            flush()
                        }
                    }
                }
            } catch (_: Exception) { /* 桩退出容忍 */ }
        }
        return socket to base
    }

    // —— 清单契约（F14 完整性链）——
    @Test
    fun manifestParseValidatesChain() {
        val ok = """{"versionCode":3,"versionName":"1.2.0","apkUrl":"https://r2.example/g.apk","sha256":"${"a".repeat(64)}","changelog":"fix"}"""
        val m = UpdateBridge.parseManifest(ok)
        assertEquals(3L, m.versionCode)
        assertEquals("https://r2.example/g.apk", m.apkUrl)
        assertTrue(m.isNewerThan(2))
        assertTrue(!m.isNewerThan(3))
    }

    @Test
    fun manifestRejectsPlainHttpApkUrl() {
        val bad = """{"versionCode":3,"versionName":"1.2.0","apkUrl":"http://evil.example/g.apk","sha256":"${"a".repeat(64)}"}"""
        assertTrue(throwsUpdate { UpdateBridge.parseManifest(bad) }.message!!.contains("https"))
    }

    @Test
    fun manifestRejectsMissingSha256() {
        val bad = """{"versionCode":3,"versionName":"1.2.0","apkUrl":"https://r2.example/g.apk"}"""
        assertTrue(throwsUpdate { UpdateBridge.parseManifest(bad) }.message!!.contains("sha256"))
    }

    @Test
    fun manifestRejectsNonIntVersionCode() {
        val bad = """{"versionCode":"3","versionName":"1.2.0","apkUrl":"https://r2.example/g.apk","sha256":"${"a".repeat(64)}"}"""
        assertTrue(throwsUpdate { UpdateBridge.parseManifest(bad) }.message!!.contains("versionCode"))
    }

    // —— 更新源校验（F14 + 回环豁免）——
    @Test
    fun sourceUrlRejectsPlainHttpButExemptsLoopback() {
        val prefs = mutableMapOf<String, String>()
        val s = bridge(prefs)
        assertTrue(throwsUpdate { s.setSourceUrl("http://evil.example/") }.message!!.contains("https"))
        s.setSourceUrl("http://127.0.0.1:8080/") // 回环豁免
        assertEquals("http://127.0.0.1:8080/", prefs["update_source_url"])
    }

    // —— check 包身份校验 ——
    @Test
    fun checkRejectsPackageMismatch() {
        val manifest = """{"versionCode":3,"versionName":"1.2.0","apkUrl":"https://r2.example/g.apk","sha256":"${"a".repeat(64)}","applicationId":"com.other.app"}"""
        val (socket, base) = serve("goodhub-update.json" to manifest.toByteArray())
        try {
            val s = bridge(mutableMapOf())
            s.setSourceUrl(base)
            assertTrue(throwsUpdate { s.check("") }.message!!.contains("串包"))
        } finally {
            socket.close()
        }
    }

    // —— 下载 + sha256 校验 + 原子落位 ——
    @Test
    fun downloadApkVerifiesSha256AndRenames() {
        val apkBytes = "fake-apk-content-0123456789".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(apkBytes)
            .joinToString("") { "%02x".format(it) }
        val (socket, base) = serve("g.apk" to apkBytes)
        try {
            val s = bridge(mutableMapOf())
            val to = File(System.getProperty("java.io.tmpdir"), "upd-${System.nanoTime()}").apply { mkdirs() }
            val out = s.downloadApk("$base/g.apk", to, expectedSha256 = sha)
            assertEquals(apkBytes.size.toLong(), out.length())
            assertTrue(out.name.endsWith(".apk") && !out.name.endsWith(".part")) // .part → rename 原子落位
            assertEquals(1, to.listFiles()!!.size)
        } finally {
            socket.close()
        }
    }

    @Test
    fun downloadApkRejectsTamperedPayloadAndCleansUp() {
        val (socket, base) = serve("g.apk" to "tampered".toByteArray())
        try {
            val s = bridge(mutableMapOf())
            val to = File(System.getProperty("java.io.tmpdir"), "upd-${System.nanoTime()}").apply { mkdirs() }
            val e = throwsUpdate { s.downloadApk("$base/g.apk", to, expectedSha256 = "a".repeat(64)) }
            assertTrue(e.message!!.contains("SHA-256 校验失败"))
            assertEquals(0, to.listFiles()!!.size) // 半成品已删
        } finally {
            socket.close()
        }
    }
}
