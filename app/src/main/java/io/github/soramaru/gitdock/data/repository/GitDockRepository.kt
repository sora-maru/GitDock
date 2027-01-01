package io.github.soramaru.gitdock.data.repository

import androidx.room.withTransaction
import io.github.soramaru.gitdock.BuildConfig
import io.github.soramaru.gitdock.data.discovery.AppDiscoveryEngine
import io.github.soramaru.gitdock.data.discovery.DeepDiscoveryResolver
import io.github.soramaru.gitdock.data.discovery.DeepResult
import io.github.soramaru.gitdock.data.discovery.DiscoveryMatch
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.discovery.OnlineMatchJob
import io.github.soramaru.gitdock.data.discovery.verifiedFor
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.DiscoveryCandidateEntity
import io.github.soramaru.gitdock.data.local.GitDockDatabase
import io.github.soramaru.gitdock.data.local.IgnoredDiscoveryEntity
import io.github.soramaru.gitdock.data.local.IgnoredCandidateEntity
import io.github.soramaru.gitdock.data.local.ReleaseCacheEntity
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.GitHubRelease
import io.github.soramaru.gitdock.data.remote.GitHubRepository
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

data class RemovedRepo(val repo: TrackedRepoEntity, val ignoredPackage: String?)

val gitDockRepo = RepoCoordinates("sora-maru", "GitDock")
data class SelfUpdate(val tag: String, val available: Boolean)

internal fun TrackedRepoEntity.ignoreTarget(ignore: Boolean): String? =
    if (ignore && source == RepoSource.AUTO_SCAN) discoveredPackageName ?: packageName else null

internal suspend fun GitHubApiClient.checkBatch(
    keys: List<String>, permits: Semaphore, check: suspend (String) -> Unit,
): GitHubResult.RateLimited? = coroutineScope {
    if (keys.isEmpty()) return@coroutineScope null
    val event = limitEvent
    activeLimit()?.let { return@coroutineScope it }
    keys.map { key ->
        async {
            permits.withPermit {
                if (canContinueBatch(event)) check(key)
            }
        }
    }.awaitAll()
    activeLimit()
}

internal suspend fun GitHubApiClient.latest(repo: TrackedRepoEntity, token: String): GitHubResult<GitHubRelease> {
    if (!repo.includePrerelease) {
        val latest = getLatestRelease(repo.owner, repo.repo, repo.releaseEtag, token)
        if (latest !is GitHubResult.NotFound) return latest
    }
    val etag = repo.releaseEtag?.takeIf { repo.includePrerelease && it.startsWith("list:") }?.removePrefix("list:")
    val perPage = if (repo.includePrerelease) 15 else 1
    return when (val list = getReleases(repo.owner, repo.repo, perPage, token, etag)) {
        is GitHubResult.Success -> {
            if (list.value.isEmpty()) return GitHubResult.NotFound(list.rateLimit)
            val release = list.value.filter { !it.draft && (repo.includePrerelease || !it.prerelease) }
                .maxWithOrNull(compareBy<GitHubRelease> { release ->
                    runCatching { Instant.parse(release.publishedAt) }.getOrDefault(Instant.MIN)
                }.thenBy { it.id })
                ?: return GitHubResult.Error("没有符合追踪条件的正式版本，请检查预发布设置")
            val listEtag = list.etag?.takeIf { repo.includePrerelease }?.let { "list:$it" }
            GitHubResult.Success(release, listEtag, list.rateLimit)
        }
        is GitHubResult.NotModified -> list
        is GitHubResult.NotFound -> GitHubResult.Error("仓库不存在或无法访问，请检查地址和访问权限")
        is GitHubResult.RateLimited -> list
        is GitHubResult.Error -> list
    }
}

internal fun resolvedStatus(repo: TrackedRepoEntity): CheckStatus {
    val tag = repo.latestTagName ?: return if (repo.lastCheckedAt == 0L) CheckStatus.IDLE else CheckStatus.NO_RELEASE
    val local = repo.installedVersionName ?: return CheckStatus.TRACK_ONLY
    val order = VersionComparator.compare(tag, local) ?: return CheckStatus.TRACK_ONLY
    return if (order > 0) CheckStatus.UPDATE_AVAILABLE else CheckStatus.UP_TO_DATE
}

