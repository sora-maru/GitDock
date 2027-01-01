package io.github.soramaru.gitdock.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.soramaru.gitdock.AppContainer
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.download.MirrorProbeResult
import io.github.soramaru.gitdock.data.download.selectBatchUpdates
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.local.DiscoveryCandidateEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.preferences.UserPreferencesRepository
import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import io.github.soramaru.gitdock.data.repository.RemovedRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Notice(val message: String, val undo: RemovedRepo? = null)

class GitDockViewModel(container: AppContainer) : ViewModel() {
    private val repository = container.repository
    private val settings = container.preferences
    private val catalogs = container.catalogs
    private val backup = container.backup
    private val mirrorHealth = container.mirrorHealth
    val downloads = container.downloads
    private val installingState = MutableStateFlow<String?>(null)
    val installing = installingState.asStateFlow()
    private val selfUpdateState = MutableStateFlow<String?>(null)
    val selfUpdate = selfUpdateState.asStateFlow()
    val catalogCount = catalogs.count
    private val updatingCatalogState = MutableStateFlow(false)
    val updatingCatalog = updatingCatalogState.asStateFlow()
    val preferences = settings.values.stateIn(viewModelScope, SharingStarted.Eagerly, UserPreferences())
    val repos = repository.repos.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val discoveryCandidates = repository.discoveryCandidates.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val scanning = repository.scanning
    val deepScanStatus = repository.deepScanStatus
    val refreshing = repository.refreshing
    val ignored = repository.ignoredItems
    val ignoredCandidateCount = repository.ignoredCandidateCount
    val rateLimit = repository.rateLimit
    private val noticeChannel = Channel<Notice>(Channel.BUFFERED)
    val notices = noticeChannel.receiveAsFlow()

    init {
        viewModelScope.launch { repository.messages.collect { notice(it) } }
        perform { catalogs.entries() }
        perform { repository.start { notice(it) } }
    }

    suspend fun probeMirror(id: String, prefix: String): MirrorProbeResult = mirrorHealth.probe(id, prefix)

    fun updateCatalog() = perform {
        if (!updatingCatalogState.compareAndSet(expect = false, update = true)) return@perform
        try {
            val count = catalogs.refreshRemoteCatalog()
            notice("应用映射库已更新，共 $count 条")
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            notice("映射库更新失败，已保留现有映射库")
        } finally {
            updatingCatalogState.value = false
        }
    }

    fun exportBackup(uri: Uri) = perform {
        backup.exportTo(uri)
        notice("备份已导出，不包含 GitHub Token")
    }

    fun importBackup(uri: Uri) = perform {
        val result = try {
            backup.importFrom(uri)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: IllegalArgumentException) {
            notice(failure.message ?: "备份文件格式不正确")
            return@perform
        } catch (failure: IllegalStateException) {
            notice(failure.message ?: "无法导入备份")
            return@perform
        } catch (_: java.io.IOException) {
            notice("无法读取备份文件，请重新选择")
            return@perform
        }
        val count = result.addedRepos + result.updatedRepos
        val outcome = when {
            result.preferencesError != null -> "已导入 $count 个仓库，但${result.preferencesError}"
            result.preferencesApplied -> "导入完成，已恢复设置"
            else -> "导入完成，未改动设置"
        }
        notice("$outcome。新增 ${result.addedRepos}，更新 ${result.updatedRepos}，跳过非 GitHub ${result.skippedNonGitHub}，恢复忽略 ${result.restoredIgnored} 项")
        if (result.preferencesApplied) repository.syncOnlineCatalogPreference()
        repository.checkAll()
    }

