package com.zzh.goodhub.mcpbridge

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 字符串 KV 最小缝（解耦 android.content.SharedPreferences，JVM 测试用内存实现）。 */
interface StringStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** AES/GCM 加解密缝（JVM 可测面：密钥注入，Keystore 装配见 [KeystoreAesGcmCipher]。 */
interface AesGcmCipher {
    fun encrypt(plain: String): String
    fun decrypt(blob: String): String?
}

/** 真实 AES/GCM 实现（密钥注入）：blob 格式 = `enc1:` || base64(12B IV || ciphertext)。 */
class AesGcmCipherImpl(private val key: SecretKey) : AesGcmCipher {

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // IV 由密钥层自动生成：Android Keystore 主钥默认 randomizedEncryptionRequired，
        // ENCRYPT_MODE 显式传 IV 恒抛「Caller-provided IV not permitted」
        // （JVM 普通密钥不复现——单测绿但真机全挂的口径差）。
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val blob = cipher.iv + ct
        return "enc1:" + Base64.getEncoder().encodeToString(blob)
    }

    override fun decrypt(blob: String): String? = runCatching {
        require(blob.startsWith("enc1:")) { "not enc1 blob" }
        val bytes = Base64.getDecoder().decode(blob.removePrefix("enc1:"))
        require(bytes.size > 12) { "blob too short" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }.getOrNull()
}

/**
 * Android Keystore 主钥装配：AES-256 主钥存 Android Keystore（不可导出），
 * 加解密委托 [AesGcmCipherImpl] 语义。
 */
class KeystoreAesGcmCipher(private val keyAlias: String) : AesGcmCipher {
    private val delegate: AesGcmCipher by lazy {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        val key = existing ?: run {
            val generator = javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore")
            generator.init(
                android.security.keystore.KeyGenParameterSpec.Builder(
                    keyAlias,
                    android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                        android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generator.generateKey()
        }
        AesGcmCipherImpl(key)
    }

    override fun encrypt(plain: String): String = delegate.encrypt(plain)
    override fun decrypt(blob: String): String? = delegate.decrypt(blob)
}

/**
 * 带存量明文迁移的 [SecureKeyValue] 生产实现（P0-1：替换明文 SharedPreferences 验证档）。
 *
 * 迁移语义：
 * - read：密文命中 → 解密（解不开返回 null，DEGRADE 留痕——主钥被系统重置属
 *   一次性事件，消费方按密钥缺席引导重录，与 Dart 时代 secure-storage-upgrade
 *   「unreadable 判丢失」同口径）；密文缺席 → 读存量明文 → 即时加密回写 + 删除
 *   明文（lazy 迁移，读一次清一处）。
 * - write：写密文 + 删除存量明文。
 * - delete：双侧删除。
 */
class MigratingSecureStore(
    private val cipher: AesGcmCipher,
    private val legacy: StringStore,
    private val target: StringStore,
) : SecureKeyValue {
    override fun read(key: String): String? {
        val encrypted = target.getString(key)
        if (encrypted != null) {
            val plain = cipher.decrypt(encrypted)
            if (plain == null) {
                System.err.println("[DEGRADE] MigratingSecureStore: decrypt failed for $key（主钥失效按密钥缺席引导重录）")
            }
            return plain
        }
        val plain = legacy.getString(key) ?: return null
        // lazy 迁移：读一次清一处；加密失败时保留明文不删（宁明文勿丢数据）。
        runCatching { target.putString(key, cipher.encrypt(plain)) }
            .onSuccess { legacy.remove(key) }
            .onFailure { System.err.println("[DEGRADE] MigratingSecureStore: migrate $key failed: $it") }
        return plain
    }

    override fun write(key: String, value: String) {
        target.putString(key, cipher.encrypt(value))
        legacy.remove(key)
    }

    override fun delete(key: String) {
        target.remove(key)
        legacy.remove(key)
    }
}
