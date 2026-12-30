package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.worker.updateNotificationSignature
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateNotificationSignatureTest {
    private fun repo(name: String) = TrackedRepoEntity("owner/$name", "owner", name, name,
        source = RepoSource.MANUAL, checkStatus = CheckStatus.UPDATE_AVAILABLE, latestTagName = "v1")

    @Test fun suppressesEmptyAndUnchangedUpdatesRegardlessOfOrderingOrDisplayName() {
        val updates = listOf(repo("first"), repo("second"))
        val previous = requireNotNull(updateNotificationSignature(updates, ""))
        assertNull(updateNotificationSignature(emptyList(), previous))
        assertNull(updateNotificationSignature(updates.reversed().map { it.copy(displayName = "改名") }, previous))
    }

    @Test fun notifiesAgainForNewTagsAndNewProjects() {
        val first = repo("first")
        val previous = requireNotNull(updateNotificationSignature(listOf(first), ""))
        assertNotNull(updateNotificationSignature(listOf(first.copy(latestTagName = "v2")), previous))
        assertNotNull(updateNotificationSignature(listOf(first, repo("new")), previous))
    }
}
