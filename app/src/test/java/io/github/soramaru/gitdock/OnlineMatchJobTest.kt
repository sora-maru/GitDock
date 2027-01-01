package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.DeepResult
import io.github.soramaru.gitdock.data.discovery.DiscoveryMatch
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.discovery.OnlineMatchJob
import io.github.soramaru.gitdock.data.local.DiscoveryCandidateEntity
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.repository.OnlineMatchRound
import io.github.soramaru.gitdock.data.repository.matchOnlineRemainder
import io.github.soramaru.gitdock.domain.RepoCoordinates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OnlineMatchJobTest {
    private val coords = RepoCoordinates("owner", "shared")
    private val first = InstalledAppInfo("app.first", "First", "1", 1)
    private val original = TrackedRepoEntity(coords.key, coords.owner, coords.repo, first.appName,
        packageName = first.packageName, discoveredPackageName = first.packageName, source = RepoSource.AUTO_SCAN)

    private fun match(name: String) = DiscoveryMatch(first.copy(packageName = name), coords, name)

    @Test fun conflictingPackageRollsBackOnlyTheFirstAutomaticInsert() = runTest {
        val rows = mutableMapOf<String, TrackedRepoEntity>()
        val round = OnlineMatchRound({ rows[it] }) { rows.remove(it) }
        val added = round.record(match(first.packageName)) {
            rows[coords.key] = original
            listOf(coords.key)
        }
        assertEquals(listOf(coords.key), added)
        round.record(match(first.packageName)) { error("重复命中不应重新插入") }
        assertEquals(original, rows[coords.key])
        rows[coords.key] = original.copy(lastCheckedAt = 123L, latestTagName = "v2")
        round.record(match("app.second")) { error("冲突包不应抢绑") }
        assertNull(rows[coords.key])
        round.record(match("app.third")) { error("后续命中不应重新绑定") }
        assertNull(rows[coords.key])
    }

    @Test fun conflictPreservesExistingEditedAndReplacedRows() = runTest {
        val existing = OnlineMatchRound({ original }) { error("不应撤销此前已有的仓库") }
        existing.record(match(first.packageName)) { emptyList() }
        existing.record(match("app.second")) { error("不应重复插入") }
        for (edited in listOf(
            original.copy(displayName = "Renamed", customDisplayName = true),
            original.copy(includePrerelease = true),
            original.copy(autoLink = false),
            original.copy(addedAt = original.addedAt + 1),
            original.copy(source = RepoSource.MANUAL),
        )) {
            var row = original
            val round = OnlineMatchRound({ row }) { error("不应撤销用户编辑或重新添加的仓库") }
            round.record(match(first.packageName)) { listOf(coords.key) }
            row = edited
            round.record(match("app.second")) { error("不应重新绑定") }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun onlineHitsAreSavedBeforeCancellationAndOnlyMissesReachTheCatalog() = runTest {
        val job = OnlineMatchJob(backgroundScope)
        val requested = mutableSetOf<String>()
        val saved = mutableListOf<String>()
        val candidate = DiscoveryCandidateEntity("app.review", "owner/repo", "owner", "repo", "Review", "APK", 75)
        val results = listOf("app.slow", "app.fast", "app.bound", "app.review").map { name ->
            val app = InstalledAppInfo(name, name, "1", 1)
            DeepResult(app, listOf(candidate).filter { it.packageName == name }, automatic = false, incomplete = false)
        }
        job.start {
            matchOnlineRemainder(results, setOf("app.bound"), lookup = { app ->
                requested.add(app.packageName)
                if (app.packageName == "app.slow") awaitCancellation()
                DiscoveryMatch(app, RepoCoordinates("owner", "fast"), app.appName)
            }) { saved.add(it.app.packageName) }
        }
        runCurrent()
        assertEquals(setOf("app.slow", "app.fast"), requested)
        assertEquals(listOf("app.fast"), saved)
        job.cancel()
        runCurrent()
        assertEquals(listOf("app.fast"), saved)
    }

    @Test fun credentialChangeWaitsForBothBackgroundAndManualScans() = runTest {
        val scans = OnlineMatchJob(backgroundScope)
        val finished = mutableSetOf<String>()
        val backgroundStarted = CompletableDeferred<Unit>()
        val manualStarted = CompletableDeferred<Unit>()
        scans.start {
            backgroundStarted.complete(Unit)
            try { awaitCancellation() } finally { finished.add("background") }
        }
        val manual = launch {
            scans.manual { epoch ->
                assertEquals(0L, epoch)
                manualStarted.complete(Unit)
                try { awaitCancellation() } finally { finished.add("manual") }
            }
        }
        backgroundStarted.await()
        manualStarted.await()
        scans.rotateCredentials {
            assertEquals(setOf("manual", "background"), finished)
            assertEquals(1L, scans.credentialEpoch)
        }
        manual.join()
        assertEquals(1L, scans.manual { it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun disablingCancelsInFlightAndQueuedMatches() = runTest {
        val job = OnlineMatchJob(backgroundScope)
        val requests = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val permit = Semaphore(1)

        job.start {
            try {
                coroutineScope {
                    listOf("app.first", "app.queued").map { packageName ->
                        async {
                            permit.withPermit {
                                requests.add(packageName)
                                started.complete(Unit)
                                awaitCancellation()
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                cancelled.complete(Unit)
            }
        }

        started.await()
        job.setEnabled(false)
        cancelled.await()
        assertEquals(listOf("app.first"), requests)

        val restarted = CompletableDeferred<Unit>()
        job.start { restarted.complete(Unit) }
        runCurrent()
        assertFalse(restarted.isCompleted)
        job.setEnabled(true)
        job.start { restarted.complete(Unit) }
        restarted.await()
    }
}
