package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.download.DownloadTask
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import io.github.soramaru.gitdock.data.download.archiveError
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import org.junit.Assert.*
import org.junit.Test

class DownloadTaskTest {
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