internal fun TrackedRepoEntity.withInstalledVersion(app: InstalledAppInfo?): TrackedRepoEntity {
    val updated = copy(
        packageName = app?.packageName ?: packageName,
        installedVersionName = app?.versionName,
        installedVersionCode = app?.versionCode,
    )
    if (checkStatus == CheckStatus.CHECKING || (checkStatus == CheckStatus.ERROR && updated == this)) return updated
    val resolved = resolvedStatus(updated)
    if (checkStatus == CheckStatus.ERROR && resolved !in setOf(CheckStatus.UPDATE_AVAILABLE, CheckStatus.UP_TO_DATE)) return updated
    return updated.copy(checkStatus = resolved, lastError = null)
}

internal fun requireFreeTarget(occupied: Boolean) {
    if (occupied) error("该 GitHub 仓库已在追踪列表中")
}

internal fun canonicalTarget(parsed: RepoCoordinates, remote: GitHubRepository?): RepoCoordinates =
    remote?.let { RepoCoordinates(it.owner.login, it.name) } ?: parsed

internal fun TrackedRepoEntity.edited(
    parsed: RepoCoordinates, name: String, prerelease: Boolean, remote: GitHubRepository? = null,
): TrackedRepoEntity {
    val coords = canonicalTarget(parsed, remote)
    val trimmedName = name.trim()
    val nameChanged = trimmedName != displayName.trim()
    val custom = if (nameChanged) trimmedName.isNotEmpty() else customDisplayName
    val display = when {
        nameChanged -> trimmedName.ifEmpty { coords.repo }
        coords.key != repoKey && !custom -> coords.repo
        else -> displayName
    }
    if (coords.key == repoKey) return copy(
        owner = coords.owner, repo = coords.repo, isPrivate = remote?.isPrivate ?: isPrivate,
        displayName = display, customDisplayName = custom, includePrerelease = prerelease,
        releaseEtag = releaseEtag.takeIf { prerelease == includePrerelease },
    )
    requireNotNull(remote)
    return TrackedRepoEntity(
        repoKey = coords.key, owner = coords.owner, repo = coords.repo, displayName = display,
        customDisplayName = custom, includePrerelease = prerelease, isPrivate = remote.isPrivate,
        description = remote.description.orEmpty(), avatarUrl = remote.owner.avatarUrl,
        packageName = packageName, installedVersionName = installedVersionName, installedVersionCode = installedVersionCode,
        discoveredPackageName = discoveredPackageName, source = source, autoLink = autoLink, addedAt = addedAt,
    )
}

internal fun DeepResult.failureMessage(): String? {
    val hint = extractedHint ?: return null
    if (!verificationFailed) return null
    return "在 APK 中发现 ${hint.owner}/${hint.repo}，但连接 GitHub API 失败/受限，请检查网络或配置 Token 后重试，也可直接手动绑定"
}

internal fun DeepResult.preservePendingCandidates(manual: Boolean) =
    !manual && candidates.isEmpty() && skippedWeakLinks

internal class OnlineMatchRound(
    private val find: suspend (String) -> TrackedRepoEntity?,
    private val rollback: suspend (String) -> Unit,
) {
    private val seenOnlineRepos = ConcurrentHashMap<String, String>()
    private val addedOnlineByRepo = mutableMapOf<String, TrackedRepoEntity>()

    suspend fun record(match: DiscoveryMatch, save: suspend () -> List<String>): List<String> {
        val key = match.coordinates.key
        val name = match.app.packageName
        val first = seenOnlineRepos.putIfAbsent(key, name)
        if (first == null) {
            val added = save()
            if (key in added) addedOnlineByRepo[key] = requireNotNull(find(key))
            return added
        }
        if (first == name) return emptyList()
        val original = addedOnlineByRepo.remove(key) ?: return emptyList()
        val current = find(key) ?: return emptyList()
        if (current.source == RepoSource.AUTO_SCAN && current.addedAt == original.addedAt &&
            current.packageName == first && current.discoveredPackageName == first && current.autoLink &&
            current.owner == original.owner && current.repo == original.repo &&
            current.displayName == original.displayName && !current.customDisplayName &&
            current.includePrerelease == original.includePrerelease && current.isPrivate == original.isPrivate) {
            rollback(key)
        }
        return emptyList()
    }
}

