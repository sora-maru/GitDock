package io.github.soramaru.gitdock.data.discovery

import android.content.Context
import io.github.soramaru.gitdock.data.remote.gitDockJson
import io.github.soramaru.gitdock.domain.RepoCoordinates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

data class DiscoveryMatch(val app: InstalledAppInfo, val coordinates: RepoCoordinates, val displayName: String)
data class DiscoveryResult(val installed: List<InstalledAppInfo>, val matches: List<DiscoveryMatch>)

class AppDiscoveryEngine(
    context: Context,
    private val installed: InstalledAppsProvider,
    private val online: OnlineCatalogResolver,
) {
    private val assets = context.applicationContext.assets
    private val catalog by lazy {
        val rows = assets.open("known_apps.json").bufferedReader().use { gitDockJson.decodeFromString<List<KnownApp>>(it.readText()) }
        buildMap<String, KnownApp> {
            rows.forEach { put(it.packageName, it) }
            rows.forEach { row -> row.aliases.forEach { alias -> putIfAbsent(alias, row) } }
        }
    }

    suspend fun installedApps(): List<InstalledAppInfo> = installed.list()

    suspend fun discover(ignored: Set<String>, enableOnline: Boolean): DiscoveryResult = withContext(Dispatchers.IO) {
        val apps = installedApps()
        val eligible = apps.filterNot { it.packageName in ignored }
        val matches = match(eligible, enableOnline)
        DiscoveryResult(apps, matches)
    }

    suspend fun findInstalled(repo: RepoCoordinates, enableOnline: Boolean): InstalledAppInfo? = withContext(Dispatchers.IO) {
        val apps = installedApps()
        val local = apps.mapNotNull(::localMatch).filter { it.coordinates.key == repo.key }
        if (local.isNotEmpty()) return@withContext local.singleOrNull()?.app
        if (!enableOnline) return@withContext null
        match(apps.filter { localMatch(it) == null }, true).singleOrNull { it.coordinates.key == repo.key }?.app
    }

    private fun localMatch(app: InstalledAppInfo): DiscoveryMatch? {
        val name = app.packageName
        val entry = catalog[name] ?: name.substringAfterLast('.').takeIf { it in setOf("foss", "fdroid", "debug") }
            ?.let { catalog[name.substringBeforeLast('.')] }
        return entry?.let { DiscoveryMatch(app, RepoCoordinates(it.owner, it.repo), it.displayName) }
    }

    private suspend fun match(apps: List<InstalledAppInfo>, enableOnline: Boolean): List<DiscoveryMatch> = coroutineScope {
        val local = apps.map { it to localMatch(it) }
        if (!enableOnline) return@coroutineScope local.mapNotNull { it.second }
        local.map { (app, known) -> async {
            known ?: online.resolve(app.packageName)?.let { DiscoveryMatch(app, it, app.appName) }
        } }.awaitAll().filterNotNull()
    }
}
