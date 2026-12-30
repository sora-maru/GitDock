package io.github.soramaru.gitdock.ui.screens.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.soramaru.gitdock.data.download.DownloadStatus
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(model: GitDockViewModel, modifier: Modifier = Modifier) {
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val tasks by model.downloads.tasks.collectAsStateWithLifecycle()
    var mirrors by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val complete = tasks.values.filter { it.status is DownloadStatus.Completed }.asReversed()
    val active = tasks.values.filterNot { it.status is DownloadStatus.Completed }.asReversed()
    Scaffold(modifier, contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = { TopAppBar(title = { Text("下载") }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                DockCard {
                    Text("当前下载源", style = MaterialTheme.typography.titleMedium)
                    FilledTonalButton(onClick = { mirrors = true }) { Text(MirrorPresets.find(preferences.downloadSourceId).label + " · 切换") }
                }
            }
            if (active.isNotEmpty()) item { Text("下载任务", style = MaterialTheme.typography.titleLarge) }
            items(active, key = { it.id }) { task ->
                DockCard {
                    Text(task.filename, style = MaterialTheme.typography.titleMedium)
                    Hint(task.repoKey)
                    DownloadAction(task, model) { model.retryDownload(task.id) }
                    if (task.status is DownloadStatus.Failed || task.status == DownloadStatus.Cancelled) {
                        TextButton(onClick = { model.deleteDownload(task.id) }) { Text("移除任务") }
                    }
                }
            }
            item { Text("已下载的 APK", style = MaterialTheme.typography.titleLarge) }
            if (complete.isEmpty()) item { DockCard { Hint("下载完成的 APK 会保存在这里，方便安装或清理。") } }
            items(complete, key = { it.id }) { task ->
                val status = task.status as DownloadStatus.Completed
                DockCard {
                    Text(task.filename, style = MaterialTheme.typography.titleMedium)
                    Hint("${task.repoKey} · ${FormatUtils.bytes(status.fileSize)}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DownloadAction(task, model)
                        TextButton(onClick = { deleting = task.id }) { Text("删除文件") }
                    }
                }
            }
        }
    }
    if (mirrors) MirrorPickerBottomSheet(preferences, model::probeMirror,
        { id, prefix -> model.settingsAction { setDownloadSource(id, prefix) } }, { mirrors = false })
    val item = deleting?.let(tasks::get)
    if (item != null) AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除 APK 文件？") }, text = { Text(item.filename) },
        confirmButton = { TextButton(onClick = { deleting = null; model.deleteDownload(item.id) }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
}
