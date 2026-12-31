package io.github.soramaru.gitdock.data.remote

import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal val gitDockJson = Json { ignoreUnknownKeys = true }

@Serializable
data class GitHubOwner(val login: String, @SerialName("avatar_url") val avatarUrl: String = "")

@Serializable
data class GitHubRepository(val name: String, val owner: GitHubOwner, val description: String? = null, @SerialName("private") val isPrivate: Boolean = false)

@Serializable
data class ReleaseAsset(val name: String, @SerialName("browser_download_url") val downloadUrl: String, val size: Long = -1)

@Serializable
data class GitHubRelease(
    val id: Long,
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<ReleaseAsset> = emptyList(),
)

data class RateLimit(val remaining: Int?, val resetAt: Long?)

typealias ApiResult<T> = GitHubResult<T>
typealias GitHubRepoDto = GitHubRepository

enum class ApkReleaseProbe { FOUND, ABSENT, RATE_LIMITED, FAILED }

sealed interface GitHubResult<out T> {
    data class Success<T>(val value: T, val etag: String?, val rateLimit: RateLimit?) : GitHubResult<T>
    data class NotModified(val rateLimit: RateLimit?) : GitHubResult<Nothing>
    data class NotFound(val rateLimit: RateLimit?) : GitHubResult<Nothing>
    data class RateLimited(val resetAt: Long?) : GitHubResult<Nothing>
    data class Error(val message: String) : GitHubResult<Nothing>
}

internal suspend fun <T> Call.consume(read: (Response) -> T): T {
    val closed = CompletableDeferred<Unit>()
    try {
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, exception: IOException) {
                    closed.complete(Unit)
                    continuation.resumeWithException(exception)
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(read) }
                    closed.complete(Unit)
                    continuation.resumeWith(result)
                }
            })
        }
    } catch (failure: CancellationException) {
        withContext(NonCancellable) { closed.await() }
        throw failure
    }
}