    fun refreshInstalledVersions() = perform { repository.refreshInstalledVersions() }
    fun checkSelfUpdate() = perform {
        selfUpdateState.value = null
        try {
            val update = repository.checkSelfUpdate()
            when {
                update == null -> notice("GitDock 暂无正式发布版本")
                update.available -> {
                    selfUpdateState.value = update.tag
                    notice("发现 GitDock 新版本 ${update.tag}，加入追踪即可下载")
                }
                else -> notice("GitDock 已是最新版本")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IllegalStateException) {
            notice(failure.message ?: "检查 GitDock 更新失败")
        }
    }

    suspend fun trackSelf() = repository.trackSelf()
    fun setOnlineCatalog(enabled: Boolean) = perform { repository.setOnlineCatalog(enabled) }
    fun setApkDeepScan(enabled: Boolean) = perform {
        settings.setApkDeepScan(enabled)
        repository.syncOnlineCatalogPreference()
    }
    fun setUserRepoMatch(enabled: Boolean) = perform {
        settings.setUserRepoMatch(enabled)
        repository.syncOnlineCatalogPreference()
    }

    fun settingsAction(action: suspend UserPreferencesRepository.() -> Unit) = perform { settings.action() }
    fun refresh() = perform { repository.checkAll() }
    fun check(key: String) = perform { repository.check(key) }
    fun scan() = perform {
        val count = repository.scan()
        notice("本地映射新增 $count 个仓库，其他已开启的匹配将在后台完成")
        if (count > 0) repository.checkAll(refreshLocal = false)
    }
    fun repo(key: String) = repository.observe(key)
    fun history(key: String) = repository.releases(key)
    suspend fun installed() = repository.installedApps()
    suspend fun deepScan(app: InstalledAppInfo) = repository.deepScan(app)
    fun confirmCandidate(item: DiscoveryCandidateEntity) = perform {
        try {
            repository.confirmCandidate(item)
            notice("已追踪 ${item.owner}/${item.repo}")
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: IllegalStateException) {
            notice(failure.message ?: "确认失败，请重新扫描")
        }
    }
    fun ignoreCandidate(item: DiscoveryCandidateEntity) = perform { repository.ignoreCandidate(item) }
    suspend fun editRepository(
        currentRepoKey: String, newDisplayName: String, newRepoInput: String, includePrerelease: Boolean,
    ): Result<String> = repository.editRepository(currentRepoKey, newDisplayName, newRepoInput, includePrerelease)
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
        downloads.start(repo.repoKey, tag, asset, repo.packageName, it, repo.isPrivate)
    }

    fun updateAll() = perform {
        val snapshot = repos.value
        val selection = withContext(Dispatchers.Default) {
            selectBatchUpdates(snapshot, Build.SUPPORTED_ABIS.toList())
        }
        val preferences = settings.values.first()
        var queued = 0
        var existing = 0
        var invalid = 0
        for ((repo, tag, asset) in selection.downloads) {
            try {
                val id = downloads.taskId(repo.repoKey, tag, asset)
                when (downloads.tasks.value[id]?.status) {
                    DownloadStatus.Queued, is DownloadStatus.Downloading, is DownloadStatus.Completed -> existing++
                    else -> {
                        downloads.start(repo.repoKey, tag, asset, repo.packageName, preferences, repo.isPrivate)
                        queued++
                    }
                }
            } catch (_: IllegalArgumentException) {
                invalid++
            }
        }
        notice(buildString {
            append("已加入下载队列 $queued 项")
            if (selection.skipped > 0) append("，跳过 ${selection.skipped} 项无兼容 APK")
            if (existing > 0) append("，$existing 项已下载或在队列中")
            if (invalid > 0) append("，$invalid 项下载链接或镜像无效")
        })
    }

    private fun retry(id: String, preferences: UserPreferences) {
        val task = downloads.tasks.value[id] ?: return
        downloads.retry(id, preferences, task.isPrivate || repos.value.any { it.repoKey == task.repoKey && it.isPrivate })
    }

    fun retryDownload(id: String) = withDownloadSource { retry(id, it) }

    fun retryDownloadFrom(id: String, source: String, prefix: String?) = withDownloadSource { current ->
        retry(id, current.copy(downloadSourceId = source, customMirrorPrefix = prefix?.trim() ?: current.customMirrorPrefix))
    }

    fun installDownload(activity: Activity, status: DownloadStatus.Completed, repoKey: String) = perform {
        if (!installingState.compareAndSet(null, status.filePath)) return@perform
        try {
            val expected = repository.observe(repoKey).first()?.packageName
            downloads.install(activity, status, expected, settings.values.first().installMode) {
                notice("已通过 Shizuku 安装完成")
                repository.refreshInstalledVersions()
            }?.let(::notice)
        } finally {
            installingState.value = null
        }
    }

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
