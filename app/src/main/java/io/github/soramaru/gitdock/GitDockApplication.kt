package io.github.soramaru.gitdock

import android.app.Application
import androidx.room.Room
import io.github.soramaru.gitdock.data.backup.BackupManager
import io.github.soramaru.gitdock.data.discovery.AppDiscoveryEngine
import io.github.soramaru.gitdock.data.discovery.InstalledAppsProvider
import io.github.soramaru.gitdock.data.discovery.KnownAppsCatalogStore
import io.github.soramaru.gitdock.data.discovery.OnlineCatalogResolver
import io.github.soramaru.gitdock.data.download.ApkDownloadManager
import io.github.soramaru.gitdock.data.download.MirrorHealthChecker
import io.github.soramaru.gitdock.data.local.GitDockDatabase
import io.github.soramaru.gitdock.data.local.MIGRATION_1_2
import io.github.soramaru.gitdock.data.local.MIGRATION_2_3
import io.github.soramaru.gitdock.data.local.MIGRATION_3_4
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.AnonymousDiscoveryBudget
import io.github.soramaru.gitdock.data.repository.GitDockRepository
import io.github.soramaru.gitdock.data.worker.UpdateScheduler
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class GitDockApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}

class AppContainer(application: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val network = OkHttpClient.Builder().followSslRedirects(false).build()
    private val apiNetwork = network.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    private val catalogNetwork = network.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    private val database = Room.databaseBuilder(application, GitDockDatabase::class.java, "gitdock.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
    val preferences = UserPreferencesRepository(application)
    val catalogs = KnownAppsCatalogStore(application, catalogNetwork)
    val backup = BackupManager(database, preferences, application.contentResolver)
    val mirrorHealth = MirrorHealthChecker(network)
    private val budgetStore = application.getSharedPreferences("discovery_budget", android.content.Context.MODE_PRIVATE)
    private val budget = AnonymousDiscoveryBudget({ budgetStore.getString("attempts_v2", "").orEmpty() },
        { attempts -> budgetStore.edit().putString("attempts_v2", attempts).apply() })
    val repository = GitDockRepository(database, GitHubApiClient(apiNetwork, budget = budget),
        AppDiscoveryEngine(InstalledAppsProvider(application), OnlineCatalogResolver(catalogNetwork, database.onlineLookupCache()), catalogs),
        preferences, scope)
    val downloads = ApkDownloadManager(application, network.newBuilder().readTimeout(30, TimeUnit.SECONDS).build(), scope) {
        preferences.values.first().githubToken
    }

    init {
        scope.launch(Dispatchers.IO) { preferences.migrateLegacyTokenIfNeeded() }
        scope.launch {
            preferences.values.map { it.backgroundCheckIntervalHours to it.backgroundCheckWifiOnly }
                .distinctUntilChanged().collect { (hours, wifiOnly) ->
                    UpdateScheduler.sync(application, hours, wifiOnly)
                }
        }
    }
}
