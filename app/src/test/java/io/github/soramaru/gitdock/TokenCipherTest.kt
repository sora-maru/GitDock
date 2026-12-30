package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.preferences.TokenCipher
import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class TokenCipherTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

    @Test fun roundTripsWithVersionedFormat() {
        val encrypted = TokenCipher.encode("sample-token-123", key)
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertEquals("sample-token-123", TokenCipher.decode(encrypted, key))
    }

    @Test fun generatesRandomIvForEachEncryption() {
        val first = payload(TokenCipher.encode("same", key)).copyOf(12)
        val second = payload(TokenCipher.encode("same", key)).copyOf(12)
        assertFalse(first.contentEquals(second))
    }

    @Test fun readsLegacyPlaintextWithoutKeystore() {
        assertEquals("legacy", TokenCipher.decrypt("legacy"))
        assertTrue(TokenCipher.isLegacy("legacy"))
        assertFalse(TokenCipher.isLegacy(""))
    }

    @Test fun returnsEmptyForMalformedTamperedOrWrongKeyCiphertext() {
        val encrypted = TokenCipher.encode("protected", key)
        val bytes = payload(encrypted)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertEquals("", TokenCipher.decode("enc:v1:" + Base64.getEncoder().encodeToString(bytes), key))
        assertEquals("", TokenCipher.decode("enc:v1:!", key))
        assertEquals("", TokenCipher.decode(encrypted, SecretKeySpec(ByteArray(32), "AES")))
    }

    private fun payload(encrypted: String) = Base64.getDecoder().decode(encrypted.removePrefix("enc:v1:"))
}
