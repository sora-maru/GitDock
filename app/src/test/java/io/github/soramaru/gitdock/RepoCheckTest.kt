package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.GitHubResult
import io.github.soramaru.gitdock.data.repository.checkFailed
import io.github.soramaru.gitdock.data.repository.ignoreTarget
import io.github.soramaru.gitdock.data.repository.latest
import io.github.soramaru.gitdock.data.repository.withInstalledVersion
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class RepoCheckTest {
    private val repo = TrackedRepoEntity(
        "owner/repo", "owner", "repo", "App", packageName = "app.original", discoveredPackageName = "app.original",
        source = RepoSource.AUTO_SCAN, latestTagName = "v2", latestReleaseBody = "previous notes", releaseEtag = "etag",
        checkStatus = CheckStatus.UPDATE_AVAILABLE, installedVersionName = "1", installedVersionCode = 1,
    )

    @Test fun onlyConfirmedEmptyListMeansNoRelease() = runTest {
        MockWebServer().use { server ->
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()
            val api = GitHubApiClient(client, server.url("/"))
            val outcomes = listOf(
                MockResponse().setBody("[]") to true,
                MockResponse().setResponseCode(404) to false,
                MockResponse().setResponseCode(403) to false,
                MockResponse().setBody("""[{"id":1,"tag_name":"v3-beta","prerelease":true}]""") to false,
                MockResponse().setBody("not JSON") to false,
                MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) to false,
            )
            for ((response, empty) in outcomes) {
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(response)
                val result = api.latest(repo, "")
                val first = server.takeRequest(2, TimeUnit.SECONDS)
                val second = server.takeRequest(2, TimeUnit.SECONDS)
                assertEquals("/repos/owner/repo/releases/latest", first?.path)
                assertEquals("/repos/owner/repo/releases?per_page=1", second?.path)
                if (empty) assertTrue(result is GitHubResult.NotFound) else {
                    assertTrue(result is GitHubResult.Error)
                    val failed = repo.checkFailed((result as GitHubResult.Error).message)
                    assertEquals(repo, failed.copy(checkStatus = repo.checkStatus, lastError = repo.lastError))
                    assertEquals(CheckStatus.ERROR, failed.checkStatus)
                }
            }
        }
    }

    @Test fun rebindingOrUnlinkingDoesNotChangeTheIgnoredPackage() {
        assertEquals("app.original", repo.copy(packageName = "app.other").ignoreTarget(true))
        assertEquals("app.original", repo.copy(packageName = null).ignoreTarget(true))
        assertEquals("app.original", repo.copy(discoveredPackageName = null).ignoreTarget(true))
        assertNull(repo.copy(source = RepoSource.MANUAL).ignoreTarget(true))
        assertNull(repo.ignoreTarget(false))
    }

    @Test fun installationReclassifiesAgainstCachedVersion() {
        val updated = repo.withInstalledVersion(InstalledAppInfo("app.original", "App", "2", 2))
        assertEquals(CheckStatus.UP_TO_DATE, updated.checkStatus)
        assertEquals(2L, updated.installedVersionCode)
        assertEquals(repo.latestTagName, updated.latestTagName)
        assertEquals(repo.releaseEtag, updated.releaseEtag)
        assertEquals(CheckStatus.TRACK_ONLY, updated.withInstalledVersion(null).checkStatus)
    }
}
