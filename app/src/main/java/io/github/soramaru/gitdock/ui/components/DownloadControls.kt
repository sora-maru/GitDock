package io.github.soramaru.gitdock.ui.components

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.download.DownloadTask
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.preferences.InstallMode
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel

@Composable
fun DownloadProgress(status: DownloadStatus.Downloading) {
    val source = MirrorPresets.find(status.sourceId).label
    Hint(if (status.fallback) "已切换至：$source" else "下载源：$source")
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
    var retryFrom by rememberSaveable(item?.id) { mutableStateOf(false) }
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
            is DownloadStatus.Completed -> {
                val preferences by model.preferences.collectAsStateWithLifecycle()
                val installing by model.installing.collectAsStateWithLifecycle()
                FilledTonalButton(enabled = installing == null, onClick = {
                    val activity = context as? Activity
                    if (activity == null) model.notice("无法打开系统安装器")
                    else item?.let { model.installDownload(activity, status, it.repoKey) }
                }) {
                    Text(when {
                        installing == status.filePath -> "正在安装…"
                        preferences.installMode == InstallMode.SHIZUKU -> "通过 Shizuku 安装"
                        else -> "安装 APK"
                    })
                }
            }
            is DownloadStatus.Failed, DownloadStatus.Cancelled -> {
                Hint((status as? DownloadStatus.Failed)?.error ?: "下载已取消")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { if (onStart != null) onStart() else item?.let { model.retryDownload(it.id) } }) { Text("重试") }
                    if (status is DownloadStatus.Failed && item?.originalUrl != null && !item.isPrivate) {
                        TextButton(onClick = { retryFrom = true }) { Text("换源重试") }
                    }
                }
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
    if (retryFrom && item != null && !item.isPrivate && status is DownloadStatus.Failed) {
        val preferences by model.preferences.collectAsStateWithLifecycle()
        MirrorPickerBottomSheet(preferences, model::probeMirror,
            { id, prefix -> model.retryDownloadFrom(item.id, id, prefix) }, { retryFrom = false })
    }
}
