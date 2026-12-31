package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.DownloadFailure
import io.github.soramaru.gitdock.data.download.MirrorHealthChecker
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import io.github.soramaru.gitdock.data.download.isRetryableMirrorStatus
import io.github.soramaru.gitdock.data.download.mirrorCandidates
import io.github.soramaru.gitdock.data.download.requireAssetSize
import io.github.soramaru.gitdock.data.download.requireDownloadPackage
import io.github.soramaru.gitdock.data.download.withMirrorFallback
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class MirrorFallbackTest {
    private val original = MirrorUrlBuilder.example

    @Test fun privateAssetFailureDoesNotFallBackToAnyMirror() = runBlocking {
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast"), isPrivate = true)
        val attempts = mutableListOf<String>()
        val failure = runCatching {
            withMirrorFallback(candidates) { candidate, _ ->
                attempts.add(candidate.url)
                throw IOException("offline")
            }
        }
        assertTrue(failure.isFailure)
        assertEquals(listOf(original), attempts)
    }

    @Test fun triesSelectedFirstAndDirectLastOnNetworkFailures() = runBlocking {
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast"))
        val attempts = mutableListOf<String>()
        val url = withMirrorFallback(candidates) { source, _ ->
            attempts += source.sourceId
            if (source.sourceId != "direct") throw IOException("network")
            source.url
        }
        assertEquals(listOf("ghfast", "gh-proxy", "mirror-ghproxy", "ghproxy-net", "direct"), attempts)
        assertEquals(original, url)
    }

    @Test fun deduplicatesEquivalentCustomUrlAndSkipsUnconfiguredSources() {
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "custom",
            customMirrorPrefix = "https://GHFAST.TOP:443/"))
        assertEquals(listOf("custom", "gh-proxy", "mirror-ghproxy", "ghproxy-net", "direct"), candidates.map { it.sourceId })
        assertEquals(listOf("direct"), mirrorCandidates(original, UserPreferences()).map { it.sourceId })
    }

    @Test fun disabledFallbackNeverRetriesAnotherSource() = runBlocking {
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast", autoMirrorFallback = false))
        val attempts = mutableListOf<String>()
        val result = runCatching {
            withMirrorFallback(candidates) { source, _ ->
                attempts += source.sourceId
                throw IOException("network")
            }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(listOf("ghfast"), attempts)
    }

    @Test fun onlyEligibleHttpErrorsTriggerFallbackAndSuccessStopsIt() = runBlocking {
        assertTrue(listOf(403, 404, 429, 500, 503, 599).all(::isRetryableMirrorStatus))
        assertFalse(listOf(400, 401, 416, 499, 600).any(::isRetryableMirrorStatus))
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast"))
        assertEquals("gh-proxy", withMirrorFallback(candidates) { source, index ->
            if (index == 0) throw IOException("network")
            source.sourceId
        })
    }

    @Test fun retriesInvalidApkAndWrongSizeUntilValidResponse() = runBlocking {
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast"))
        val attempts = mutableListOf<String>()
        val result = withMirrorFallback(candidates) { source, index ->
            attempts += source.sourceId
            requireAssetSize(1024, if (index == 0) 32L else 1024L)
            requireDownloadPackage(if (index == 1) null else "app.correct", "app.correct")
        }
        assertEquals("app.correct", result)
        assertEquals(listOf("ghfast", "gh-proxy", "mirror-ghproxy"), attempts)
    }

    @Test fun invalidResponseStopsAtLastSourceOrWhenFallbackDisabled() = runBlocking {
        listOf(true, false).forEach { enabled ->
            val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast", autoMirrorFallback = enabled))
            val attempts = mutableListOf<String>()
            val failure = runCatching {
                withMirrorFallback(candidates) { source, _ ->
                    attempts += source.sourceId
                    requireDownloadPackage(null, null)
                }
            }.exceptionOrNull()
            assertTrue(failure is DownloadFailure)
            assertEquals(candidates.map { it.sourceId }, attempts)
            assertEquals(if (enabled) "direct" else "ghfast", attempts.last())
        }
    }

    @Test fun packageMismatchDiskFailureAndCancellationNeverSwitchSources() = runBlocking {
        val candidates = mirrorCandidates(original, UserPreferences(downloadSourceId = "ghfast"))
        val failures = listOf<() -> Unit>(
            { requireDownloadPackage("app.wrong", "app.expected") },
            { throw DownloadFailure("无法写入 APK") },
            { throw CancellationException() },
        )
        failures.forEach { fail ->
            var attempts = 0
            val result = runCatching {
                withMirrorFallback(candidates) { _, _ ->
                    attempts++
                    fail()
                }
            }
            assertTrue(result.isFailure)
            assertEquals(1, attempts)
        }
    }

    @Test fun probesWithHeadAndRecognizesRedirectsAndUnsupportedHead() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(server.url("/probe")).build())
            }.build()
            val checker = MirrorHealthChecker(http)
            listOf(200, 301, 302, 405, 503).forEach { code ->
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", "/redirect"))
                val result = checker.probe("direct", "")
                assertEquals(code != 503, result.reachable)
                assertEquals(code != 503, result.latencyMs != null)
                assertEquals("HEAD", server.takeRequest().method)
            }
            assertEquals("未配置", checker.probe("custom", "").detail)
            assertEquals(5, server.requestCount)
        }
    }
}
