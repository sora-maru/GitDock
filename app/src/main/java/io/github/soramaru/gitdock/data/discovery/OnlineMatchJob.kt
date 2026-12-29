package io.github.soramaru.gitdock.data.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class OnlineMatchJob(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var enabled = true

    @Synchronized
    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) cancel()
    }

    @Synchronized
    fun start(action: suspend () -> Unit) {
        cancel()
        if (enabled) job = scope.launch { action() }
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
        job = null
    }
}
