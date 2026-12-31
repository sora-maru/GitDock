package io.github.soramaru.gitdock.data.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

internal class OnlineMatchJob(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var enabled = true
    private var rotating = false
    private val running = mutableSetOf<Job>()
    @Volatile var credentialEpoch = 0L
        private set

    @Synchronized
    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) cancel()
    }

    @Synchronized
    fun start(action: suspend () -> Unit) {
        cancel()
        if (!enabled || rotating) return
        val next = scope.launch(start = CoroutineStart.LAZY) { action() }
        job = next
        running.add(next)
        next.invokeOnCompletion { synchronized(this) { running.remove(next) } }
        next.start()
    }

    suspend fun <T> manual(action: suspend (Long) -> T): T = coroutineScope {
        val current = coroutineContext.job
        val epoch = synchronized(this@OnlineMatchJob) {
            if (rotating) throw CancellationException("正在切换 GitHub 账号")
            running.add(current)
            credentialEpoch
        }
        try {
            action(epoch)
        } finally {
            synchronized(this@OnlineMatchJob) { running.remove(current) }
        }
    }

    suspend fun rotateCredentials(change: suspend () -> Unit) {
        val previous = synchronized(this) {
            check(!rotating)
            rotating = true
            credentialEpoch++
            running.toList()
        }
        try {
            previous.forEach { it.cancel() }
            previous.joinAll()
            change()
        } finally {
            synchronized(this) { rotating = false }
        }
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
        job = null
    }
}
