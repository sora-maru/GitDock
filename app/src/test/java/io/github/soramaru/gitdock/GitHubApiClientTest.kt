package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.GitHubResult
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
        api = GitHubApiClient(OkHttpClient(), server.url("/"))
    }

    @After fun stop() { server.shutdown() }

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
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(api.getLatestRelease("owner", "example") is GitHubResult.NotFound)
        server.enqueue(MockResponse().setBody("not json"))
        assertTrue(api.getLatestRelease("owner", "example") is GitHubResult.Error)
    }
}
