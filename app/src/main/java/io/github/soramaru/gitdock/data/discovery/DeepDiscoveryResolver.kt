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
    val extractedHint: RepoCoordinates? = null,
    val verificationFailed: Boolean = false,
    val skippedWeakLinks: Boolean = false,
)

internal fun ApkScanCacheEntity.verifiedFor(app: InstalledAppInfo) = app.lastUpdateTime > 0L &&
    apkLastModified == app.lastUpdateTime && verifiedLastModified == app.lastUpdateTime

internal class DeepDiscoveryResolver(private val api: GitHubApiClient, private val cache: ApkScanCacheDao) {
    private val permits = Semaphore(3)
    private val githubPackage = Regex("(?:io|com)[.]github[.]([a-zA-Z0-9_]+)[.]([a-zA-Z0-9_]+)")
    private data class Hint(val coords: RepoCoordinates, val reason: String, val score: Int, val strong: Boolean)

    private data class AppHints(
        val app: InstalledAppInfo,
        val hints: List<Hint>,
        val extractedHint: RepoCoordinates?,
        val incomplete: Boolean,
        val skippedWeakLinks: Boolean,
    )

    suspend fun resolve(
        apps: List<InstalledAppInfo>, settings: UserPreferences, force: Boolean = false,
        ignored: Set<Pair<String, String>> = emptySet(),
        onVerifying: () -> Unit = {},
        onResults: suspend (List<DeepResult>) -> Unit = {},
    ): List<DeepResult> = coroutineScope {
        if (apps.isEmpty()) return@coroutineScope emptyList()
        val token = settings.githubToken
        val local = apps.map { app ->
            async(Dispatchers.IO) {
                permits.withPermit { collectHints(app, settings, force, ignored) }
            }
        }.awaitAll()

        val matchAccount = settings.enableUserRepoMatch && token.isNotBlank()
        if (matchAccount || local.any { it.hints.isNotEmpty() }) onVerifying()
        val account = if (matchAccount) api.getUserRepositories(token) else null
        val repositories = if (account is GitHubResult.Success) account.value else emptyList()
        val repos = repositories.mapNotNull { repo ->
            GitHubUrlParser.parse("${repo.owner.login}/${repo.name}")?.let { it to repo.isPrivate }
        }.toMap()
        val privacy = repos.entries.associate { it.key.key to it.value }
        val queue = local.map { item ->
            val app = item.app
            val tokens = AppTokens(app.packageName, app.appName)
            val personal = repos.keys.mapNotNull { repo ->
                val similarity = tokens.similarity(repo.repo)
                if (similarity == 0 || (app.packageName to repo.key) in ignored) null else Hint(repo, "来自我的 GitHub 仓库",
                    (if (similarity == 2) 92 else 65) + if (tokens.ownerMatches(repo.owner)) 3 else 0, similarity == 2)
            }.sortedByDescending { it.score }
            val hints = item.hints + if (force) personal else personal.take(3)
            item.copy(
                hints = hints.sortedByDescending { it.score }.distinctBy { it.coords.key },
                incomplete = item.incomplete || (account != null && account !is GitHubResult.Success) || (!force && personal.size > 3),
            )
        }.sortedWith(compareByDescending<AppHints> { item -> item.hints.any { it.strong } }
            .thenByDescending { it.hints.firstOrNull()?.score ?: 0 }.thenBy { it.app.appName })

        val occurrences = queue.flatMap { it.hints }.groupingBy { it.coords.key }.eachCount()
        val deferred = mutableListOf<DeepResult>()
        val results = queue.map { item ->
            currentCoroutineContext().ensureActive()
            val result = verify(item, token, force, privacy)
            if (result.automatic && occurrences[result.candidates.single().repoKey] == 1) {
                onResults(listOf(result))
            } else deferred.add(result)
            result
        }
        if (deferred.isNotEmpty()) onResults(deferred)
        results
    }

    private suspend fun collectHints(
        app: InstalledAppInfo, settings: UserPreferences, force: Boolean, ignored: Set<Pair<String, String>>,
    ): AppHints {
        val tokens = AppTokens(app.packageName, app.appName)
        fun excluded(key: String) = (app.packageName to key) in ignored
        val hints = mutableListOf<Hint>()
        val signals = if (settings.enableApkDeepScan) scan(app) else emptyList()
        val anonymous = settings.githubToken.isBlank() && !force
        val available = signals.orEmpty().filterNot { excluded(it.coordinates.key) }
        val eligible = available.filterNot { signal ->
            val coords = signal.coordinates
            anonymous && signal.signalType == ApkSignalType.REPO_LINK &&
                tokens.similarity(coords.repo) == 0 && !tokens.ownerMatches(coords.owner)
        }.sortedByDescending { it.score }
        for (signal in if (force) eligible else eligible.take(2)) {
            hints.add(Hint(signal.coordinates, signal.reason, signal.score, tokens.supports(signal)))
        }
        if (settings.enableOnlineCatalogMatch) {
            githubPackage.matchEntire(app.packageName)?.let { match ->
                val (user, repo) = match.destructured
                GitHubUrlParser.parse("${user.replace('_', '-')}/$repo")?.let {
                    if (!excluded(it.key)) hints.add(Hint(it, "来自 GitHub 包名", 95, true))
                }
            }
        }
        return AppHints(app, hints, signals?.maxByOrNull { it.score }?.coordinates,
            signals == null || (!force && eligible.size > 2), skippedWeakLinks = eligible.size < available.size)
    }

    private suspend fun verify(item: AppHints, token: String, force: Boolean, privacy: Map<String, Boolean>): DeepResult {
        val app = item.app
        var verificationFailed = false
        val candidates = mutableListOf<DiscoveryCandidateEntity>()
        var automaticProbe: ProbeResult? = null
        for (hint in item.hints) {
            currentCoroutineContext().ensureActive()
            val coords = hint.coords
            val probe = api.probeRelease(coords.owner, coords.repo, token, force)
            when (probe.status) {
                ApkReleaseProbe.FOUND, ApkReleaseProbe.PRERELEASE -> {
                    val privateRepo = privacy[coords.key] ?: if (token.isBlank()) false else {
                        val metadata = api.getRepository(coords.owner, coords.repo, token)
                        if (metadata !is GitHubResult.Success) {
                            verificationFailed = true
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
                ApkReleaseProbe.FAILED -> verificationFailed = true
                ApkReleaseProbe.RATE_LIMITED -> {
                    verificationFailed = true
                    break
                }
            }
        }
        val incomplete = item.incomplete || verificationFailed
        val automatic = !incomplete && candidates.size == 1 && automaticProbe != null
        return DeepResult(app, candidates, automatic, incomplete, automaticProbe.takeIf { automatic },
            item.extractedHint, verificationFailed, item.skippedWeakLinks)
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