class GitHubApiClient(
    private val http: OkHttpClient,
    private val baseUrl: HttpUrl = "https://api.github.com/".toHttpUrl(),
) {
    private val lastRateLimit = MutableStateFlow<RateLimit?>(null)
    val rateLimit = lastRateLimit.asStateFlow()
    private val rateLock = Any()
    private var session = 0L
    private val probes = linkedMapOf<String, Pair<Long, ApkReleaseProbe>>()
    private var probeToken = ""
    @Volatile internal var rateLimitedUntilEpochSec = 0L
        private set
    @Volatile internal var limitEvent = 0L
        private set

    internal fun resetRateLimit(verified: RateLimit? = null) = synchronized(rateLock) {
        session++
        probes.clear()
        probeToken = ""
        rateLimitedUntilEpochSec = 0L
        lastRateLimit.value = verified
    }

    internal fun activeLimit(): GitHubResult.RateLimited? {
        val until = rateLimitedUntilEpochSec
        return if (until > System.currentTimeMillis() / 1000) GitHubResult.RateLimited(until * 1000) else null
    }

    internal fun canContinueBatch(event: Long): Boolean = event == limitEvent && activeLimit() == null

    private fun recordRate(requestSession: Long, rate: RateLimit?, limit: GitHubResult.RateLimited?) {
        synchronized(rateLock) {
            if (session != requestSession) return
            if (limit != null) {
                val now = System.currentTimeMillis() / 1000
                val until = limit.resetAt?.div(1000)?.takeIf { it > now } ?: (now + 60)
                rateLimitedUntilEpochSec = maxOf(rateLimitedUntilEpochSec, until)
                limitEvent++
                lastRateLimit.value = RateLimit(rate?.remaining ?: 0, rateLimitedUntilEpochSec * 1000)
            } else if (rate != null && activeLimit() == null) {
                lastRateLimit.value = rate
            }
        }
    }

    suspend fun getRepository(owner: String, repo: String, token: String = ""): GitHubResult<GitHubRepository> =
        request(path(owner, repo).build(), token)

    suspend fun getUserRepositories(token: String): ApiResult<List<GitHubRepoDto>> =
        request(baseUrl.newBuilder().addPathSegments("user/repos")
            .addQueryParameter("affiliation", "owner,collaborator").addQueryParameter("sort", "updated")
            .addQueryParameter("per_page", "100").build(), token)

    suspend fun hasApkRelease(owner: String, repo: String, token: String): ApkReleaseProbe =
        hasApkRelease(owner, repo, token, force = false)

    internal suspend fun hasApkRelease(owner: String, repo: String, token: String, force: Boolean): ApkReleaseProbe {
        val key = "$owner/$repo".lowercase()
        val generation = synchronized(rateLock) {
            if (probeToken != token) {
                probes.clear()
                probeToken = token
            }
            probes[key]?.let { (timestamp, result) ->
                if (!force && System.currentTimeMillis() - timestamp in 0 until 600_000L) return result
            }
            session
        }
        fun probe(release: GitHubRelease?): ApkReleaseProbe =
            if (release != null && !release.draft && release.assets.any { it.name.endsWith(".apk", true) }) {
                ApkReleaseProbe.FOUND
            } else ApkReleaseProbe.ABSENT

        val result = when (val latest = getLatestRelease(owner, repo, token = token)) {
            is GitHubResult.Success -> probe(latest.value)
            is GitHubResult.NotFound -> when (val list = getReleases(owner, repo, perPage = 1, token = token)) {
                is GitHubResult.Success -> probe(list.value.firstOrNull())
                is GitHubResult.NotFound -> ApkReleaseProbe.ABSENT
                is GitHubResult.RateLimited -> ApkReleaseProbe.RATE_LIMITED
                else -> ApkReleaseProbe.FAILED
            }
            is GitHubResult.RateLimited -> ApkReleaseProbe.RATE_LIMITED
            else -> ApkReleaseProbe.FAILED
        }
        if (result == ApkReleaseProbe.FOUND || result == ApkReleaseProbe.ABSENT) synchronized(rateLock) {
            if (generation == session && probeToken == token) {
                probes[key] = System.currentTimeMillis() to result
                if (probes.size > 256) probes.remove(probes.keys.first())
            }
        }
        return result
    }

    suspend fun getLatestRelease(owner: String, repo: String, etag: String? = null, token: String = ""): GitHubResult<GitHubRelease> =
        request(path(owner, repo).addPathSegments("releases/latest").build(), token, etag)

    suspend fun getReleases(owner: String, repo: String, perPage: Int = 15, token: String = "", etag: String? = null): GitHubResult<List<GitHubRelease>> =
        request(path(owner, repo).addPathSegment("releases").addQueryParameter("per_page", perPage.coerceIn(1, 100).toString()).build(), token, etag)

    suspend fun getRateLimit(token: String): GitHubResult<GitHubRateLimitResponse> =
        request(baseUrl.newBuilder().addPathSegment("rate_limit").build(), token, verify = true)

    private fun path(owner: String, repo: String) = baseUrl.newBuilder().addPathSegment("repos").addPathSegment(owner).addPathSegment(repo)

    private suspend inline fun <reified T> request(
        url: HttpUrl, token: String, etag: String? = null, verify: Boolean = false,
    ): GitHubResult<T> = withContext(Dispatchers.IO) {
        val requestSession = synchronized(rateLock) { session }
        try {
            val request = Request.Builder().url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "GitDock-Android")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .apply {
                    if (token.isNotBlank()) header("Authorization", "Bearer $token")
                    if (!etag.isNullOrBlank()) header("If-None-Match", etag)
                }.build()
            if (!verify) activeLimit()?.let { return@withContext it }
            http.newCall(request).consume { response ->
                val remaining = response.header("X-RateLimit-Remaining")?.toIntOrNull()
                val reset = response.header("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
                val rate = if (remaining != null || reset != null) RateLimit(remaining, reset) else null
                val retryAt = response.header("Retry-After")?.toLongOrNull()?.let { System.currentTimeMillis() + it * 1000 }
                val limit = when {
                    response.code == 429 || response.code == 403 && (remaining == 0 || retryAt != null) -> GitHubResult.RateLimited(retryAt ?: reset)
                    response.code == 403 && response.peekBody(4096).string().contains("rate limit", ignoreCase = true) -> GitHubResult.RateLimited(null)
                    else -> null
                }
                if (!verify) recordRate(requestSession, rate, limit)
                when {
                    limit != null -> limit
                    response.code == 304 -> GitHubResult.NotModified(rate)
                    response.code == 404 -> GitHubResult.NotFound(rate)
                    response.code == 401 -> GitHubResult.Error("GitHub Token 无效或已过期")
                    response.code == 403 -> GitHubResult.Error("GitHub 拒绝访问，请检查 Token 权限")
                    !response.isSuccessful -> GitHubResult.Error("GitHub 请求失败（HTTP ${response.code}）")
                    else -> GitHubResult.Success(gitDockJson.decodeFromString<T>(response.body?.string().orEmpty()), response.header("ETag"), rate)
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: IOException) {
            GitHubResult.Error("无法连接 GitHub，请检查网络后重试")
        } catch (_: IllegalArgumentException) {
            GitHubResult.Error("GitHub 返回的数据无法读取，或 Token 格式不正确")
        }
    }
}

@Serializable
data class GitHubRateLimitResponse(val rate: CoreRateLimit)

@Serializable
data class CoreRateLimit(val remaining: Int, val reset: Long)
