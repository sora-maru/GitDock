package io.github.soramaru.gitdock.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.soramaru.gitdock.GitDockApplication
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.notification.NotificationHelper
import kotlinx.coroutines.flow.first

internal fun updateNotificationSignature(updates: List<TrackedRepoEntity>, previous: String): String? =
    updates.sortedBy { it.repoKey }.joinToString("\n") { "${it.repoKey}=${it.latestTagName}" }
        .takeIf { it.isNotEmpty() && it != previous }

class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GitDockApplication).container
        val preferences = container.preferences
        if (preferences.values.first().backgroundCheckIntervalHours <= 0) return Result.success()
        val updates = container.repository.refreshAll().filter { it.checkStatus == CheckStatus.UPDATE_AVAILABLE }
        val settings = preferences.values.first()
        val signature = updateNotificationSignature(updates, settings.lastNotifiedUpdatesSignature)
        if (settings.backgroundCheckIntervalHours > 0 && signature != null &&
            NotificationHelper.updates(applicationContext, updates.map { it.displayName })) {
            preferences.setLastNotifiedUpdatesSignature(signature)
        }
        return Result.success()
    }
}
