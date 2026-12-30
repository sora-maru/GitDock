package io.github.soramaru.gitdock

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.soramaru.gitdock.data.preferences.ThemeMode
import io.github.soramaru.gitdock.data.preferences.TokenCipher
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TokenCipherTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val token = stringPreferencesKey("github_token")

    private class MemoryStore(initial: Preferences) : DataStore<Preferences> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    @Test fun migrationEncryptsLegacyValueOnceAndSkipsEmptyOrEncryptedValues() = runBlocking {
        val store = MemoryStore(preferencesOf(token to "legacy"))
        var attempts = 0
        val repository = UserPreferencesRepository(store) {
            attempts++
            TokenCipher.encode(it, key)
        }
        repository.migrateLegacyTokenIfNeeded()
        val encrypted = requireNotNull(store.data.value[token])
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertEquals("legacy", TokenCipher.decode(encrypted, key))
        repository.migrateLegacyTokenIfNeeded()
        assertEquals(encrypted, store.data.value[token])
        store.data.value = preferencesOf(token to "")
        repository.migrateLegacyTokenIfNeeded()
        assertEquals(1, attempts)
    }

    @Test fun migrationFailurePreservesPlaintextWithoutBlockingOtherWrites() = runBlocking {
        val store = MemoryStore(preferencesOf(token to "legacy"))
        var attempts = 0
        val repository = UserPreferencesRepository(store) {
            attempts++
            error("Keystore unavailable")
        }
        repository.migrateLegacyTokenIfNeeded()
        repository.setTheme(ThemeMode.DARK)
        repository.setAutoMirrorFallback(false)
        assertEquals(1, attempts)
        assertEquals("legacy", store.data.value[token])
        val settings = repository.values.first()
        assertEquals(ThemeMode.DARK, settings.themeMode)
        assertFalse(settings.autoMirrorFallback)
        assertTrue(runCatching { repository.setToken("replacement") }.isFailure)
        assertEquals("legacy", store.data.value[token])
    }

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
