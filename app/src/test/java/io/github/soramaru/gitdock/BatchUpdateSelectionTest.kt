package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.selectBatchUpdates
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class BatchUpdateSelectionTest {
    private fun repo(name: String, vararg assets: String) = TrackedRepoEntity(
        "owner/$name", "owner", name, name, source = RepoSource.MANUAL,
        checkStatus = CheckStatus.UPDATE_AVAILABLE, latestTagName = "v2",
        latestAssetsJson = assets.joinToString(prefix = "[", postfix = "]") {
            """{"name":"$it","browser_download_url":"https://example.org/$it"}"""
        },
    )

    @Test fun selectsOneRecommendedApkPerUpdateAndCountsOnlyIncompatibleUpdates() {
        val repos = listOf(
            repo("first", "universal.apk", "app-arm64-v8a.apk"),
            repo("second", "app.apk"),
            repo("desktop", "app-x86.apk"),
            repo("source", "source.zip"),
            repo("tracked", "app.apk").copy(checkStatus = CheckStatus.TRACK_ONLY),
            repo("current").copy(checkStatus = CheckStatus.UP_TO_DATE),
        )
        val selection = selectBatchUpdates(repos, listOf("arm64-v8a"))
        assertEquals(listOf("first", "second"), selection.downloads.map { it.repo.repo })
        assertEquals(listOf("app-arm64-v8a.apk", "app.apk"), selection.downloads.map { it.asset.name })
        assertEquals(2, selection.skipped)
    }
}
