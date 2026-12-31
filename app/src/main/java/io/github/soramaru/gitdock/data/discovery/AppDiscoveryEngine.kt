package io.github.soramaru.gitdock.data.discovery

import io.github.soramaru.gitdock.domain.RepoCoordinates
import io.github.soramaru.gitdock.data.remote.GitHubRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class KnownApp(
    val packageName: String,
    val owner: String,
    val repo: String,
    val displayName: String,
    val aliases: List<String> = emptyList(),
)

data class DiscoveryMatch(
    val app: InstalledAppInfo, val coordinates: RepoCoordinates, val displayName: String,
    val isPrivate: Boolean = false, val includePrerelease: Boolean = false,
    val release: GitHubRelease? = null, val etag: String? = null,
)
data class DiscoveryResult(
    val installed: List<InstalledAppInfo>,
    val matches: List<DiscoveryMatch>,
    val unmatched: List<InstalledAppInfo>,
)

class AppDiscoveryEngine(
    private val installed: InstalledAppsProvider,
    private val online: OnlineCatalogResolver,
    private val catalogs: KnownAppsCatalogStore,
) {
    suspend fun installedApps(): List<InstalledAppInfo> = installed.list()

    suspend fun versions(names: Set<String>) = installed.versions(names)
    suspend fun lookupInstalled(packageName: String) = installed.lookupInstalled(packageName)

    suspend fun discoverLocal(ignored: Set<String>): DiscoveryResult = withContext(Dispatchers.IO) {
        val apps = installedApps()
        val eligible = apps.filterNot { it.packageName in ignored }
        val catalog = catalogs.entries()
        val matches = eligible.mapNotNull { localMatch(it, catalog) }
        val known = matches.mapTo(mutableSetOf()) { it.app.packageName }
        DiscoveryResult(apps, matches, eligible.filterNot { it.packageName in known })
    }

    suspend fun findInstalled(repo: RepoCoordinates, enableOnline: Boolean): InstalledAppInfo? = withContext(Dispatchers.IO) {
        val apps = installedApps()
        val catalog = catalogs.entries()
        val local = apps.mapNotNull { localMatch(it, catalog) }.filter { it.coordinates.key == repo.key }
        if (local.isNotEmpty()) return@withContext local.singleOrNull()?.app
        if (!enableOnline) return@withContext null
        apps.singleOrNull { online.cached(it.packageName)?.key == repo.key }
    }

    private fun localMatch(app: InstalledAppInfo, catalog: Map<String, KnownApp>): DiscoveryMatch? {
        val name = app.packageName
        val entry = catalog[name] ?: name.substringAfterLast('.').takeIf { it in setOf("foss", "fdroid", "debug") }
            ?.let { catalog[name.substringBeforeLast('.')] }
        return entry?.let { DiscoveryMatch(app, RepoCoordinates(it.owner, it.repo), it.displayName) }
    }

    suspend fun discoverOnline(app: InstalledAppInfo, retryMiss: Boolean = false): DiscoveryMatch? =
        online.resolve(app.packageName, retryMiss)?.let { DiscoveryMatch(app, it, app.appName) }

    suspend fun matchLocal(app: InstalledAppInfo) = localMatch(app, catalogs.entries())
}
