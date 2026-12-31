package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.remote.GitHubOwner
import io.github.soramaru.gitdock.data.remote.GitHubRepository
import io.github.soramaru.gitdock.data.repository.edited
import io.github.soramaru.gitdock.data.repository.requireFreeTarget
import io.github.soramaru.gitdock.data.repository.withInstalledVersion
import io.github.soramaru.gitdock.domain.RepoCoordinates
import org.junit.Assert.*
import org.junit.Test

class RepoEditTest {
    private val coords = RepoCoordinates("team", "project")
    private val original = TrackedRepoEntity(coords.key, coords.owner, coords.repo, "Original",
        packageName = "app.project", discoveredPackageName = "app.first", installedVersionCode = 5L,
        installedVersionName = "5", source = RepoSource.AUTO_SCAN, autoLink = false, addedAt = 123L,
        latestTagName = "v6", latestAssetsJson = "[{}]", latestReleaseBody = "old", releaseEtag = "old-tag",
        lastCheckedAt = 456L, checkStatus = CheckStatus.UPDATE_AVAILABLE)

    @Test fun renameSurvivesInstalledRefreshAndOnlyPrereleaseChangeInvalidatesEtag() {
        val renamed = original.edited(coords, "  我的应用  ", false)
        assertEquals(original.copy(displayName = "我的应用", customDisplayName = true), renamed)
        val refreshed = renamed.withInstalledVersion(InstalledAppInfo("app.project", "Other", "7", 7))
        assertEquals("我的应用", refreshed.displayName)
        assertTrue(refreshed.customDisplayName)
        val reset = refreshed.edited(coords, " ", true)
        assertFalse(reset.customDisplayName)
        assertEquals(coords.repo, reset.displayName)
        assertNull(reset.releaseEtag)
    }

    @Test fun moveKeepsLocalIdentityButDropsAllReleaseFields() {
        val remote = GitHubRepository("next", GitHubOwner("maker", "image"), "new description")
        val moved = original.edited(RepoCoordinates("maker", "next"), "", true, remote)
        assertEquals(TrackedRepoEntity("maker/next", "maker", "next", "next", "new description", "image",
            packageName = "app.project", discoveredPackageName = "app.first", installedVersionCode = 5L,
            installedVersionName = "5", source = RepoSource.AUTO_SCAN, autoLink = false, addedAt = 123L,
            includePrerelease = true), moved)
    }

    @Test fun refusesOccupiedDestination() {
        val failure = assertThrows(IllegalStateException::class.java) { requireFreeTarget(occupied = true) }
        assertEquals("该 GitHub 仓库已在追踪列表中", failure.message)
    }
}
