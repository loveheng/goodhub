package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

/** 迁移安全存储 + AES/GCM 往返单测（纯 JVM：密钥用 JVM KeyGenerator，Keystore 装配不在测）。 */
class MigratingSecureStoreTest {

    private class MemStore : StringStore {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private fun cipher() = AesGcmCipherImpl(
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey(),
    )

    @Test
    fun `aes gcm roundtrip`() {
        val c = cipher()
        assertEquals("secret-key-🔑", c.decrypt(c.encrypt("secret-key-🔑")))
    }

    @Test
    fun `encrypt blob 格式钉——enc1 前缀且 IV 为 12 字节自动生成`() {
        // 回归钉：ENCRYPT_MODE 严禁显式传 IV——Android Keystore 主钥默认
        // randomizedEncryptionRequired，调用方 IV 恒抛「Caller-provided IV not
        // permitted」（JVM 普通密钥不复现，真机全挂；本钉锁 blob 形态 =
        // enc1: || base64(12B IV || ct)，加密侧 IV 必须取自 cipher.iv）。
        val c = cipher()
        val blob = c.encrypt("v")
        assertTrue(blob.startsWith("enc1:"))
        val bytes = java.util.Base64.getDecoder().decode(blob.removePrefix("enc1:"))
        assertTrue(bytes.size > 12)
        assertEquals("v", c.decrypt(blob))
    }

    @Test
    fun `decrypt rejects foreign blob`() {
        assertNull(cipher().decrypt("plaintext"))
        assertNull(cipher().decrypt("enc1:AAAA"))
    }

    @Test
    fun `write is encrypted and not in legacy`() {
        val legacy = MemStore()
        val target = MemStore()
        val store = MigratingSecureStore(cipher(), legacy, target)
        store.write("k1", "v1")
        assertNull(legacy.getString("k1"))
        assertTrue(target.getString("k1")!!.startsWith("enc1:"))
        assertEquals("v1", store.read("k1"))
    }

    @Test
    fun `lazy migration moves plaintext once`() {
        val legacy = MemStore()
        val target = MemStore()
        legacy.putString("k1", "old-plain")
        val store = MigratingSecureStore(cipher(), legacy, target)
        assertEquals("old-plain", store.read("k1"))
        assertNull(legacy.getString("k1"))
        assertTrue(target.getString("k1")!!.startsWith("enc1:"))
        // 二次读取走密文路径
        assertEquals("old-plain", store.read("k1"))
    }

    @Test
    fun `migration keeps plaintext when encrypt fails`() {
        val legacy = MemStore()
        val target = MemStore()
        legacy.putString("k1", "old-plain")
        val failing = object : AesGcmCipher {
            override fun encrypt(plain: String): String = error("boom")
            override fun decrypt(blob: String): String? = null
        }
        val store = MigratingSecureStore(failing, legacy, target)
        assertEquals("old-plain", store.read("k1"))
        assertEquals("old-plain", legacy.getString("k1"))
        assertNull(target.getString("k1"))
    }

    @Test
    fun `decrypt failure returns null not throw`() {
        val legacy = MemStore()
        val target = MemStore()
        target.putString("k1", "enc1:garbage")
        val store = MigratingSecureStore(cipher(), legacy, target)
        assertNull(store.read("k1"))
    }

    @Test
    fun `delete clears both sides`() {
        val legacy = MemStore()
        val target = MemStore()
        legacy.putString("k1", "old")
        target.putString("k2", "enc1:x")
        val store = MigratingSecureStore(cipher(), legacy, target)
        store.delete("k1")
        store.delete("k2")
        assertNull(legacy.getString("k1"))
        assertNull(target.getString("k2"))
    }
}
