package io.github.soramaru.gitdock.data.discovery

import io.github.soramaru.gitdock.data.local.ApkScanCacheDao
import io.github.soramaru.gitdock.data.local.ApkScanCacheEntity
import io.github.soramaru.gitdock.data.local.DiscoveryCandidateEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.remote.ApkReleaseProbe
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.GitHubResult
import io.github.soramaru.gitdock.data.remote.ProbeResult
import io.github.soramaru.gitdock.data.remote.gitDockJson
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.domain.RepoCoordinates
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString

internal data class DeepResult(
    val app: InstalledAppInfo,
    val candidates: List<DiscoveryCandidateEntity>,
    val automatic: Boolean,
    val incomplete: Boolean,
    val automaticProbe: ProbeResult? = null,
)

internal fun ApkScanCacheEntity.verifiedFor(app: InstalledAppInfo) = app.lastUpdateTime > 0L &&
    apkLastModified == app.lastUpdateTime && verifiedLastModified == app.lastUpdateTime

internal class DeepDiscoveryResolver(private val api: GitHubApiClient, private val cache: ApkScanCacheDao) {
    private val permits = Semaphore(3)
    private val githubPackage = Regex("(?:io|com)[.]github[.]([a-zA-Z0-9_]+)[.]([a-zA-Z0-9_]+)")
    private data class Hint(val coords: RepoCoordinates, val reason: String, val score: Int, val strong: Boolean)

    suspend fun resolve(
        apps: List<InstalledAppInfo>, settings: UserPreferences, force: Boolean = false,
        ignored: Set<Pair<String, String>> = emptySet(),
    ): List<DeepResult> = coroutineScope {
        if (apps.isEmpty()) return@coroutineScope emptyList()
        val token = settings.githubToken
        val account = if (settings.enableUserRepoMatch && token.isNotBlank()) {
            permits.withPermit { api.getUserRepositories(token) }
        } else null
        val repositories = if (account is GitHubResult.Success) account.value else emptyList()
        val repos = repositories.mapNotNull { repo ->
            GitHubUrlParser.parse("${repo.owner.login}/${repo.name}")?.let { it to repo.isPrivate }
        }.toMap()
        val privacy = repos.entries.associate { it.key.key to it.value }
        apps.map { app ->
            async(Dispatchers.IO) {
                permits.withPermit {
                    val tokens = AppTokens(app.packageName, app.appName)
                    fun excluded(key: String) = (app.packageName to key) in ignored
                    val hints = mutableListOf<Hint>()
                    var incomplete = account != null && account !is GitHubResult.Success
                    if (settings.enableApkDeepScan) {
                        val signals = scan(app)?.filterNot { excluded(it.coordinates.key) }
                        if (signals == null || signals.size > 2) incomplete = true
                        signals.orEmpty().take(2).forEach { signal ->
                            hints.add(Hint(signal.coordinates, signal.reason, signal.score, tokens.supports(signal)))
                        }
                    }
                    if (settings.enableOnlineCatalogMatch) {
                        githubPackage.matchEntire(app.packageName)?.let { match ->
                            val (user, repo) = match.destructured
                            GitHubUrlParser.parse("${user.replace('_', '-')}/$repo")?.let {
                                if (!excluded(it.key)) hints.add(Hint(it, "来自 GitHub 包名", 95, true))
                            }
                        }
                    }
                    val personal = repos.keys.mapNotNull { repo ->
                        val similarity = tokens.similarity(repo.repo)
                        if (similarity == 0 || excluded(repo.key)) null else Hint(repo, "来自我的 GitHub 仓库",
                            (if (similarity == 2) 92 else 65) + if (tokens.ownerMatches(repo.owner)) 3 else 0, similarity == 2)
                    }.sortedByDescending { it.score }
                    if (personal.size > 3) incomplete = true
                    hints.addAll(personal.take(3))
                    val candidates = mutableListOf<DiscoveryCandidateEntity>()
                    var automaticProbe: ProbeResult? = null
                    for (hint in hints.sortedByDescending { it.score }.distinctBy { it.coords.key }) {
                        currentCoroutineContext().ensureActive()
                        val coords = hint.coords
                        val probe = api.probeRelease(coords.owner, coords.repo, token, force)
                        when (probe.status) {
                            ApkReleaseProbe.FOUND, ApkReleaseProbe.PRERELEASE -> {
                                val privateRepo = privacy[coords.key] ?: if (token.isBlank()) false else {
                                    val metadata = api.getRepository(coords.owner, coords.repo, token)
                                    if (metadata !is GitHubResult.Success) {
                                        incomplete = true
                                        continue
                                    }
                                    metadata.value.isPrivate
                                }
                                val preview = probe.status == ApkReleaseProbe.PRERELEASE
                                candidates.add(DiscoveryCandidateEntity(app.packageName, coords.key, coords.owner, coords.repo,
                                    app.appName, hint.reason + if (preview) " · 仅预发布，确认后包含预发布版本" else "", hint.score,
                                    isPrivate = privateRepo, includePrerelease = preview, apkLastModified = app.lastUpdateTime))
                                if (!preview && hint.strong) automaticProbe = probe
                            }
                            ApkReleaseProbe.ABSENT -> Unit
                            ApkReleaseProbe.FAILED -> incomplete = true
                            ApkReleaseProbe.RATE_LIMITED -> {
                                incomplete = true
                                break
                            }
                        }
                    }
                    val automatic = !incomplete && candidates.size == 1 && automaticProbe != null
                    DeepResult(app, candidates, automatic, incomplete, automaticProbe.takeIf { automatic })
                }
            }
        }.awaitAll()
    }

    private suspend fun scan(app: InstalledAppInfo): List<ApkGithubSignal>? {
        val cached = cache.get(app.packageName)
        if (cached != null && cached.apkLastModified == app.lastUpdateTime) {
            try {
                return gitDockJson.decodeFromString<List<ApkGithubSignal>>(cached.candidatesJson)
            } catch (_: IllegalArgumentException) {
                Unit
            }
        }
        val path = app.sourceDir ?: return emptyList()
        val context = currentCoroutineContext()
        val signals = try {
            ApkGithubExtractor.extractCandidatesFromApk(File(path), app.packageName, app.appName) { context.ensureActive() }
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        cache.save(ApkScanCacheEntity(app.packageName, app.lastUpdateTime, gitDockJson.encodeToString(signals)))
        return signals
    }
}
