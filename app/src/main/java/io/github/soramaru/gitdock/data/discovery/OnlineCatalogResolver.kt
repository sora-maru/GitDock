package io.github.soramaru.gitdock.data.discovery

import io.github.soramaru.gitdock.data.remote.consume
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.domain.RepoCoordinates
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

class OnlineCatalogResolver(
    private val http: OkHttpClient,
    private val base: HttpUrl = "https://gitlab.com/fdroid/fdroiddata/-/raw/master/metadata/".toHttpUrl(),
) {
    private sealed interface Match {
        data class Found(val repo: RepoCoordinates) : Match
        data object Missing : Match
    }

    private val cache = ConcurrentHashMap<String, Match>()
    private val permits = Semaphore(3)
    private val launchLock = Mutex()
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
    private var nextRequest = 0L
    private var pausedUntil = 0L

    fun cached(packageName: String): RepoCoordinates? = (cache[packageName] as? Match.Found)?.repo

    suspend fun resolve(packageName: String): RepoCoordinates? = permits.withPermit {
        currentCoroutineContext().ensureActive()
        if (!packagePattern.matches(packageName)) return@withPermit null
        cache[packageName]?.let { return@withPermit (it as? Match.Found)?.repo }
        val allowed = launchLock.withLock {
            val now = System.nanoTime() / 1_000_000L
            if (now < pausedUntil) false else {
                delay((nextRequest - now).coerceAtLeast(0))
                nextRequest = System.nanoTime() / 1_000_000L + 220L
                true
            }
        }
        if (!allowed) return@withPermit null
        val url = base.newBuilder().addPathSegment("$packageName.yml").build()
        val request = Request.Builder().url(url).header("User-Agent", "GitDock-Android").build()
        try {
            currentCoroutineContext().ensureActive()
            val (match, retrySeconds) = http.newCall(request).consume { response ->
                when (response.code) {
                    200 -> {
                        val metadata = response.peekBody(512L * 1024).string()
                        val repo = coordinates(metadata, "SourceCode") ?: coordinates(metadata, "Repo")
                        (repo?.let { Match.Found(it) } ?: Match.Missing) to null
                    }
                    404 -> Match.Missing to null
                    429, 503 -> null to (response.header("Retry-After")?.toLongOrNull() ?: 30L)
                    else -> null to null
                }
            }
            if (retrySeconds != null) launchLock.withLock {
                pausedUntil = System.nanoTime() / 1_000_000L + retrySeconds.coerceIn(1L, 600L) * 1000L
            }
            if (match != null) cache[packageName] = match
            (match as? Match.Found)?.repo
        } catch (_: IOException) {
            null
        }
    }

    private fun coordinates(metadata: String, field: String): RepoCoordinates? {
        val value = metadata.lineSequence().firstOrNull { it.startsWith("$field:") }
            ?.substringAfter(':')?.trim()?.trim('\'', '"') ?: return null
        if (!value.startsWith("https://github.com/", ignoreCase = true) &&
            !value.startsWith("http://github.com/", ignoreCase = true)) return null
        return GitHubUrlParser.parse(value)
    }
}
