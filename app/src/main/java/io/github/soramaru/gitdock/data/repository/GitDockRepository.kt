package io.github.soramaru.gitdock.data.repository

import androidx.room.withTransaction
import io.github.soramaru.gitdock.data.discovery.AppDiscoveryEngine
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.GitDockDatabase
import io.github.soramaru.gitdock.data.local.IgnoredDiscoveryEntity
import io.github.soramaru.gitdock.data.local.ReleaseCacheEntity
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.GitHubRelease
import io.github.soramaru.gitdock.data.remote.GitHubResult
import io.github.soramaru.gitdock.data.remote.RateLimit
import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import io.github.soramaru.gitdock.data.remote.gitDockJson
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.domain.RepoCoordinates
import io.github.soramaru.gitdock.domain.VersionComparator
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

data class RemovedRepo(val repo: TrackedRepoEntity, val ignoredPackage: String?)

class GitDockRepository(
    private val database: GitDockDatabase,
    private val api: GitHubApiClient,
    private val discovery: AppDiscoveryEngine,
    private val preferences: UserPreferencesRepository,
) {
    private val tracked = database.trackedRepos()
    private val ignored = database.ignoredDiscoveries()
    private val cache = database.releaseCache()
    private val permits = Semaphore(4)
    private val scanLock = Mutex()
    private val bulkLock = Mutex()
    private val checks = ConcurrentHashMap<String, Mutex>()
    private val scanningState = MutableStateFlow(false)
    private val refreshingState = MutableStateFlow(false)
    private val tokenRate = MutableStateFlow<RateLimit?>(null)
    val scanning = scanningState.asStateFlow()
    val refreshing = refreshingState.asStateFlow()
    val repos = tracked.observeAll()
    val ignoredItems = ignored.observeAll()
    val rateLimit = api.rateLimit
    val verifiedRateLimit = tokenRate.asStateFlow()

    fun observe(key: String) = tracked.observe(key)
    fun releases(key: String) = cache.observe(key)
    suspend fun installedApps() = discovery.installedApps()
    suspend fun restoreIgnored(packageName: String) = ignored.delete(packageName)
    suspend fun clearIgnored() = ignored.clear()

    suspend fun start(onFailure: suspend (String) -> Unit) {
        tracked.clearInterruptedChecks()
        val settings = preferences.values.first()
        try {
            if (settings.autoScanOnLaunch) scan() else refreshInstalled()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            onFailure("读取本机应用失败，可稍后重新扫描")
        }
        if (settings.autoCheckOnLaunch) checkAll()
    }

    suspend fun scan(): Int = scanLock.withLock {
        scanningState.value = true
        try {
            val settings = preferences.values.first()
            val result = discovery.discover(ignored.getAll().map { it.packageName }.toSet(), settings.enableOnlineCatalogMatch)
            val installedByName = result.installed.associateBy { it.packageName }
            val candidates = result.matches.groupBy { it.coordinates.key }
            val added = database.withTransaction {
                val ignoredNow = ignored.getAll().map { it.packageName }.toSet()
                val existing = tracked.getAll()
                val existingKeys = existing.map { it.repoKey }.toSet()
                existing.forEach { repo ->
                    val app = if (repo.packageName != null) installedByName[repo.packageName]
                    else if (repo.autoLink) candidates[repo.repoKey].orEmpty().filterNot { it.app.packageName in ignoredNow }.singleOrNull()?.app
                    else null
                    updateInstalled(repo, app)
                }
                candidates.filterKeys { it !in existingKeys }.values.count { choices ->
                    val exact = choices.filterNot { it.app.packageName in ignoredNow }
                    val match = exact.singleOrNull() ?: return@count false
                    tracked.insert(TrackedRepoEntity(
                        repoKey = match.coordinates.key,
                        owner = match.coordinates.owner,
                        repo = match.coordinates.repo,
                        displayName = match.displayName,
                        avatarUrl = "https://github.com/${match.coordinates.owner}.png",
                        packageName = match.app.packageName,
                        installedVersionName = match.app.versionName,
                        installedVersionCode = match.app.versionCode,
                        source = RepoSource.AUTO_SCAN,
                    )) != -1L
                }
            }
            preferences.setLastScanAt(System.currentTimeMillis())
            added
        } finally {
            scanningState.value = false
        }
    }

    private suspend fun refreshInstalled() {
        val apps = discovery.installedApps().associateBy { it.packageName }
        database.withTransaction { tracked.getAll().forEach { updateInstalled(it, it.packageName?.let(apps::get)) } }
    }

    private suspend fun updateInstalled(repo: TrackedRepoEntity, app: InstalledAppInfo?) {
        val current = repo.copy(
            packageName = app?.packageName ?: repo.packageName,
            installedVersionName = app?.versionName,
            installedVersionCode = app?.versionCode,
        )
        if (repo != current) tracked.save(current.copy(checkStatus = reclassify(current)))
    }

    suspend fun add(input: String, app: InstalledAppInfo?, includePrerelease: Boolean): String {
        val parsed = GitHubUrlParser.parse(input) ?: error("请输入有效的 GitHub 仓库链接或 owner/repo")
        if (tracked.get(parsed.key) != null) error("此仓库已在追踪列表中")
        val settings = preferences.values.first()
        val remote = permits.withPermit { requireSuccess(api.getRepository(parsed.owner, parsed.repo, settings.githubToken)) }
        if (remote.isPrivate) error("GitDock 仅支持公开仓库")
        val coordinates = RepoCoordinates(remote.owner.login, remote.name)
        val installed = app ?: discovery.findInstalled(coordinates, settings.enableOnlineCatalogMatch)
        val item = TrackedRepoEntity(
            repoKey = coordinates.key, owner = coordinates.owner, repo = coordinates.repo,
            displayName = installed?.appName ?: remote.name, description = remote.description.orEmpty(),
            avatarUrl = remote.owner.avatarUrl, packageName = installed?.packageName,
            installedVersionName = installed?.versionName, installedVersionCode = installed?.versionCode,
            source = RepoSource.MANUAL, includePrerelease = includePrerelease,
        )
        database.withTransaction {
            if (tracked.insert(item) == -1L) error("此仓库已在追踪列表中")
            installed?.let { ignored.delete(it.packageName) }
        }
        check(coordinates.key)
        return coordinates.key
    }

    suspend fun associate(key: String, app: InstalledAppInfo?) = database.withTransaction {
        val repo = tracked.get(key) ?: return@withTransaction
        val updated = repo.copy(
            packageName = app?.packageName, installedVersionName = app?.versionName,
            installedVersionCode = app?.versionCode, autoLink = false,
        )
        tracked.save(updated.copy(checkStatus = reclassify(updated)))
    }

    suspend fun remove(key: String, ignoreDiscovery: Boolean): RemovedRepo? = database.withTransaction {
        val repo = tracked.get(key) ?: return@withTransaction null
        val ignore = repo.packageName.takeIf { repo.source == RepoSource.AUTO_SCAN && ignoreDiscovery }
        if (ignore != null) ignored.save(IgnoredDiscoveryEntity(ignore, repo.repoKey, repo.displayName))
        cache.delete(key)
        tracked.delete(key)
        RemovedRepo(repo.copy(checkStatus = if (repo.checkStatus == CheckStatus.CHECKING) resolvedStatus(repo) else repo.checkStatus), ignore)
    }

    suspend fun undo(item: RemovedRepo) = database.withTransaction {
        tracked.insert(item.repo)
        item.ignoredPackage?.let { ignored.delete(it) }
        Unit
    }

    suspend fun checkAll() = bulkLock.withLock {
        refreshingState.value = true
        try {
            refreshInstalled()
            coroutineScope { tracked.getAll().map { repo -> async { check(repo.repoKey) } }.awaitAll() }
        } finally {
            refreshingState.value = false
        }
        Unit
    }

    suspend fun check(key: String) {
        val lock = checks.computeIfAbsent(key) { Mutex() }
        if (!lock.tryLock()) return
        try {
            permits.withPermit { checkOne(key) }
        } finally {
            lock.unlock()
        }
    }

    private suspend fun checkOne(key: String) {
        val snapshot = database.withTransaction {
            val repo = tracked.get(key) ?: return@withTransaction null
            tracked.save(repo.copy(checkStatus = CheckStatus.CHECKING, lastError = null))
            repo
        } ?: return
        try {
            val token = preferences.values.first().githubToken
            val result = latest(snapshot, token)
            database.withTransaction {
                val current = tracked.get(key)?.takeIf { it.addedAt == snapshot.addedAt } ?: return@withTransaction
                val updated = when (result) {
                    is GitHubResult.Success -> current.withRelease(result.value, result.etag)
                    is GitHubResult.NotModified -> current.copy(checkStatus = resolvedStatus(current), lastError = null)
                    is GitHubResult.NotFound -> current.withRelease(null, null).copy(checkStatus = CheckStatus.NO_RELEASE)
                    else -> current.copy(checkStatus = CheckStatus.ERROR, lastError = errorMessage(result))
                }
                tracked.save(updated.copy(lastCheckedAt = System.currentTimeMillis()))
            }
        } catch (failure: CancellationException) {
            withContext(NonCancellable) {
                database.withTransaction {
                    val current = tracked.get(key)
                    if (current?.addedAt == snapshot.addedAt && current.checkStatus == CheckStatus.CHECKING) {
                        tracked.save(current.copy(checkStatus = resolvedStatus(current)))
                    }
                }
            }
            throw failure
        }
    }

    private suspend fun latest(repo: TrackedRepoEntity, token: String): GitHubResult<GitHubRelease> {
        if (!repo.includePrerelease) {
            val latest = api.getLatestRelease(repo.owner, repo.repo, repo.releaseEtag, token)
            if (latest !is GitHubResult.NotFound) return latest
        }
        val etag = repo.releaseEtag?.takeIf { repo.includePrerelease && it.startsWith("list:") }?.removePrefix("list:")
        return when (val list = api.getReleases(repo.owner, repo.repo, token = token, etag = etag)) {
            is GitHubResult.Success -> {
                val eligible = list.value.filter { !it.draft && (repo.includePrerelease || !it.prerelease) }
                val release = eligible.maxWithOrNull(compareBy<GitHubRelease> { publishTime(it.publishedAt) }.thenBy { it.id })
                if (release == null) GitHubResult.NotFound(list.rateLimit)
                else GitHubResult.Success(release, list.etag?.takeIf { repo.includePrerelease }?.let { "list:$it" }, list.rateLimit)
            }
            is GitHubResult.NotModified -> list
            is GitHubResult.NotFound -> list
            is GitHubResult.RateLimited -> list
            is GitHubResult.Error -> list
        }
    }

    suspend fun loadHistory(key: String, force: Boolean = false) {
        val repo = tracked.get(key) ?: return
        if (!force && cache.observe(key).first().firstOrNull()?.cachedAt?.let { System.currentTimeMillis() - it < 300_000 } == true) return
        val token = preferences.values.first().githubToken
        val result = permits.withPermit { api.getReleases(repo.owner, repo.repo, token = token) }
        val history = if (result is GitHubResult.NotFound) emptyList() else requireSuccess(result)
        val now = System.currentTimeMillis()
        database.withTransaction {
            if (tracked.get(key)?.addedAt != repo.addedAt) return@withTransaction
            cache.delete(key)
            cache.save(history.filterNot { it.draft }.map { release ->
                ReleaseCacheEntity("$key#${release.id}", key, release.id, release.tagName, release.name, release.body,
                    release.htmlUrl, release.publishedAt, release.prerelease, gitDockJson.encodeToString(release.assets), now)
            })
        }
    }

    suspend fun verifyToken(token: String) {
        val rate = requireSuccess(permits.withPermit { api.getRateLimit(token) }).rate
        tokenRate.value = RateLimit(rate.remaining, rate.reset * 1000L)
    }

    private fun TrackedRepoEntity.withRelease(release: GitHubRelease?, etag: String?): TrackedRepoEntity {
        val item = copy(
            latestTagName = release?.tagName, latestReleaseName = release?.name, latestReleaseBody = release?.body,
            latestReleaseHtmlUrl = release?.htmlUrl, latestPublishedAt = release?.publishedAt,
            latestAssetsJson = gitDockJson.encodeToString(release?.assets.orEmpty()), releaseEtag = etag, lastError = null,
        )
        return item.copy(checkStatus = resolvedStatus(item))
    }

    private fun reclassify(repo: TrackedRepoEntity): CheckStatus = when (repo.checkStatus) {
        CheckStatus.CHECKING, CheckStatus.ERROR -> repo.checkStatus
        else -> resolvedStatus(repo)
    }

    private fun resolvedStatus(repo: TrackedRepoEntity): CheckStatus {
        val tag = repo.latestTagName ?: return if (repo.lastCheckedAt == 0L) CheckStatus.IDLE else CheckStatus.NO_RELEASE
        val local = repo.installedVersionName ?: return CheckStatus.TRACK_ONLY
        val order = VersionComparator.compare(tag, local) ?: return CheckStatus.TRACK_ONLY
        return if (order > 0) CheckStatus.UPDATE_AVAILABLE else CheckStatus.UP_TO_DATE
    }

    private fun publishTime(value: String?): Instant = value?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.MIN

    private fun <T> requireSuccess(result: GitHubResult<T>): T =
        if (result is GitHubResult.Success) result.value else error(errorMessage(result))

    private fun errorMessage(result: GitHubResult<*>): String = when (result) {
        is GitHubResult.Error -> result.message
        is GitHubResult.RateLimited -> result.resetAt?.let { "GitHub 请求额度已用完，预计 ${FormatUtils.date(it)} 恢复" }
            ?: "GitHub 暂时限制了请求，请稍后再试"
        is GitHubResult.NotFound -> "未找到公开仓库或发布版本"
        else -> "GitHub 未返回可用数据"
    }
}

fun decodeAssets(json: String): List<ReleaseAsset> = runCatching { gitDockJson.decodeFromString<List<ReleaseAsset>>(json) }.getOrDefault(emptyList())
