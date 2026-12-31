package io.github.soramaru.gitdock.data.backup

import android.content.ContentResolver
import android.net.Uri
import androidx.room.withTransaction
import io.github.soramaru.gitdock.data.discovery.androidPackagePattern
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.GitDockDatabase
import io.github.soramaru.gitdock.data.local.IgnoredDiscoveryEntity
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.preferences.ThemeMode
import io.github.soramaru.gitdock.data.preferences.InstallMode
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.repository.resolvedStatus
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okio.buffer
import okio.source

@Serializable
data class GitDockBackup(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val repos: List<BackupRepo>,
    val ignored: List<BackupIgnored> = emptyList(),
    val preferences: BackupPreferences? = null,
)

@Serializable
data class BackupRepo(
    val owner: String,
    val repo: String,
    val displayName: String,
    val packageName: String? = null,
    val discoveredPackageName: String? = null,
    val source: RepoSource = RepoSource.MANUAL,
    val includePrerelease: Boolean = false,
    val autoLink: Boolean = true,
    val customDisplayName: Boolean = false,
    val isPrivate: Boolean = false,
)

internal fun TrackedRepoEntity.mergeIdentity(imported: BackupRepo): TrackedRepoEntity = copy(
    displayName = if (customDisplayName && !imported.customDisplayName) displayName else imported.displayName,
    customDisplayName = customDisplayName || imported.customDisplayName,
    isPrivate = isPrivate || imported.isPrivate,
)

@Serializable
data class BackupIgnored(val packageName: String, val repoKey: String, val appName: String, val ignoredAt: Long)

@Serializable
data class BackupPreferences(
    val downloadSourceId: String = "direct",
    val customMirrorPrefix: String = "",
    val autoMirrorFallback: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val autoScanOnLaunch: Boolean = true,
    val autoCheckOnLaunch: Boolean = true,
    val enableOnlineCatalogMatch: Boolean = true,
    val backgroundCheckIntervalHours: Int = 0,
    val backgroundCheckWifiOnly: Boolean = true,
    val installMode: InstallMode = InstallMode.SYSTEM,
    val enableApkDeepScan: Boolean = true,
    val enableUserRepoMatch: Boolean = true,
) {
    internal fun toSettings(): UserPreferences = UserPreferences(
        downloadSourceId = downloadSourceId, customMirrorPrefix = customMirrorPrefix, autoMirrorFallback = autoMirrorFallback,
        themeMode = themeMode, dynamicColor = dynamicColor, autoScanOnLaunch = autoScanOnLaunch,
        autoCheckOnLaunch = autoCheckOnLaunch, enableOnlineCatalogMatch = enableOnlineCatalogMatch,
        backgroundCheckIntervalHours = backgroundCheckIntervalHours, backgroundCheckWifiOnly = backgroundCheckWifiOnly,
        installMode = installMode,
        enableApkDeepScan = enableApkDeepScan, enableUserRepoMatch = enableUserRepoMatch,
    )

    companion object {
        internal fun from(settings: UserPreferences) = BackupPreferences(
            settings.downloadSourceId, settings.customMirrorPrefix, settings.autoMirrorFallback, settings.themeMode,
            settings.dynamicColor, settings.autoScanOnLaunch, settings.autoCheckOnLaunch, settings.enableOnlineCatalogMatch,
            settings.backgroundCheckIntervalHours, settings.backgroundCheckWifiOnly, settings.installMode,
            settings.enableApkDeepScan, settings.enableUserRepoMatch,
        )
    }
}

data class ParsedImport(val backup: GitDockBackup, val skippedNonGitHub: Int, val isNative: Boolean)

data class ImportSummary(
    val addedRepos: Int,
    val updatedRepos: Int,
    val skippedNonGitHub: Int,
    val restoredIgnored: Int,
    val preferencesApplied: Boolean,
    val preferencesError: String? = null,
)

internal suspend fun ImportSummary.restorePreferences(
    preferences: BackupPreferences?, restore: suspend (UserPreferences) -> Unit,
): ImportSummary {
    if (preferences == null) return this
    return try {
        restore(preferences.toSettings())
        copy(preferencesApplied = true)
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        copy(preferencesApplied = false, preferencesError = "部分偏好设置未恢复")
    }
}

private val backupJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

internal fun encodeBackup(backup: GitDockBackup): String = backupJson.encodeToString(backup)

