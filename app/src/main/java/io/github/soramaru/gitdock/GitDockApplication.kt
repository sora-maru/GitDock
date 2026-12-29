package io.github.soramaru.gitdock

import android.app.Application
import androidx.room.Room
import io.github.soramaru.gitdock.data.discovery.AppDiscoveryEngine
import io.github.soramaru.gitdock.data.discovery.InstalledAppsProvider
import io.github.soramaru.gitdock.data.discovery.OnlineCatalogResolver
import io.github.soramaru.gitdock.data.download.ApkDownloadManager
import io.github.soramaru.gitdock.data.local.GitDockDatabase
import io.github.soramaru.gitdock.data.local.migration1To2
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.repository.GitDockRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
        .addMigrations(migration1To2).build()
    val preferences = UserPreferencesRepository(application)
    val repository = GitDockRepository(database, GitHubApiClient(apiNetwork),
        AppDiscoveryEngine(application, InstalledAppsProvider(application), OnlineCatalogResolver(catalogNetwork)), preferences, scope)
    val downloads = ApkDownloadManager(application, network.newBuilder().readTimeout(30, TimeUnit.SECONDS).build(), scope)
}
