package io.github.soramaru.gitdock.ui.components

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.download.DownloadTask
import io.github.soramaru.gitdock.data.download.archiveError
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel

@Composable
fun DownloadProgress(status: DownloadStatus.Downloading) {
    val modifier = Modifier.fillMaxWidth()
    if (status.totalBytes > 0) {
        LinearProgressIndicator(progress = { (status.downloadedBytes.toFloat() / status.totalBytes).coerceIn(0f, 1f) }, modifier = modifier)
    } else LinearProgressIndicator(modifier)
    Hint("${FormatUtils.bytes(status.downloadedBytes)} / ${FormatUtils.bytes(status.totalBytes)} · ${FormatUtils.bytes(status.speedBytesPerSec)}/秒")
}

@Composable
fun DownloadAction(item: DownloadTask?, model: GitDockViewModel, onStart: (() -> Unit)? = null) {
    val context = LocalContext.current
    val status = item?.status
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (status) {
            DownloadStatus.Queued -> {
                Hint("等待下载")
                TextButton(onClick = { item?.let { model.downloads.cancel(it.id) } }) { Text("取消") }
            }
            is DownloadStatus.Downloading -> {
                DownloadProgress(status)
                TextButton(onClick = { item?.let { model.downloads.cancel(it.id) } }) { Text("取消下载") }
            }
            is DownloadStatus.Completed -> FilledTonalButton(onClick = {
                val activity = context as? Activity
                val expected = model.repos.value.firstOrNull { it.repoKey == item?.repoKey }?.packageName
                val message = archiveError(status.packageName, expected) ?:
                    if (activity == null) "无法打开系统安装器" else model.downloads.install(activity, status)
                if (message != null) model.notice(message)
            }) { Text("安装 APK") }
            is DownloadStatus.Failed, DownloadStatus.Cancelled -> {
                Hint((status as? DownloadStatus.Failed)?.error ?: "下载已取消")
                OutlinedButton(onClick = { if (onStart != null) onStart() else item?.let { model.retryDownload(it.id) } }) { Text("重新下载") }
            }
            null -> if (onStart != null) {
                Button(onClick = onStart) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                        Text("下载 APK")
                    }
                }
            } else Unit
        }
    }
}