fun parseImportJson(raw: String): ParsedImport = try {
    val root = backupJson.parseToJsonElement(raw) as? JsonObject ?: error("备份文件必须是 JSON 对象")
    if ("schemaVersion" in root) {
        val version = (root["schemaVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull
        check(version == "1") { "不支持此 GitDock 备份版本" }
        val backup = backupJson.decodeFromString<GitDockBackup>(raw)
        check(backup.repos.all { row ->
            GitHubUrlParser.parse("${row.owner}/${row.repo}")?.let { it.owner == row.owner && it.repo == row.repo } == true
        } &&
            backup.ignored.all { it.packageName.isNotBlank() && GitHubUrlParser.parse(it.repoKey) != null }) {
            "备份中包含无效的仓库或忽略记录"
        }
        backup.preferences?.let { settings ->
            check(settings.backgroundCheckIntervalHours in setOf(0, 12, 24)) { "备份中的后台检查周期无效" }
            check(MirrorPresets.all.any { it.id == settings.downloadSourceId }) { "备份中的下载源无效" }
            if (settings.customMirrorPrefix.isNotBlank() || settings.downloadSourceId == "custom") {
                MirrorUrlBuilder.build(MirrorUrlBuilder.example, "custom", settings.customMirrorPrefix)
            }
        }
        ParsedImport(backup, 0, isNative = true)
    } else {
        val apps = root["apps"] as? JsonArray ?: error("请选择 GitDock 备份或 Obtainium 导出文件")
        val repos = apps.mapNotNull { entry ->
            val app = entry as? JsonObject ?: return@mapNotNull null
            val url = app.string("url")?.trim()?.takeIf {
                it.startsWith("https://github.com/", true) || it.startsWith("http://github.com/", true) || it.startsWith("github.com/", true)
            } ?: return@mapNotNull null
            val coordinates = GitHubUrlParser.parse(url) ?: return@mapNotNull null
            BackupRepo(coordinates.owner, coordinates.repo, app.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: coordinates.repo,
                packageName = app.string("id")?.takeIf(androidPackagePattern::matches))
        }
        ParsedImport(GitDockBackup(exportedAt = 0, repos = repos), apps.size - repos.size, isNative = false)
    }
} catch (failure: SerializationException) {
    throw IllegalArgumentException("无法读取备份 JSON，文件格式不正确", failure)
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

class BackupManager(
    private val database: GitDockDatabase,
    private val settings: UserPreferencesRepository,
    private val documents: ContentResolver,
) {
    private val tracked = database.trackedRepos()
    private val ignored = database.ignoredDiscoveries()
    private val importLock = Mutex()

    suspend fun exportTo(uri: Uri) = withContext(Dispatchers.IO) {
        val preferences = BackupPreferences.from(settings.values.first())
        val backup = database.withTransaction {
            GitDockBackup(exportedAt = System.currentTimeMillis(), repos = tracked.getAll().map {
                BackupRepo(it.owner, it.repo, it.displayName, it.packageName, it.discoveredPackageName,
                    it.source, it.includePrerelease, it.autoLink, it.customDisplayName, it.isPrivate)
            }, ignored = ignored.getAll().map {
                BackupIgnored(it.packageName, it.repoKey, it.appName, it.ignoredAt)
            }, preferences = preferences)
        }
        val json = encodeBackup(backup).toByteArray(Charsets.UTF_8)
        val output = checkNotNull(documents.openOutputStream(uri, "wt")) { "无法写入备份文件" }
        output.use { it.write(json) }
    }

    suspend fun importFrom(uri: Uri): ImportSummary = withContext(Dispatchers.IO) {
        importLock.withLock {
            val input = checkNotNull(documents.openInputStream(uri)) { "无法打开备份文件" }
            val raw = input.source().buffer().use { source ->
                require(!source.request(5L * 1024 * 1024 + 1)) { "备份文件过大" }
                source.readUtf8().removePrefix("\uFEFF")
            }
            val parsed = parseImportJson(raw)
            val summary = merge(parsed)
            summary.restorePreferences(parsed.backup.preferences, settings::restoreSettings)
        }
    }

    private suspend fun merge(parsed: ParsedImport): ImportSummary = database.withTransaction {
        val existing = tracked.getAll().associateBy { it.repoKey }
        var added = 0
        var updated = 0
        val repos = parsed.backup.repos.associateBy { requireNotNull(GitHubUrlParser.parse("${it.owner}/${it.repo}")).key }
        repos.forEach { (key, repo) ->
            val current = existing[key]
            if (current == null) {
                tracked.save(TrackedRepoEntity(key, repo.owner, repo.repo, repo.displayName,
                    avatarUrl = "https://github.com/${repo.owner}.png", packageName = repo.packageName, source = repo.source,
                    includePrerelease = repo.includePrerelease, autoLink = repo.autoLink, discoveredPackageName = repo.discoveredPackageName,
                    customDisplayName = repo.customDisplayName, isPrivate = repo.isPrivate))
                added++
            } else {
                val native = parsed.isNative
                val name = if (native) repo.packageName else repo.packageName ?: current.packageName
                val packageChanged = name != current.packageName
                val prereleaseChanged = native && repo.includePrerelease != current.includePrerelease
                val merged = current.mergeIdentity(repo).copy(
                    packageName = name,
                    installedVersionName = current.installedVersionName.takeUnless { packageChanged },
                    installedVersionCode = current.installedVersionCode.takeUnless { packageChanged },
                    discoveredPackageName = if (native) repo.discoveredPackageName else current.discoveredPackageName,
                    source = if (native) repo.source else current.source,
                    includePrerelease = if (native) repo.includePrerelease else current.includePrerelease,
                    autoLink = if (native) repo.autoLink else current.autoLink,
                    releaseEtag = current.releaseEtag.takeUnless { prereleaseChanged },
                )
                if (merged != current) {
                    val status = when {
                        prereleaseChanged -> CheckStatus.IDLE
                        packageChanged && current.checkStatus != CheckStatus.CHECKING -> resolvedStatus(merged)
                        else -> current.checkStatus
                    }
                    tracked.save(merged.copy(checkStatus = status))
                    updated++
                }
            }
        }
        val ignoredItems = parsed.backup.ignored.distinctBy { it.packageName }
        ignoredItems.forEach { ignored.save(IgnoredDiscoveryEntity(it.packageName, it.repoKey, it.appName, it.ignoredAt)) }
        database.discoveryCandidates().prune()
        ImportSummary(added, updated, parsed.skippedNonGitHub, ignoredItems.size, false)
    }
}
