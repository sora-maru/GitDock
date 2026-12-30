package io.github.soramaru.gitdock.data.discovery

import io.github.soramaru.gitdock.data.local.OnlineLookupCacheDao
import io.github.soramaru.gitdock.data.local.OnlineLookupCacheEntity
import io.github.soramaru.gitdock.data.remote.consume
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.domain.RepoCoordinates
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup

internal val androidPackagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
internal const val ONLINE_LOOKUP_TTL_MS = 7 * 24 * 3600 * 1000L

internal fun parseFDroidYaml(metadata: String): RepoCoordinates? {
    fun coordinates(field: String): RepoCoordinates? {
        val value = metadata.lineSequence().firstOrNull { it.startsWith("$field:") }
            ?.substringAfter(':')?.substringBefore(" #")?.trim()?.trim('\'', '"') ?: return null
        if (!value.startsWith("https://github.com/", true) && !value.startsWith("http://github.com/", true)) return null
        return GitHubUrlParser.parse(value)
    }
    return coordinates("SourceCode") ?: coordinates("Repo")
}

fun parseIzzyOnDroidHtml(html: String): RepoCoordinates? {
    val page = Jsoup.parse(html)
    page.select("footer, header, nav, aside, [role=banner], [role=contentinfo], [role=navigation], " +
        "[id*=footer], [class*=footer], #header, .header, [id*=sponsor], [class*=sponsor], #donate, .donate").remove()
    val labels = setOf("source", "source code", "sources", "repo", "repository")
    fun isSource(label: String) = label.trim().trimEnd(':').trim().lowercase() in labels
    val sourceLinks = page.select("a[href]").asSequence().filter { isSource(it.text()) }.toMutableSet()
    page.select("tr").forEach { row ->
        val cells = row.children()
        if (cells.size == 2 && cells[0].tagName() in setOf("th", "td") && isSource(cells[0].text())) {
            sourceLinks.addAll(cells[1].select("a[href]"))
        }
    }
    page.select("dt").forEach { label ->
        val value = label.nextElementSibling()
        if (isSource(label.text()) && value?.tagName() == "dd") sourceLinks.addAll(value.select("a[href]"))
    }
    return sourceLinks.mapNotNull { link ->
        val href = link.attr("href")
        val url = href.toHttpUrlOrNull() ?: return@mapNotNull null
        if (!url.isHttps || url.host != "github.com" || url.encodedPath.trimEnd('/').count { it == '/' } != 2) null
        else GitHubUrlParser.parse(href)
    }.distinctBy { it.key }.singleOrNull()
}

class OnlineCatalogResolver(
    private val http: OkHttpClient,
    private val cache: OnlineLookupCacheDao,
    private val fdroidBase: HttpUrl = "https://gitlab.com/fdroid/fdroiddata/-/raw/master/metadata/".toHttpUrl(),
    private val izzyBase: HttpUrl = "https://apt.izzysoft.de/fdroid/index/apk/".toHttpUrl(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Lookup(val completed: Boolean, val repo: RepoCoordinates? = null, val retrySeconds: Long? = null)
    private val permits = Semaphore(3)
    private val launchLock = Mutex()
    private var nextRequest = 0L
    private var pausedUntil = 0L

    private suspend fun cachedEntry(packageName: String): OnlineLookupCacheEntity? =
        cache.get(packageName)?.takeIf { now() - it.checkedAt in 0 until ONLINE_LOOKUP_TTL_MS }

    private fun OnlineLookupCacheEntity.coordinates(): RepoCoordinates? =
        if (owner != null && repo != null) RepoCoordinates(owner, repo) else null

    suspend fun cached(packageName: String): RepoCoordinates? = cachedEntry(packageName)?.coordinates()

    suspend fun resolve(packageName: String): RepoCoordinates? = permits.withPermit {
        if (!androidPackagePattern.matches(packageName)) return@withPermit null
        cachedEntry(packageName)?.let { return@withPermit it.coordinates() }

        val allowed = launchLock.withLock {
            val time = monotonicMillis()
            if (time < pausedUntil) false else {
                delay((nextRequest - time).coerceAtLeast(0))
                nextRequest = monotonicMillis() + 220L
                true
            }
        }
        val fdroid = if (allowed) lookup(fdroidBase, "$packageName.yml", ::parseFDroidYaml) else Lookup(false)
        fdroid.retrySeconds?.let { seconds ->
            launchLock.withLock {
                pausedUntil = maxOf(pausedUntil, monotonicMillis() + seconds.coerceIn(1L, 600L) * 1000L)
            }
        }
        if (fdroid.repo != null) {
            remember(packageName, "fdroid", fdroid.repo)
            return@withPermit fdroid.repo
        }
        val izzy = lookup(izzyBase, packageName, ::parseIzzyOnDroidHtml)
        if (izzy.repo != null) remember(packageName, "izzyondroid", izzy.repo)
        else if (fdroid.completed && izzy.completed) remember(packageName, "none", null)
        izzy.repo
    }

    private suspend fun remember(packageName: String, source: String, repo: RepoCoordinates?) {
        cache.save(OnlineLookupCacheEntity(packageName, repo?.owner, repo?.repo, source, now()))
    }

    private suspend fun lookup(base: HttpUrl, path: String, parse: (String) -> RepoCoordinates?): Lookup {
        val url = base.newBuilder().addPathSegment(path).build()
        val request = Request.Builder().url(url).header("User-Agent", "GitDock-Android").build()
        return try {
            http.newCall(request).consume { response ->
                when (response.code) {
                    200 -> {
                        val limit = 2L * 1024 * 1024
                        val sample = response.peekBody(limit + 1).bytes()
                        if (sample.size > limit) Lookup(false) else Lookup(true, parse(sample.toString(Charsets.UTF_8)))
                    }
                    404, 410 -> Lookup(true)
                    429, 503 -> Lookup(false, retrySeconds = response.header("Retry-After")?.toLongOrNull() ?: 30L)
                    else -> Lookup(false)
                }
            }
        } catch (_: IOException) {
            Lookup(false)
        }
    }

    private fun monotonicMillis() = System.nanoTime() / 1_000_000L
}
