package io.github.soramaru.gitdock.data.download

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.soramaru.gitdock.GitDockApplication
import io.github.soramaru.gitdock.data.notification.NotificationHelper
import io.github.soramaru.gitdock.domain.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ApkDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloads by lazy { (application as GitDockApplication).container.downloads }
    private var observer: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            CANCEL -> intent.getStringExtra(TASK)?.let(downloads::cancel)
            CANCEL_ALL -> downloads.tasks.value.keys.forEach(downloads::cancel)
        }
        if (observer?.isActive == true) return START_NOT_STICKY
        val builder = runCatching {
            val progress = NotificationHelper.progress(this).setContentTitle("准备下载 APK").setProgress(0, 0, true)
            val notification = progress.build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(PROGRESS, notification)
            progress
        }.getOrElse {
            stopSelf()
            return START_NOT_STICKY
        }
        observer = scope.launch {
            downloads.tasks.map { tasks ->
                tasks.values.firstOrNull { it.status is DownloadStatus.Downloading }
                    ?: tasks.values.firstOrNull { it.status == DownloadStatus.Queued }
            }.distinctUntilChanged().collect { current ->
                if (current == null) {
                    finishDownloads()
                    return@collect
                }
                val status = current.status as? DownloadStatus.Downloading
                val percent = status?.takeIf { it.totalBytes > 0 }?.let {
                    (it.downloadedBytes * 100.0 / it.totalBytes).toInt().coerceIn(0, 100)
                }
                val amount = percent?.let { "$it%" } ?: status?.let { FormatUtils.bytes(it.downloadedBytes) }
                val detail = if (status == null) "等待下载" else "$amount · ${FormatUtils.bytes(status.speedBytesPerSec)}/秒"
                val progress = builder.setContentTitle(current.filename).setContentText(detail)
                    .setProgress(100, percent ?: 0, percent == null).clearActions()
                    .addAction(0, "取消当前", action(CANCEL, current.id))
                    .addAction(0, "取消全部", action(CANCEL_ALL, null)).build()
                NotificationHelper.post(this@ApkDownloadService, PROGRESS, progress)
            }
        }
        return START_NOT_STICKY
    }

    private fun action(name: String, id: String?): PendingIntent = PendingIntent.getService(this, 0,
        Intent(this, ApkDownloadService::class.java).setAction(name).putExtra(TASK, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun finishDownloads() {
        observer?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finishDownloads()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val PROGRESS = 1
        const val CANCEL = "cancel"
        const val CANCEL_ALL = "cancel_all"
        const val TASK = "task_id"
    }
}
