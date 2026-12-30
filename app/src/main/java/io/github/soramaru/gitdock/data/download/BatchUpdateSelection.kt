package io.github.soramaru.gitdock.data.download

import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import io.github.soramaru.gitdock.data.repository.decodeAssets

internal data class BatchDownload(val repo: TrackedRepoEntity, val tag: String, val asset: ReleaseAsset)
internal data class BatchUpdateSelection(val downloads: List<BatchDownload>, val skipped: Int)

internal fun selectBatchUpdates(repos: List<TrackedRepoEntity>, abis: List<String>): BatchUpdateSelection {
    val updates = repos.filter { it.checkStatus == CheckStatus.UPDATE_AVAILABLE }
    val downloads = updates.mapNotNull { repo ->
        val tag = repo.latestTagName ?: return@mapNotNull null
        val choice = ApkAssetSelector.recommend(decodeAssets(repo.latestAssetsJson), abis) ?: return@mapNotNull null
        BatchDownload(repo, tag, choice.asset)
    }
    return BatchUpdateSelection(downloads, updates.size - downloads.size)
}
