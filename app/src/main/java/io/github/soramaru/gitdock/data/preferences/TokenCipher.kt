package io.github.soramaru.gitdock.data.preferences

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object TokenCipher {
    private const val storeName = "AndroidKeyStore"
    private const val alias = "gitdock_token_v1"
    private const val transformation = "AES/GCM/NoPadding"
    private const val prefix = "enc:v1:"
    private const val ivBytes = 12
    private const val tagBits = 128

    fun isLegacy(value: String): Boolean = value.isNotEmpty() && !value.startsWith(prefix)

    fun encrypt(value: String): String = if (value.isEmpty()) "" else try {
        encode(value, key(create = true))
    } catch (failure: Exception) {
        throw IllegalStateException("无法安全保存 GitHub Token，请稍后重试", failure)
    }

    fun decrypt(value: String): String = if (!value.startsWith(prefix)) value else {
        runCatching { decode(value, key(create = false)) }.getOrDefault("")
    }

    internal fun encode(value: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        check(iv.size == ivBytes)
        return prefix + Base64.getEncoder().encodeToString(iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
    }

    internal fun decode(value: String, key: SecretKey): String {
        if (!value.startsWith(prefix)) return value
        return runCatching {
            val bytes = Base64.getDecoder().decode(value.removePrefix(prefix))
            require(bytes.size >= ivBytes + tagBits / 8)
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(tagBits, bytes, 0, ivBytes))
            String(cipher.doFinal(bytes, ivBytes, bytes.size - ivBytes), Charsets.UTF_8)
        }.getOrDefault("")
    }

    @Synchronized
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(storeName).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "Token key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, storeName).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey()
    }
}
