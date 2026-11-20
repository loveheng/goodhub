package com.zzh.goodhub.mcpbridge

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DispatchProfile 准入画像向量（余项接线批，源 = lib/llm/on_device_dispatch_profile.dart
 * 实测行为锚定）：routeTarget 四分支 + fromJson 容错 + 指纹漂移失效 + 路由查表单源。
 */
class DispatchProfileTest {

    private fun healthy(backend: String) = backend to BackendProfile(BackendVerdict.healthy)
    private fun excluded(backend: String, reason: BackendReason = BackendReason.crash) =
        backend to BackendProfile(BackendVerdict.excluded, reason)

    // —— routeTarget 查表语义（设计稿 §6）——

    @Test
    fun `NPU 健康首选 NPU`() {
        val p = DispatchProfile("fp", mapOf(healthy("NPU"), healthy("GPU")))
        assertEquals("NPU", p.routeTarget())
    }

    @Test
    fun `NPU 排除 GPU 健康直落 GPU`() {
        val p = DispatchProfile("fp", mapOf(excluded("NPU"), healthy("GPU")))
        assertEquals("GPU", p.routeTarget())
    }

    @Test
    fun `GPU 未探（条目缺失）仍返回 GPU`() {
        val p = DispatchProfile("fp", mapOf(excluded("NPU")))
        assertEquals("GPU", p.routeTarget())
        val empty = DispatchProfile("fp", emptyMap())
        assertEquals("GPU", empty.routeTarget())
    }

    @Test
    fun `GPU 排除与报错切云`() {
        assertNull(
            DispatchProfile("fp", mapOf(excluded("NPU"), excluded("GPU"))).routeTarget(),
        )
        assertNull(
            DispatchProfile(
                "fp",
                mapOf(
                    excluded("NPU"),
                    "GPU" to BackendProfile(BackendVerdict.error, BackendReason.opNotSupported),
                ),
            ).routeTarget(),
        )
    }

    // —— fromJson 容错 ——

    @Test
    fun `完整画像往返`() {
        val p = DispatchProfile(
            "fp-1",
            mapOf(
                "NPU" to BackendProfile(BackendVerdict.healthy, ttftMs = 300L, memBytes = 1024L),
                excluded("GPU", BackendReason.zeroOutput),
            ),
            probedAtMs = 42L,
        )
        val back = DispatchProfile.fromJson(p.toJson().toString())
        assertEquals(p.driverFingerprint, back!!.driverFingerprint)
        assertEquals(BackendVerdict.healthy, back.backends["NPU"]!!.verdict)
        assertEquals(300L, back.backends["NPU"]!!.ttftMs)
        assertEquals(BackendVerdict.excluded, back.backends["GPU"]!!.verdict)
        assertEquals(BackendReason.zeroOutput, back.backends["GPU"]!!.reason)
    }

    @Test
    fun `损坏画像视为缺失`() {
        assertNull(DispatchProfile.fromJson("not-json"))
        assertNull(DispatchProfile.fromJson("{}"))
        assertNull(DispatchProfile.fromJson("""{"driverFingerprint":"fp"}"""))
        assertNull(DispatchProfile.fromJson("""{"driverFingerprint":"","backends":{}}"""))
        // reason 未知名 → none 兜底；verdict 未知名 → error 兜底（Dart orElse 同语义）。
        val odd = DispatchProfile.fromJson(
            """{"driverFingerprint":"fp","backends":{"NPU":{"verdict":"weird","reason":"weird"}}}""",
        )
        assertEquals(BackendVerdict.error, odd!!.backends["NPU"]!!.verdict)
        assertEquals(BackendReason.none, odd.backends["NPU"]!!.reason)
    }

    // —— 磁盘读取 + 指纹漂移 ——

    @Test
    fun `读取缺失与指纹漂移失效`() {
        val root = Files.createTempDirectory("dp").toFile()
        assertNull(DispatchProfile.read(root, null, "fp"))
        assertNull(DispatchProfile.read(root, "gone", "fp"))
        val dir = java.io.File(root, "model-a").apply { mkdirs() }
        java.io.File(dir, DispatchProfile.ADMISSION_FILE_NAME).writeText(
            DispatchProfile("fp-old", mapOf(healthy("NPU"))).toJson().toString(),
        )
        // 指纹漂移 = 画像整体失效（不拦路）。
        assertNull(DispatchProfile.read(root, "model-a", "fp-new"))
        assertEquals("NPU", DispatchProfile.read(root, "model-a", "fp-old")!!.routeTarget())
    }

    @Test
    fun `路由查表单源 routeBlockedFor`() {
        val root = Files.createTempDirectory("dp2").toFile()
        // 无画像 = 不拦路（未知交降级链自试）。
        assertFalse(DispatchProfile.routeBlockedFor(root, "model-a", "fp"))
        val dir = java.io.File(root, "model-a").apply { mkdirs() }
        val f = java.io.File(dir, DispatchProfile.ADMISSION_FILE_NAME)
        f.writeText(DispatchProfile("fp", mapOf(healthy("NPU"))).toJson().toString())
        assertFalse(DispatchProfile.routeBlockedFor(root, "model-a", "fp"))
        f.writeText(
            DispatchProfile("fp", mapOf(excluded("NPU"), excluded("GPU"))).toJson().toString(),
        )
        assertTrue(DispatchProfile.routeBlockedFor(root, "model-a", "fp"))
        // 指纹漂移画像失效 = 不拦路。
        assertFalse(DispatchProfile.routeBlockedFor(root, "model-a", "fp-new"))
    }
}
