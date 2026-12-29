package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.OnlineMatchJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OnlineMatchJobTest {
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
