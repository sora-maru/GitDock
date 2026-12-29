package io.github.soramaru.gitdock.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.soramaru.gitdock.AppContainer
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import io.github.soramaru.gitdock.data.repository.RemovedRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class Notice(val message: String, val undo: RemovedRepo? = null)

class GitDockViewModel(container: AppContainer) : ViewModel() {
    private val repository = container.repository
    private val settings = container.preferences
    val downloads = container.downloads
    val preferences = settings.values.stateIn(viewModelScope, SharingStarted.Eagerly, UserPreferences())
    val repos = repository.repos.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val scanning = repository.scanning
    val refreshing = repository.refreshing
    val ignored = repository.ignoredItems
    val rateLimit = repository.rateLimit
    private val noticeChannel = Channel<Notice>(Channel.BUFFERED)
    val notices = noticeChannel.receiveAsFlow()

    init {
        viewModelScope.launch { repository.messages.collect { notice(it) } }
        perform { repository.start { notice(it) } }
    }

    fun refreshInstalledVersions() = perform { repository.refreshInstalledVersions() }
    fun setOnlineCatalog(enabled: Boolean) = perform { repository.setOnlineCatalog(enabled) }

    fun settingsAction(action: suspend UserPreferencesRepository.() -> Unit) = perform { settings.action() }
    fun refresh() = perform { repository.checkAll() }
    fun check(key: String) = perform { repository.check(key) }
    fun scan() = perform {
        val count = repository.scan()
        notice(if (count == 0) "本机扫描完成，没有发现新的仓库" else "本机扫描已添加 $count 个仓库")
        if (count > 0) repository.checkAll(refreshLocal = false)
    }
    fun repo(key: String) = repository.observe(key)
    fun history(key: String) = repository.releases(key)
    suspend fun installed() = repository.installedApps()
    suspend fun add(input: String, app: InstalledAppInfo?, includePrerelease: Boolean) = repository.add(input, app, includePrerelease)
    fun associate(key: String, app: InstalledAppInfo?) = perform { repository.associate(key, app) }
    suspend fun loadHistory(key: String, force: Boolean) = repository.loadHistory(key, force)
    suspend fun saveToken(token: String) = repository.saveToken(token)
    fun remove(key: String, ignore: Boolean, onRemoved: () -> Unit) = perform {
        val removed = repository.remove(key, ignore) ?: return@perform
        onRemoved()
        noticeChannel.send(Notice("已移除追踪仓库", removed))
    }
    fun undo(item: RemovedRepo) = perform { repository.undo(item) }
    fun restore(packageName: String) = perform { repository.restoreIgnored(packageName); notice("已恢复，下次扫描时将重新识别") }
    fun clearIgnored() = perform { repository.clearIgnored(); notice("已清空忽略列表") }

    fun download(repo: TrackedRepoEntity, tag: String, asset: ReleaseAsset) = withDownloadSource {
        downloads.start(repo.repoKey, tag, asset, repo.packageName, it)
    }

    fun retryDownload(id: String) = withDownloadSource { downloads.retry(id, it) }

    private fun withDownloadSource(action: (UserPreferences) -> Unit) = perform {
        try {
            action(settings.values.first())
        } catch (failure: IllegalArgumentException) {
            notice(failure.message ?: "下载链接无效")
        }
    }

    fun deleteDownload(id: String) = perform {
        if (!downloads.delete(id)) notice("无法删除文件或任务仍在进行")
    }

    fun clearDownloads() = perform {
        val count = downloads.clearCompleted()
        val remaining = downloads.tasks.value.values.any { it.status is DownloadStatus.Completed }
        notice(if (remaining) "已清理 $count 个 APK，部分文件无法删除" else "已清理 $count 个 APK")
    }

    fun notice(message: String) { noticeChannel.trySend(Notice(message)) }

    private fun perform(action: suspend () -> Unit) = viewModelScope.launch {
        try { action() } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            notice("操作未完成，请稍后重试")
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory { initializer { GitDockViewModel(container) } }
    }
}