internal suspend fun matchOnlineRemainder(
    results: List<DeepResult>, excluded: Set<String>,
    lookup: suspend (InstalledAppInfo) -> DiscoveryMatch?,
    save: suspend (DiscoveryMatch) -> Unit,
) = coroutineScope {
    for (result in results) {
        if (result.candidates.isNotEmpty() || result.app.packageName in excluded) continue
        launch {
            val match = lookup(result.app) ?: return@launch
            save(match)
        }
    }
}

class GitDockRepository(
    private val database: GitDockDatabase,
    private val api: GitHubApiClient,
    private val discovery: AppDiscoveryEngine,
    private val preferences: UserPreferencesRepository,
    private val scope: CoroutineScope,
) {
    private val onlineJob = OnlineMatchJob(scope)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val tracked = database.trackedRepos()
    private val ignored = database.ignoredDiscoveries()
    private val cache = database.releaseCache()
    private val pending = database.discoveryCandidates()
    private val scanCache = database.apkScanCache()
    private val ignoredCandidates = database.ignoredCandidates()
    val ignoredCandidateCount = ignoredCandidates.observeCount()
    private val deep = DeepDiscoveryResolver(api, scanCache)
    val discoveryCandidates = pending.observeAll()
    private val permits = Semaphore(4)
    private val scanLock = Mutex()
    private val deepScanLock = Mutex()
    private val bulkLock = Mutex()
    private val checks = ConcurrentHashMap<String, Mutex>()
    private val scanningState = MutableStateFlow(false)
    private val deepScanState = MutableStateFlow<String?>(null)
    val deepScanStatus = deepScanState.asStateFlow()
    private val refreshingState = MutableStateFlow(false)
    val scanning = scanningState.asStateFlow()
    val refreshing = refreshingState.asStateFlow()
    val repos = tracked.observeAll()
    val ignoredItems = ignored.observeAll()
    val rateLimit = api.rateLimit

    fun observe(key: String) = tracked.observe(key)
    fun releases(key: String) = cache.observe(key)
    suspend fun installedApps() = discovery.installedApps()
    suspend fun restoreIgnored(packageName: String) = ignored.delete(packageName)
    suspend fun clearIgnored() = database.withTransaction {
        ignored.clear()
        ignoredCandidates.clear()
        scanCache.invalidateVerification()
    }

    private suspend fun ignoredPairs() = ignoredCandidates.getAll().mapTo(mutableSetOf()) { it.packageName to it.repoKey }

    suspend fun start(onFailure: suspend (String) -> Unit) {
        tracked.clearInterruptedChecks()
        val settings = preferences.values.first()
        try {
            if (settings.autoScanOnLaunch) scan(settings.autoCheckOnLaunch) else refreshInstalledVersions()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            onFailure("读取本机应用失败，可稍后重新扫描")
        }
        if (settings.autoCheckOnLaunch) checkAll(refreshLocal = false)
    }

    suspend fun scan(checkOnlineResults: Boolean = true): Int = scanLock.withLock {
        scanningState.value = true
        try {
            onlineJob.cancel()
            val result = discovery.discoverLocal(ignored.getAll().map { it.packageName }.toSet())
            val versions = result.installed.associateBy { it.packageName }.toMutableMap()
            discovery.lookupInstalled(BuildConfig.APPLICATION_ID)?.let { versions[it.packageName] = it }
            val added = saveMatches(result.matches, versions)
            preferences.setLastScanAt(System.currentTimeMillis())
            val settings = preferences.values.first()
            val bound = tracked.getAll().mapNotNullTo(mutableSetOf()) { it.packageName }
            val epoch = onlineJob.credentialEpoch
            val unmatched = result.unmatched.filterNot { it.packageName in bound }
            val waiting = pending.packages()
            val installed = result.installed.mapTo(mutableSetOf()) { it.packageName }
            val unchanged = mutableSetOf<String>()
            for (name in waiting) {
                if (name !in installed) pending.deletePackage(name)
                else if (settings.enableApkDeepScan && scanCache.get(name)?.verifiedFor(versions.getValue(name)) == true) {
                    unchanged.add(name)
                }
            }
            val remaining = unmatched.filterNot { it.packageName in unchanged }
            if (remaining.isNotEmpty() && settings.discoveryEnabled()) {
                onlineJob.start {
                    deepScanLock.withLock {
                        try {
                            discoverRemaining(remaining, settings, epoch, checkOnlineResults)
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (_: Exception) {
                            messages.emit("后台匹配未完成，已保留此前的扫描结果")
                        } finally {
                            deepScanState.value = null
                        }
                    }
                }
            }
            added.size
        } finally {
            scanningState.value = false
        }
    }

    private suspend fun discoverRemaining(
        apps: List<InstalledAppInfo>, settings: UserPreferences, epoch: Long, checkOnlineResults: Boolean,
    ) {
        deepScanState.value = if (settings.enableApkDeepScan) "正在扫描本机 APK 线索…" else "正在收集深度发现候选…"
        var added = 0
        val results = deep.resolve(apps, settings, ignored = ignoredPairs(),
            onVerifying = { deepScanState.value = "正在核验深度发现候选…" },
            onResults = { batch -> added += saveDeepResults(batch, epoch).size },
        )
        if (added > 0) messages.emit("深度扫描已自动加入 $added 个仓库")
        if (results.any { it.incomplete }) api.activeLimit()?.let { messages.emit(errorMessage(it)) }
        if (!settings.enableOnlineCatalogMatch) return

        val excluded = pending.packages().toMutableSet()
        tracked.getAll().mapNotNullTo(excluded) { it.packageName }
        val round = OnlineMatchRound(tracked::get) { key ->
            cache.delete(key)
            tracked.delete(key)
        }
        matchOnlineRemainder(results, excluded, lookup = { app ->
            deepScanState.value = "正在匹配在线开源索引…"
            discovery.discoverOnline(app)
        }) { match ->
            val keys = database.withTransaction {
                requireEpoch(epoch)
                if (pending.count(match.app.packageName) > 0) return@withTransaction emptyList<String>()
                round.record(match) { saveMatches(listOf(match), epoch = epoch) }
            }
            if (checkOnlineResults && keys.isNotEmpty() && api.activeLimit() == null) checkBatch(keys)
        }
    }

    suspend fun setOnlineCatalog(enabled: Boolean) {
        if (!enabled) onlineJob.setEnabled(false)
        try {
            preferences.setOnlineCatalog(enabled)
        } finally {
            syncOnlineCatalogPreference()
        }
    }

    private fun UserPreferences.discoveryEnabled() = enableOnlineCatalogMatch || enableApkDeepScan ||
        (enableUserRepoMatch && githubToken.isNotBlank())

    suspend fun syncOnlineCatalogPreference() {
        onlineJob.cancel()
        onlineJob.setEnabled(preferences.values.first().discoveryEnabled())
    }

    private fun requireEpoch(epoch: Long) {
        if (epoch != onlineJob.credentialEpoch) throw CancellationException("GitHub 凭据已切换")
    }

    private suspend fun saveDeepResults(results: List<DeepResult>, epoch: Long, manual: Boolean = false): List<String> {
        if (results.isEmpty()) return emptyList()
        return database.withTransaction {
            requireEpoch(epoch)
            val skipped = ignoredPairs()
            val filtered = results.map { result ->
                result.copy(candidates = result.candidates.filterNot { (it.packageName to it.repoKey) in skipped })
            }
            val occurrences = filtered.flatMap { it.candidates }.groupingBy { it.repoKey }.eachCount()
            val excluded = ignored.getAll().mapTo(mutableSetOf()) { it.packageName }
            val bound = tracked.getAll().mapNotNullTo(mutableSetOf()) { it.packageName }
            val matches = mutableListOf<DiscoveryMatch>()
            for (result in filtered) {
                val app = result.app
                val name = app.packageName
                if (name in bound || (!manual && name in excluded)) continue
                scanCache.setVerification(name, app.lastUpdateTime, if (result.incomplete) 0L else app.lastUpdateTime)
                if (result.incomplete && result.candidates.isEmpty()) continue
                if (manual && result.candidates.isNotEmpty()) ignored.delete(name)
                if (!result.incomplete) {
                    if (result.preservePendingCandidates(manual)) pending.deleteOtherVersions(name, app.lastUpdateTime)
                    else pending.deletePackage(name)
                }
                val candidate = result.candidates.singleOrNull()
                if (candidate != null && result.automatic && occurrences[candidate.repoKey] == 1) {
                    matches.add(DiscoveryMatch(app, RepoCoordinates(candidate.owner, candidate.repo), app.appName,
                        isPrivate = candidate.isPrivate, release = result.automaticProbe?.release, etag = result.automaticProbe?.etag))
                } else if (result.candidates.isNotEmpty()) pending.save(result.candidates)
            }
            saveMatches(matches, epoch = epoch)
        }
    }

    suspend fun deepScan(app: InstalledAppInfo): String = onlineJob.manual { epoch ->
        val settings = preferences.values.first()
        scanCache.setVerification(app.packageName, app.lastUpdateTime, 0L)
        val local = discovery.matchLocal(app)
        val result = if (local == null) {
            deep.resolve(listOf(app), settings, force = true, ignored = ignoredPairs()).single()
        } else null
        if (result != null) saveDeepResults(listOf(result), epoch, manual = true)
        val direct = local ?: if (settings.enableOnlineCatalogMatch && result?.candidates.isNullOrEmpty() &&
            pending.count(app.packageName) == 0) {
            discovery.discoverOnline(app, retryMiss = true)
        } else null
        if (direct != null) {
            val keys = database.withTransaction {
                requireEpoch(epoch)
                ignored.delete(app.packageName)
                saveMatches(listOf(direct), epoch = epoch)
            }
            if (keys.isNotEmpty()) scope.launch { checkBatch(keys) }
        }
        if (tracked.getAll().any { it.packageName == app.packageName }) return@manual "已自动加入"
        val count = pending.count(app.packageName)
        when {
            count > 0 -> "发现 $count 个候选"
            direct != null || !result?.candidates.isNullOrEmpty() -> "对应仓库已在追踪列表中，请在详情页关联应用"
            result?.incomplete == true -> result.failureMessage() ?: api.activeLimit()?.let(::errorMessage)
                ?: "深度扫描未完成，请检查 APK 读取权限或网络后重试"
            else -> "未在 APK 或在线索引中找到对应 GitHub 仓库"
        }
    }

    suspend fun confirmCandidate(item: DiscoveryCandidateEntity) = onlineJob.manual { epoch ->
        val app = discovery.lookupInstalled(item.packageName) ?: error("应用已卸载，请重新扫描")
        if (app.lastUpdateTime != item.apkLastModified) error("应用已更新，请重新扫描")
        database.withTransaction {
            requireEpoch(epoch)
            if (pending.get(item.packageName, item.repoKey) != item) error("候选已失效，请重新扫描")
            val match = DiscoveryMatch(app, RepoCoordinates(item.owner, item.repo), item.appName, item.isPrivate, item.includePrerelease)
            if (saveMatches(listOf(match), epoch = epoch).isEmpty()) error("该应用或仓库已被追踪，请刷新后重试")
        }
        check(item.repoKey)
    }

    suspend fun ignoreCandidate(item: DiscoveryCandidateEntity) = database.withTransaction {
        if (pending.get(item.packageName, item.repoKey) == null) return@withTransaction
        pending.delete(item.packageName, item.repoKey)
        ignoredCandidates.save(IgnoredCandidateEntity(item.packageName, item.repoKey))
    }

    private suspend fun saveMatches(
        matches: List<DiscoveryMatch>,
        installed: Map<String, InstalledAppInfo>? = null,
        epoch: Long = onlineJob.credentialEpoch,
    ): List<String> = database.withTransaction {
        requireEpoch(epoch)
        val skipped = ignoredPairs()
        val excluded = ignored.getAll().mapTo(mutableSetOf()) { it.packageName }
        val existing = tracked.getAll().associateBy { it.repoKey }
        existing.values.mapNotNullTo(excluded) { it.packageName }
        val candidates = matches.filterNot {
            it.app.packageName in excluded || (it.app.packageName to it.coordinates.key) in skipped
        }.groupBy { it.coordinates.key }
        existing.values.forEach { repo ->
            if (repo.packageName != null && installed != null) {
                updateInstalled(repo, installed[repo.packageName])
            } else if (repo.packageName == null && repo.autoLink) {
                candidates[repo.repoKey]?.singleOrNull()?.let { match ->
                    val linked = repo.withInstalledVersion(match.app).copy(isPrivate = repo.isPrivate || match.isPrivate)
                    tracked.save(linked)
                }
            }
        }
        val added = candidates.filterKeys { it !in existing }.values.mapNotNull { choices ->
            val match = choices.singleOrNull() ?: return@mapNotNull null
            val entity = TrackedRepoEntity(
                repoKey = match.coordinates.key,
                owner = match.coordinates.owner,
                repo = match.coordinates.repo,
                displayName = match.displayName,
                avatarUrl = "https://github.com/${match.coordinates.owner}.png",
                packageName = match.app.packageName,
                discoveredPackageName = match.app.packageName,
                installedVersionName = match.app.versionName,
                installedVersionCode = match.app.versionCode,
                source = RepoSource.AUTO_SCAN,
                isPrivate = match.isPrivate, includePrerelease = match.includePrerelease,
            )
            val ready = match.release?.let { entity.withRelease(it, match.etag).copy(lastCheckedAt = System.currentTimeMillis()) } ?: entity
            entity.repoKey.takeIf { tracked.insert(ready) != -1L }
        }
        pending.prune()
        requireEpoch(epoch)
        added
    }

    suspend fun refreshInstalledVersions() = scanLock.withLock {
        val names = tracked.getAll().mapNotNullTo(mutableSetOf()) { it.packageName }
        if (names.isEmpty()) return@withLock
        val versions = discovery.versions(names)
        database.withTransaction {
            tracked.getAll().forEach { repo ->
                val name = repo.packageName ?: return@forEach
                if (name in names) updateInstalled(repo, versions[name])
            }
        }
    }

    private suspend fun updateInstalled(repo: TrackedRepoEntity, app: InstalledAppInfo?) {
        val updated = repo.withInstalledVersion(app)
        if (repo != updated) tracked.save(updated)
    }

    suspend fun checkSelfUpdate(): SelfUpdate? {
        val token = preferences.values.first().githubToken
        val result = permits.withPermit { api.getLatestRelease(gitDockRepo.owner, gitDockRepo.repo, token = token) }
        if (result is GitHubResult.NotFound) return null
        val tag = requireSuccess(result).tagName
        val order = VersionComparator.compare(tag, BuildConfig.VERSION_NAME) ?: error("无法比较 GitDock 版本：$tag")
        return SelfUpdate(tag, order > 0)
    }

    suspend fun trackSelf(): String {
        val app = checkNotNull(discovery.lookupInstalled(BuildConfig.APPLICATION_ID))
        val key = gitDockRepo.key
        database.withTransaction {
            val repo = tracked.get(key) ?: TrackedRepoEntity(key, gitDockRepo.owner, gitDockRepo.repo, app.appName,
                avatarUrl = "https://github.com/${gitDockRepo.owner}.png", source = RepoSource.MANUAL)
            tracked.save(repo.withInstalledVersion(app))
            ignored.delete(app.packageName)
        }
        check(key)
        return key
    }

    suspend fun add(input: String, app: InstalledAppInfo?, includePrerelease: Boolean): String {
        val parsed = GitHubUrlParser.parse(input) ?: error("请输入有效的 GitHub 仓库链接或 owner/repo")
        if (tracked.get(parsed.key) != null) error("此仓库已在追踪列表中")
        val settings = preferences.values.first()
        val remote = permits.withPermit { requireSuccess(api.getRepository(parsed.owner, parsed.repo, settings.githubToken)) }
        val coordinates = RepoCoordinates(remote.owner.login, remote.name)
        val installed = app ?: discovery.findInstalled(coordinates, settings.enableOnlineCatalogMatch)
        val item = TrackedRepoEntity(
            repoKey = coordinates.key, owner = coordinates.owner, repo = coordinates.repo,
            displayName = installed?.appName ?: remote.name, description = remote.description.orEmpty(),
            avatarUrl = remote.owner.avatarUrl, packageName = installed?.packageName,
            installedVersionName = installed?.versionName, installedVersionCode = installed?.versionCode,
            source = RepoSource.MANUAL, includePrerelease = includePrerelease,
            isPrivate = remote.isPrivate,
        )
        database.withTransaction {
            if (tracked.insert(item) == -1L) error("此仓库已在追踪列表中")
            installed?.let { ignored.delete(it.packageName) }
            pending.prune()
        }
        check(coordinates.key)
        return coordinates.key
    }

    suspend fun editRepository(
        currentRepoKey: String, newDisplayName: String, newRepoInput: String, includePrerelease: Boolean,
    ): Result<String> = try {
        val parsed = GitHubUrlParser.parse(newRepoInput) ?: error("请输入有效的 GitHub 仓库链接或 owner/repo")
        val remote = if (parsed.key != currentRepoKey) {
            requireFreeTarget(tracked.get(parsed.key) != null)
            val token = preferences.values.first().githubToken
            permits.withPermit { requireSuccess(api.getRepository(parsed.owner, parsed.repo, token)) }
        } else null
        val coords = canonicalTarget(parsed, remote)
        val changed = coords.key != currentRepoKey
        val recheck = database.withTransaction {
            val current = tracked.get(currentRepoKey) ?: error("原仓库已不在追踪列表中")
            val updated = current.edited(parsed, newDisplayName, includePrerelease, remote)
            if (changed) {
                requireFreeTarget(tracked.get(coords.key) != null)
                requireFreeTarget(tracked.insert(updated) == -1L)
                cache.delete(currentRepoKey)
                tracked.delete(currentRepoKey)
                pending.deleteRepo(currentRepoKey)
                pending.prune()
            } else tracked.save(updated)
            changed || current.includePrerelease != includePrerelease
        }
        if (recheck) scope.launch {
            permits.withPermit { checks.computeIfAbsent(coords.key) { Mutex() }.withLock { checkOne(coords.key) } }
        }
        Result.success(coords.key)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    suspend fun associate(key: String, app: InstalledAppInfo?) = database.withTransaction {
        val repo = tracked.get(key) ?: return@withTransaction
        val updated = repo.copy(
            packageName = app?.packageName, installedVersionName = app?.versionName,
            installedVersionCode = app?.versionCode, autoLink = false,
        )
        tracked.save(updated.copy(checkStatus = reclassify(updated)))
        pending.prune()
    }

    suspend fun remove(key: String, ignoreDiscovery: Boolean): RemovedRepo? = database.withTransaction {
        val repo = tracked.get(key) ?: return@withTransaction null
        val ignore = repo.ignoreTarget(ignoreDiscovery)
        if (ignore != null) ignored.save(IgnoredDiscoveryEntity(ignore, repo.repoKey, repo.displayName))
        cache.delete(key)
        tracked.delete(key)
        RemovedRepo(repo.copy(checkStatus = if (repo.checkStatus == CheckStatus.CHECKING) resolvedStatus(repo) else repo.checkStatus), ignore)
    }

    suspend fun undo(item: RemovedRepo) = database.withTransaction {
        tracked.insert(item.repo)
        pending.prune()
        item.ignoredPackage?.let { ignored.delete(it) }
        Unit
    }

    suspend fun refreshAll(): List<TrackedRepoEntity> {
        checkAll()
        return tracked.getAll()
    }

    suspend fun checkAll(refreshLocal: Boolean = true) = bulkLock.withLock {
        refreshingState.value = true
        try {
            if (refreshLocal) refreshInstalledVersions()
            checkBatch(tracked.getAll().map { it.repoKey })
        } finally {
            refreshingState.value = false
        }
        Unit
    }

    private suspend fun checkBatch(keys: List<String>) {
        api.checkBatch(keys, permits, ::checkIfIdle)?.let { messages.emit(errorMessage(it)) }
    }

    suspend fun check(key: String) = permits.withPermit { checkIfIdle(key) }

    private suspend fun checkIfIdle(key: String) {
        val lock = checks.computeIfAbsent(key) { Mutex() }
        if (!lock.tryLock()) return
        try {
            checkOne(key)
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
            val result = api.latest(snapshot, token)
            database.withTransaction {
                val current = tracked.get(key)?.takeIf {
                    it.addedAt == snapshot.addedAt && it.includePrerelease == snapshot.includePrerelease
                } ?: return@withTransaction
                val updated = when (result) {
                    is GitHubResult.Success -> current.withRelease(result.value, result.etag)
                    is GitHubResult.NotModified -> current.copy(checkStatus = resolvedStatus(current), lastError = null)
                    is GitHubResult.NotFound -> current.withRelease(null, null).copy(checkStatus = CheckStatus.NO_RELEASE)
                    else -> current.checkFailed(errorMessage(result))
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

    suspend fun loadHistory(key: String, force: Boolean = false) {
        val repo = tracked.get(key) ?: return
        if (!force && cache.observe(key).first().firstOrNull()?.cachedAt?.let { System.currentTimeMillis() - it < 300_000 } == true) return
        val token = preferences.values.first().githubToken
        val result = permits.withPermit { api.getReleases(repo.owner, repo.repo, token = token) }
        val history = requireSuccess(result)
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

    suspend fun saveToken(token: String) = scanLock.withLock {
        val verified = if (token.isBlank()) null else {
            val rate = requireSuccess(permits.withPermit { api.getRateLimit(token) }).rate
            RateLimit(rate.remaining, rate.reset * 1000L)
        }
        withContext(NonCancellable) {
            onlineJob.rotateCredentials {
                database.withTransaction {
                    pending.deletePrivate()
                    scanCache.invalidateVerification()
                }
                preferences.setToken(token)
                api.resetRateLimit(verified)
                syncOnlineCatalogPreference()
            }
        }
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

    private fun <T> requireSuccess(result: GitHubResult<T>): T =
        if (result is GitHubResult.Success) result.value else error(errorMessage(result))

    private fun errorMessage(result: GitHubResult<*>): String = when (result) {
        is GitHubResult.Error -> result.message
        is GitHubResult.RateLimited -> "GitHub 请求已受限，请在设置中配置 GitHub Token" +
            (result.resetAt?.let { "，或在 ${FormatUtils.date(it)} 后重试" } ?: "，或稍后重试")
        is GitHubResult.NotFound -> "仓库不存在或无法访问，请检查地址和访问权限"
        else -> "GitHub 未返回可用数据"
    }
}

internal fun TrackedRepoEntity.checkFailed(message: String) = copy(checkStatus = CheckStatus.ERROR, lastError = message)

fun decodeAssets(json: String): List<ReleaseAsset> = runCatching { gitDockJson.decodeFromString<List<ReleaseAsset>>(json) }.getOrDefault(emptyList())
