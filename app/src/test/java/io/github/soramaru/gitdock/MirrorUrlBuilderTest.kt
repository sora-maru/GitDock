package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import org.junit.Assert.*
import org.junit.Test

class MirrorUrlBuilderTest {
    private val original = MirrorUrlBuilder.example

    @Test fun preservesDirectAndJoinsPresetPrefixesExactlyOnce() {
        assertEquals(original, MirrorUrlBuilder.build(original, "direct"))
        MirrorPresets.all.filter { it.prefix != null }.forEach { preset ->
            assertEquals("${preset.prefix}$original", MirrorUrlBuilder.build(original, preset.id))
        }
    }

    @Test fun supportsTemplateAndValidatesTransport() {
        assertEquals("https://example.com/$original", MirrorUrlBuilder.build(original, "custom", "https://example.com"))
        assertEquals("https://example.com/download?url=$original", MirrorUrlBuilder.build(original, "custom", "https://example.com/download?url={url}"))
        listOf("", "not a mirror", "http://example.com/", "https://{url}").forEach { prefix ->
            assertThrows(IllegalArgumentException::class.java) { MirrorUrlBuilder.build(original, "custom", prefix) }
        }
        assertThrows(IllegalArgumentException::class.java) { MirrorUrlBuilder.build("file:///tmp/app.apk", "direct") }
    }
}
