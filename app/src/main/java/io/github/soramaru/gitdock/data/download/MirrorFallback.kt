package io.github.soramaru.gitdock.data.download

import io.github.soramaru.gitdock.data.preferences.UserPreferences
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class MirrorCandidate(val sourceId: String, val url: String)

internal class DownloadFailure(override val message: String, val retryable: Boolean = false) : IOException(message)

internal fun mirrorCandidates(original: String, settings: UserPreferences, isPrivate: Boolean = false): List<MirrorCandidate> {
    val direct = MirrorUrlBuilder.build(original, "direct")
    if (isPrivate) {
        val url = direct.toHttpUrl()
        require(url.host == "github.com" && url.port == 443) { "私有仓库仅支持 GitHub 官方直链" }
        return listOf(MirrorCandidate("direct", direct))
    }
    val selected = MirrorPresets.find(settings.downloadSourceId).id
    if (selected == "direct") return listOf(MirrorCandidate(selected, direct))
    if (!settings.autoMirrorFallback) return listOf(MirrorCandidate(selected,
        MirrorUrlBuilder.build(original, selected, settings.customMirrorPrefix)))

    val seen = mutableSetOf(direct.toHttpUrl())
    val mirrors = (listOf(selected) + MirrorPresets.all.map { it.id }).distinct().filterNot { it == "direct" }
    return mirrors.mapNotNull { id ->
        val url = runCatching { MirrorUrlBuilder.build(original, id, settings.customMirrorPrefix) }.getOrNull()
        url?.takeIf { seen.add(it.toHttpUrl()) }?.let { MirrorCandidate(id, it) }
    } + MirrorCandidate("direct", direct)
}

internal fun isRetryableMirrorStatus(code: Int): Boolean = code in setOf(403, 404, 429) || code in 500..599

internal suspend fun <T> withMirrorFallback(
    candidates: List<MirrorCandidate>,
    attempt: suspend (MirrorCandidate, Int) -> T,
): T {
    require(candidates.isNotEmpty())
    candidates.forEachIndexed { index, candidate ->
        currentCoroutineContext().ensureActive()
        try {
            return attempt(candidate, index)
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            if (index == candidates.lastIndex || failure is DownloadFailure && !failure.retryable) throw failure
        }
    }
    throw IllegalStateException("No download source attempted")
}
