package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.AnonymousDiscoveryBudget
import io.github.soramaru.gitdock.data.remote.ApkReleaseProbe
import io.github.soramaru.gitdock.data.remote.GitHubResult
import io.github.soramaru.gitdock.data.remote.RateLimit
import io.github.soramaru.gitdock.data.repository.checkBatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class GitHubApiClientTest {
    private val server = MockWebServer()
    private lateinit var api: GitHubApiClient

    @Before fun start() {
        server.start()
        api = GitHubApiClient(OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(), server.url("/"))
    }

    @After fun stop() { server.shutdown() }

    @Test fun anonymousBudgetIsAtomicRollingAndSurvivesRestart() = runBlocking {
        var persisted = ""
        fun budget() = AnonymousDiscoveryBudget({ persisted }, { persisted = it })
        val current = budget()
        val attempts = (1..50).map { async(Dispatchers.Default) { current.take(null, 100L) } }.awaitAll()
        assertEquals(18, attempts.count { it })
        val restarted = budget()
        assertFalse(restarted.take(null, 3_600_099L))
        assertTrue(restarted.take(null, 3_600_100L))
    }

    @Test fun each404FallbackCostsOneRequestAndUpdatesKeepTheirQuota() = runBlocking {
        repeat(18) { server.enqueue(MockResponse().setResponseCode(404)) }
        repeat(9) { index -> assertEquals(ApkReleaseProbe.ABSENT, api.hasApkRelease("owner", "repo$index", "")) }
        server.enqueue(MockResponse().setBody("""{"id":7,"tag_name":"v7"}"""))
        assertEquals(ApkReleaseProbe.RATE_LIMITED, api.hasApkRelease("owner", "extra", ""))
        assertEquals(18, server.requestCount)
        assertNull(api.activeLimit())
        assertTrue(api.getLatestRelease("owner", "tracked") is GitHubResult.Success)
        server.enqueue(MockResponse().setBody("""{"id":8,"tag_name":"v8"}"""))
        assertEquals(ApkReleaseProbe.ABSENT, api.probeRelease("owner", "extra", "", force = true).status)
        assertEquals(20, server.requestCount)
    }

    @Test fun discoveryStopsBelowTwentyUntilReset() {
        val budget = AnonymousDiscoveryBudget()
        assertTrue(budget.take(RateLimit(20, 200L), 100L))
        assertFalse(budget.take(RateLimit(19, 200L), 100L))
        assertTrue(budget.take(RateLimit(19, 200L), 200L))
    }

    @Test fun lowRemainingQuotaStopsEvenTheFallbackButNotAuthenticatedDiscovery() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setHeader("X-RateLimit-Remaining", "19"))
        server.enqueue(MockResponse().setBody("""{"id":1,"tag_name":"1"}"""))
        assertEquals(ApkReleaseProbe.RATE_LIMITED, api.hasApkRelease("owner", "app", ""))
        assertEquals(1, server.requestCount)
        assertEquals(ApkReleaseProbe.ABSENT, api.hasApkRelease("owner", "app", "sample"))
        assertEquals(2, server.requestCount)
    }

    @Test fun concurrentProbesShareOneRequestAndResetSeparatesSessions() = runBlocking {
        server.enqueue(MockResponse().setBodyDelay(150, TimeUnit.MILLISECONDS).setHeader("ETag", "first")
            .setBody("""{"id":5,"tag_name":"v5","assets":[{"name":"test.apk","browser_download_url":"https://github.com/test.apk"}]}"""))
        val results = List(8) { index -> async {
            api.probeRelease(if (index % 2 == 0) "Owner" else "owner", "app", "sample", force = true)
        } }.awaitAll()
        assertTrue(results.all { it.status == ApkReleaseProbe.FOUND && it.etag == "first" && it.release?.id == 5L })
        assertEquals(1, server.requestCount)
        api.resetRateLimit()
        server.enqueue(MockResponse().setBody("""{"id":6,"tag_name":"v6"}"""))
        assertEquals(ApkReleaseProbe.ABSENT, api.hasApkRelease("owner", "app", "sample"))
        assertEquals(2, server.requestCount)
    }

    @Test fun decodesReleaseAndRevalidatesWithEtag() = runTest {
        server.enqueue(MockResponse().setHeader("ETag", "etag1").setHeader("X-RateLimit-Remaining", "52")
            .setBody("""{"id":5,"tag_name":"v1.1","assets":[{"name":"test.apk","browser_download_url":"https://example.com/test.apk","size":55}]}"""))
        val result = api.getLatestRelease("owner", "example", token = "sample")
        assertTrue(result is GitHubResult.Success)
        if (result is GitHubResult.Success) {
            assertEquals("v1.1", result.value.tagName)
            assertEquals(55L, result.value.assets.single().size)
            assertEquals("etag1", result.etag)
        }
        val request = server.takeRequest()
        assertEquals("/repos/owner/example/releases/latest", request.path)
        assertEquals("Bearer sample", request.getHeader("Authorization"))
        assertEquals("GitDock-Android", request.getHeader("User-Agent"))
        assertEquals("2022-11-28", request.getHeader("X-GitHub-Api-Version"))
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        server.enqueue(MockResponse().setResponseCode(304).setHeader("X-RateLimit-Remaining", "51"))
        assertTrue(api.getLatestRelease("owner", "example", "etag1") is GitHubResult.NotModified)
        val conditional = server.takeRequest()
        assertEquals("etag1", conditional.getHeader("If-None-Match"))
        assertNull(conditional.getHeader("Authorization"))
        assertEquals(51, api.rateLimit.value?.remaining)
    }

    @Test fun distinguishesRateLimitMissingReleaseAndBadResponse() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setHeader("X-RateLimit-Remaining", "0").setHeader("X-RateLimit-Reset", "1234"))
        assertEquals(GitHubResult.RateLimited(1234000), api.getLatestRelease("owner", "example"))
        api.resetRateLimit()
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(api.getLatestRelease("owner", "example") is GitHubResult.NotFound)
        server.enqueue(MockResponse().setBody("not json"))
        assertTrue(api.getLatestRelease("owner", "example") is GitHubResult.Error)
    }

    @Test fun queuedBatchStopsOnLimitAndResetAllowsNewRequests() = runTest {
        val reset = System.currentTimeMillis() / 1000 + 120
        server.enqueue(MockResponse().setResponseCode(429).setHeader("X-RateLimit-Remaining", 0).setHeader("X-RateLimit-Reset", reset))
        val batch = api.limitEvent
        val started = mutableListOf<String>()
        val limit = api.checkBatch((1..8).map { "app$it" }, Semaphore(1)) { key ->
            started.add(key)
            api.getLatestRelease("owner", key)
        }
        assertEquals(listOf("app1"), started)
        assertEquals(GitHubResult.RateLimited(reset * 1000), limit)
        assertEquals(reset, api.rateLimitedUntilEpochSec)
        assertEquals(GitHubResult.RateLimited(reset * 1000), api.getLatestRelease("owner", "manual"))
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"rate":{"remaining":5000,"reset":1200}}"""))
        assertTrue(api.getRateLimit("new-token") is GitHubResult.Success)
        assertEquals(0, api.rateLimit.value?.remaining)

        api.resetRateLimit()
        assertNull(api.rateLimit.value)
        assertNull(api.activeLimit())
        assertFalse(api.canContinueBatch(batch))
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(api.getLatestRelease("owner", "manual") is GitHubResult.NotFound)
        assertEquals(3, server.requestCount)
    }
}
