package io.github.soramaru.gitdock.data.download

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import io.github.soramaru.gitdock.data.notification.NotificationHelper
import io.github.soramaru.gitdock.data.install.ShizukuInstallerBridge
import io.github.soramaru.gitdock.data.preferences.InstallMode
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import io.github.soramaru.gitdock.data.remote.consume
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface DownloadStatus {
    data object Queued : DownloadStatus
    data class Downloading(
        val downloadedBytes: Long, val totalBytes: Long, val speedBytesPerSec: Long,
        val sourceId: String = "direct", val fallback: Boolean = false,
    ) : DownloadStatus
    data class Completed(val filePath: String, val fileSize: Long, val packageName: String) : DownloadStatus
    data class Failed(val error: String) : DownloadStatus
    data object Cancelled : DownloadStatus
}

data class DownloadTask(
    val id: String,
    val repoKey: String,
    val filename: String,
    val status: DownloadStatus,
    val originalUrl: String? = null,
    val expectedPackageName: String? = null,
    val expectedSize: Long = -1,
    val isPrivate: Boolean = false,
    val assetId: Long = 0L,
) {
    internal fun sources(settings: UserPreferences) = mirrorCandidates(
        requireNotNull(originalUrl) { "没有可用的原始下载链接" }, settings, isPrivate,
    )

    internal fun downloadUrl(settings: UserPreferences): String = sources(settings).first().url

    internal fun request(url: String, token: String): Request.Builder {
        if (!isPrivate || assetId <= 0) return Request.Builder().url(url)
        if (token.isBlank()) throw DownloadFailure("私有仓库下载需要有效的 GitHub Token")
        require(repoKey.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")))
        return Request.Builder().url("https://api.github.com/repos/$repoKey/releases/assets/$assetId")
            .header("Authorization", "Bearer $token").header("Accept", "application/octet-stream")
    }
}

internal fun archiveError(actual: String?, expected: String?): String? = when {
    actual.isNullOrBlank() -> "下载文件不是可识别的 APK"
    expected != null && expected != actual -> "安装包包名（$actual）与已关联应用（$expected）不一致，已阻止误装"
    else -> null
}

internal fun requireDownloadPackage(actual: String?, expected: String?): String {
    archiveError(actual, expected)?.let { throw DownloadFailure(it, retryable = actual.isNullOrBlank()) }
    return requireNotNull(actual)
}

internal fun requireAssetSize(expected: Long, actual: Long) {
    if (expected > 0 && actual >= 0 && actual != expected) {
        throw DownloadFailure("文件大小与发布资产不符", retryable = true)
    }
}

class ApkDownloadManager(
    context: Context, private val http: OkHttpClient, private val scope: CoroutineScope,
    private val tokenProvider: suspend () -> String,
) {
    private val privateHttp = http.newBuilder().addNetworkInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        if (!url.isHttps || url.port != 443 || (url.host != "api.github.com" && url.host != "github.com" &&
                !url.host.endsWith(".githubusercontent.com"))) throw DownloadFailure("私有仓库禁止使用非 GitHub 下载源")
        chain.proceed(if (url.host == "api.github.com") request else request.newBuilder().removeHeader("Authorization").build())
    }.build()
    private val app = context.applicationContext
    private val signatures = ApkSignatureVerifier(app.packageManager)
    private val mutableTasks = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())
    val tasks = mutableTasks.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val permits = Semaphore(2)
    private val apkPattern = Regex("[A-Za-z0-9._-]+\\.apk", RegexOption.IGNORE_CASE)
    private val diskLock = Any()

    private fun dirs(): List<File> = listOfNotNull(
        app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "apks") },
        File(app.cacheDir, "apks"),
    )

    private fun safeFilename(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(120)

    private fun component(value: String): String {
        val normalized = value.lowercase(Locale.ROOT)
        val clean = normalized.replace(Regex("[^a-z0-9_-]"), "_").take(55)
        return "$clean-${normalized.hashCode().toUInt().toString(16)}"
    }

    private fun repoDirectory(repoKey: String): String {
        val parts = repoKey.split('/')
        require(parts.size == 2 && parts.all { it !in setOf(".", "..") && it.matches(Regex("[a-zA-Z0-9._-]+")) })
        return repoKey
    }

    fun taskId(repoKey: String, release: String, asset: ReleaseAsset): String =
        "${repoDirectory(repoKey)}/${component(release + "|" + asset.downloadUrl)}/${safeFilename(asset.name)}"

    init {
        scope.launch(Dispatchers.IO) {
            synchronized(diskLock) {
                dirs().forEach { root ->
                    root.walkTopDown().filter { it.isFile }.forEach files@{ file ->
                        val temporaryDir = file.parentFile?.takeIf { it.name == ".partial" }
                        if (temporaryDir != null || file.name.endsWith(".part")) {
                            val taskId = if (temporaryDir != null) {
                                File(temporaryDir.parentFile, file.name).relativeTo(root).invariantSeparatorsPath
                            } else file.relativeTo(root).invariantSeparatorsPath.removeSuffix(".part")
                            if (!jobs.containsKey(taskId)) file.delete()
                            return@files
                        }
                        if (!apkPattern.matches(file.name)) return@files
                        val id = file.relativeTo(root).invariantSeparatorsPath
                        val parts = id.split('/')
                        if (parts.size != 4) return@files
                        val repoKey = parts.take(2).joinToString("/")
                        signatures.archivePackage(file)?.let { packageName ->
                            val task = DownloadTask(id, repoKey, file.name, DownloadStatus.Completed(file.absolutePath, file.length(), packageName))
                            mutableTasks.update { current -> if (id in current) current else current + (id to task) }
                        }
                    }
                }
            }
        }
    }

    fun start(repoKey: String, release: String, asset: ReleaseAsset, expectedPackageName: String?, settings: UserPreferences, isPrivate: Boolean) {
        val id = taskId(repoKey, release, asset)
        enqueue(DownloadTask(id, repoKey, asset.name, DownloadStatus.Queued, asset.downloadUrl, expectedPackageName,
            asset.size, isPrivate || tasks.value[id]?.isPrivate == true, asset.id), settings)
    }

    @Synchronized
    private fun enqueue(initial: DownloadTask, settings: UserPreferences) {
        val id = initial.id
        if (jobs.containsKey(id)) return
        val candidates = initial.sources(settings)
        publish(initial)
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                permits.withPermit { download(initial, candidates) }
            } catch (failure: CancellationException) {
                publish(initial.copy(status = DownloadStatus.Cancelled))
                throw failure
            } catch (failure: Exception) {
                val message = (failure as? DownloadFailure)?.message ?: "下载中断，请检查网络或可用存储空间"
                publish(initial.copy(status = DownloadStatus.Failed(message)))
            }
        }
        jobs[id] = job
        job.invokeOnCompletion { failure ->
            if (failure is CancellationException) {
                mutableTasks.update { current ->
                    if (current[id]?.status == DownloadStatus.Queued) current + (id to initial.copy(status = DownloadStatus.Cancelled)) else current
                }
            }
            jobs.remove(id, job)
        }
        runCatching { ContextCompat.startForegroundService(app, Intent(app, ApkDownloadService::class.java)) }
        job.start()
    }

    fun cancel(id: String) { jobs[id]?.cancel() }

    fun retry(id: String, settings: UserPreferences, isPrivate: Boolean) {
        val task = tasks.value[id] ?: return
        if (task.status is DownloadStatus.Failed || task.status == DownloadStatus.Cancelled) {
            enqueue(task.copy(status = DownloadStatus.Queued, isPrivate = isPrivate || task.isPrivate), settings)
        }
    }

    private fun publish(task: DownloadTask) { mutableTasks.update { it + (task.id to task) } }

    private suspend fun download(task: DownloadTask, candidates: List<MirrorCandidate>) {
        val (destination, part) = synchronized(diskLock) {
            dirs().firstNotNullOfOrNull { root ->
                val target = File(root, task.id)
                val temporaryDir = File(target.parentFile, ".partial")
                if (temporaryDir.isDirectory || temporaryDir.mkdirs()) target to File(temporaryDir, target.name) else null
            } ?: throw DownloadFailure("无法创建下载目录")
        }
        try {
            val (size, actual) = withMirrorFallback(candidates) { candidate, index ->
                if (part.exists() && !part.delete()) throw DownloadFailure("无法清理未完成的下载文件")
                val progress = DownloadStatus.Downloading(0, task.expectedSize, 0, candidate.sourceId, index > 0)
                publish(task.copy(status = progress))
                val bytes = transfer(task, candidate.url, part, progress)
                currentCoroutineContext().ensureActive()
                bytes to requireDownloadPackage(signatures.archivePackage(part), task.expectedPackageName)
            }
            currentCoroutineContext().ensureActive()
            signatures.verify(part, actual)?.let { throw DownloadFailure(it) }
            currentCoroutineContext().ensureActive()
            synchronized(diskLock) {
                if (!part.renameTo(destination)) throw DownloadFailure("无法保存 APK，请删除旧文件后重试")
                publish(task.copy(status = DownloadStatus.Completed(destination.absolutePath, size, actual)))
            }
            NotificationHelper.completed(app, task.id, task.filename)
        } finally {
            part.delete()
        }
    }

    private suspend fun transfer(task: DownloadTask, url: String, part: File, progress: DownloadStatus.Downloading): Long {
        var validator: String? = null
        var retried = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val offset = if (validator != null) part.length() else 0L
            val token = if (task.isPrivate) tokenProvider() else ""
            val request = task.request(url, token).header("User-Agent", "GitDock-Android")
                .header("Accept-Encoding", "identity")
                .apply {
                    if (offset > 0) {
                        header("Range", "bytes=$offset-")
                        header("If-Range", requireNotNull(validator))
                    }
                }.build()
            try {
                val client = if (task.isPrivate) privateHttp else http
                return client.newCall(request).consume { response ->
                    val partial = response.code == 206
                    if (partial && (offset == 0L || response.header("Content-Range")?.startsWith("bytes $offset-") != true)) {
                        throw DownloadFailure("下载源返回了错误的续传位置")
                    }
                    validator = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                    writeBody(response, task, part, if (partial) offset else 0L, progress)
                }
            } catch (failure: IOException) {
                if (failure is DownloadFailure || retried || validator == null || part.length() <= 0) throw failure
                retried = true
            }
        }
    }

    private fun writeBody(
        response: okhttp3.Response, task: DownloadTask, part: File, offset: Long, progress: DownloadStatus.Downloading,
    ): Long {
        if (!response.isSuccessful) throw DownloadFailure("下载失败（HTTP ${response.code}），可尝试切换下载源", isRetryableMirrorStatus(response.code))
        val body = response.body ?: throw DownloadFailure("下载响应为空", retryable = true)
        val length = body.contentLength().let { if (it < 0) -1L else offset + it }
        val total = if (task.expectedSize > 0) task.expectedSize else length
        requireAssetSize(task.expectedSize, length)
        var bytes = offset
        var lastTime = System.nanoTime()
        var lastBytes = offset
        publish(task.copy(status = progress.copy(downloadedBytes = offset, totalBytes = total)))
        val output = writeToDisk { FileOutputStream(part, offset > 0) }
        try {
            val buffer = ByteArray(64 * 1024)
            val input = body.byteStream()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                if (total > 0 && bytes > total) requireAssetSize(total, bytes)
                writeToDisk { output.write(buffer, 0, count) }
                val now = System.nanoTime()
                val elapsed = now - lastTime
                if (elapsed >= 250_000_000L) {
                    publish(task.copy(status = progress.copy(downloadedBytes = bytes, totalBytes = total,
                        speedBytesPerSec = (bytes - lastBytes) * 1_000_000_000L / elapsed)))
                    lastTime = now
                    lastBytes = bytes
                }
            }
        } finally {
            writeToDisk { output.close() }
        }
        if (bytes == 0L || total > 0 && bytes != total) throw DownloadFailure("文件不完整，请重新下载", retryable = true)
        return bytes
    }

    private inline fun <T> writeToDisk(write: () -> T): T = try {
        write()
    } catch (_: IOException) {
        throw DownloadFailure("无法写入 APK，请检查可用存储空间")
    }

    suspend fun install(
        activity: Activity, completed: DownloadStatus.Completed, expectedPackageName: String?,
        mode: InstallMode, onInstalled: suspend () -> Unit,
    ): String? {
        val file = File(completed.filePath)
        val error = withContext(Dispatchers.IO) {
            if (!file.isFile) "APK 文件已不存在，请重新下载"
            else {
                val actual = signatures.archivePackage(file)
                archiveError(actual, expectedPackageName ?: completed.packageName)
                    ?: signatures.verify(file, requireNotNull(actual))
            }
        }
        if (error != null) return error
        if (mode == InstallMode.SHIZUKU) {
            val result = ShizukuInstallerBridge.install(file)
            if (result.isSuccess) {
                onInstalled()
                return null
            }
            val reason = result.exceptionOrNull()?.message?.takeIf { it.startsWith("Shizuku ") } ?: "Shizuku 安装失败"
            val system = installWithSystem(activity, file)
            return "$reason，已切换到系统安装器" + (system?.let { "：$it" } ?: "")
        }
        return installWithSystem(activity, file)
    }

    private fun installWithSystem(activity: Activity, file: File): String? {
        return try {
            if (!app.packageManager.canRequestPackageInstalls()) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
                "请允许 GitDock 安装未知应用，返回后再点安装"
            } else {
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                null
            }
        } catch (_: ActivityNotFoundException) {
            "此设备没有可用的系统安装器或权限设置页面"
        } catch (_: IllegalArgumentException) {
            "无法共享该 APK，请重新下载"
        } catch (_: SecurityException) {
            "系统阻止了安装，请检查设备的安装权限"
        }
    }

    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(diskLock) {
            val item = tasks.value[id] ?: return@synchronized false
            val completed = item.status as? DownloadStatus.Completed
            if (completed != null) {
                val file = File(completed.filePath)
                if (file.exists() && !file.delete()) return@synchronized false
            } else if (item.status == DownloadStatus.Queued || item.status is DownloadStatus.Downloading) return@synchronized false
            mutableTasks.update { it - id }
            true
        }
    }

    suspend fun clearCompleted(): Int = tasks.value.values.filter { it.status is DownloadStatus.Completed }.count { delete(it.id) }
}
