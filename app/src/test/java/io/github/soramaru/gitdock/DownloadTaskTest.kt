package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.download.DownloadTask
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import io.github.soramaru.gitdock.data.download.archiveError
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import org.junit.Assert.*
import org.junit.Test

class DownloadTaskTest {
    @Test fun privateRetryNeverBuildsMirrorUrlsAndOnlyAuthenticatesTheAssetApi() {
        val task = DownloadTask("task", "owner/private", "app.apk", DownloadStatus.Failed("网络中断"),
            "https://github.com/owner/private/releases/download/v1/app.apk", isPrivate = true, assetId = 123)
        val retry = task.copy(status = DownloadStatus.Queued)
        val settings = UserPreferences(downloadSourceId = "custom", customMirrorPrefix = "https://mirror.example/", autoMirrorFallback = true)
        assertEquals(listOf("direct"), retry.sources(settings).map { it.sourceId })
        assertEquals(task.originalUrl, retry.downloadUrl(settings))
        val request = retry.request(retry.downloadUrl(settings), "sample").build()
        assertEquals("https://api.github.com/repos/owner/private/releases/assets/123", request.url.toString())
        assertEquals("Bearer sample", request.header("Authorization"))
        assertNull(retry.copy(isPrivate = false).request("https://mirror.example/test", "sample").build().header("Authorization"))
        assertThrows(IllegalArgumentException::class.java) {
            retry.copy(originalUrl = "https://github.com.evil.test/app.apk").sources(settings)
        }
    }

    @Test fun retryRebuildsFromOriginalUrlWithCurrentMirror() {
        val url = MirrorUrlBuilder.example
        val task = DownloadTask("task", "owner/repo", "app.apk", DownloadStatus.Failed("网络中断"), url, "app.expected")
        assertEquals("https://ghfast.top/$url", task.downloadUrl(UserPreferences(downloadSourceId = "ghfast")))
        assertEquals("https://example.com/fetch?apk=$url", task.downloadUrl(UserPreferences(
            downloadSourceId = "custom", customMirrorPrefix = "https://example.com/fetch?apk={url}",
        )))
        assertEquals(url, task.downloadUrl(UserPreferences()))
        assertEquals("app.expected", task.copy(status = DownloadStatus.Queued).expectedPackageName)
    }

    @Test fun rejectsUnparseableOrMismatchedApk() {
        assertNull(archiveError("app.expected", "app.expected"))
        assertNull(archiveError("app.any", null))
        assertNotNull(archiveError(null, null))
        val error = requireNotNull(archiveError("app.other", "app.expected"))
        assertTrue(error.contains("app.other") && error.contains("app.expected") && error.contains("已阻止误装"))
    }
}
