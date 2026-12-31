package io.github.soramaru.gitdock.ui.screens.detail

import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.soramaru.gitdock.data.download.ApkAssetSelector
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.repository.decodeAssets
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.*
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepoDetailScreen(key: String, model: GitDockViewModel, onBack: () -> Unit, modifier: Modifier = Modifier, onReplaced: (String) -> Unit) {
    val repo by remember(key, model) { model.repo(key) }.collectAsStateWithLifecycle(initialValue = null)
    val history by remember(key, model) { model.history(key) }.collectAsStateWithLifecycle(initialValue = emptyList())
    var selectedId by rememberSaveable(key) { mutableStateOf<Long?>(null) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var ignore by rememberSaveable { mutableStateOf(true) }
    var historyLoading by remember { mutableStateOf(true) }
    var historyError by remember { mutableStateOf<String?>(null) }
    var historyRequest by remember { mutableIntStateOf(0) }
    val uri = LocalUriHandler.current
    var editing by remember(key) { mutableStateOf<TrackedRepoEntity?>(null) }
    val item = repo ?: editing
    val knownRepo = item != null
    LaunchedEffect(key, knownRepo, historyRequest) {
        if (!knownRepo) return@LaunchedEffect
        historyLoading = true
        historyError = null
        try {
            model.loadHistory(key, force = historyRequest > 0)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            historyError = problem.message ?: "无法加载历史版本"
        } finally {
            historyLoading = false
        }
    }
    Scaffold(modifier, contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = {
        TopAppBar(title = { Text("仓库详情") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } }, actions = {
            if (item != null) {
                IconButton(onClick = { editing = item }) { Icon(Icons.Default.Edit, "编辑仓库") }
                IconButton(onClick = {
                    runCatching { uri.openUri("https://github.com/${item.owner}/${item.repo}") }.onFailure { model.notice("无法打开 GitHub 链接") }
                }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "在 GitHub 打开") }
                IconButton(onClick = { model.check(key) }, enabled = item.checkStatus != CheckStatus.CHECKING) { Icon(Icons.Default.Refresh, "重新检查") }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.DeleteOutline, "移除追踪") }
            }
        })
    }) { padding ->
        if (item == null) {
            Column(Modifier.padding(padding).padding(16.dp)) { ShimmerCard() }
        } else {
            val selected = history.firstOrNull { it.releaseId == selectedId }
            val releaseTag = selected?.tagName ?: item.latestTagName
            val releaseName = if (selected != null) selected.name else item.latestReleaseName
            val releaseBody = if (selected != null) selected.body else item.latestReleaseBody
            val releaseDate = if (selected != null) selected.publishedAt else item.latestPublishedAt
            val assetsJson = selected?.assetsJson ?: item.latestAssetsJson
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    DockCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AppIcon(item.displayName, item.packageName, item.avatarUrl, size = 68.dp)
                            Column(Modifier.weight(1f)) {
                                Text(item.displayName, style = MaterialTheme.typography.headlineSmall)
                                Hint("${item.owner}/${item.repo}")
                            }
                        }
                        StatusBadge(item)
                        if (item.description.isNotBlank()) Text(item.description)
                        item.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Hint("上次检查：${FormatUtils.relative(item.lastCheckedAt)}")
                        val association = item.packageName?.let { packageName -> "$packageName · ${item.installedVersionName ?: "未安装或无版本号"}" } ?: "尚未关联本机应用"
                        Hint(association)
                        TextButton(onClick = { picker = true }) { Text("修改关联") }
                    }
                }
                item { ReleaseDownloads(item, releaseTag, assetsJson, model) }
                item {
                    DockCard {
                        Text("更新日志", style = MaterialTheme.typography.titleLarge)
                        if (historyLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        historyError?.let { Hint(it); TextButton(onClick = { historyRequest++ }) { Text("重试加载历史版本") } }
                        if (history.isNotEmpty()) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selectedId == null, { selectedId = null }, { Text("当前版本") })
                                history.forEach { release ->
                                    FilterChip(selectedId == release.releaseId, { selectedId = release.releaseId },
                                        { Text(release.tagName + if (release.isPrerelease) " · 预发布" else "") })
                                }
                            }
                        }
                        if (releaseTag != null) {
                            Text(releaseName?.takeIf { it.isNotBlank() } ?: releaseTag, style = MaterialTheme.typography.titleMedium)
                            Hint("发布时间：${FormatUtils.date(releaseDate)}")
                            if (releaseBody.isNullOrBlank()) Hint("这个版本没有更新说明。") else MarkdownContent(releaseBody, item.repoKey)
                        } else Hint("暂无可查看的发布版本。")
                    }
                }
            }
        }
    }
    editing?.let { original ->
        EditRepoDialog(original, model, { editing = null }) { updated ->
            if (updated != key) onReplaced(updated)
            editing = null
        }
    }
    if (item != null && picker) InstalledAppPicker(model, item.packageName, "解除关联", { model.associate(key, it) }, { picker = false })
    if (item != null && confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("移除追踪仓库？") }, text = {
        Column {
            Text("这不会卸载本机应用，也不会删除已经下载的 APK。")
            if (item.source == RepoSource.AUTO_SCAN && (item.discoveredPackageName ?: item.packageName) != null) {
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(ignore, { ignore = it }); Text("以后扫描时忽略此应用") }
            }
        }
    }, confirmButton = { TextButton(onClick = { confirmDelete = false; model.remove(key, ignore, onBack) }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
}

@Composable
private fun ReleaseDownloads(repo: TrackedRepoEntity, tag: String?, assetsJson: String, model: GitDockViewModel) {
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val tasks by model.downloads.tasks.collectAsStateWithLifecycle()
    val options = remember(assetsJson) { ApkAssetSelector.all(decodeAssets(assetsJson), Build.SUPPORTED_ABIS.toList()) }
    var mirrors by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable(tag) { mutableStateOf(false) }
    var selected by rememberSaveable(tag) { mutableStateOf<String?>(null) }
    val recommended = options.firstOrNull { it.compatible }
    val choice = options.firstOrNull { it.asset.downloadUrl == selected } ?: recommended
    DockCard {
        Text("APK 下载", style = MaterialTheme.typography.titleLarge)
        if (repo.isPrivate) Hint("私有仓库仅通过 GitHub 官方直链下载")
        else TextButton(onClick = { mirrors = true }) { Text("下载源：${MirrorPresets.find(preferences.downloadSourceId).label}") }
        if (choice != null && tag != null) {
            Text(choice.asset.name, style = MaterialTheme.typography.titleSmall)
            Hint("${if (choice == recommended) "推荐 · " else ""}${choice.abi} · ${FormatUtils.bytes(choice.asset.size)}")
            if (!choice.compatible) Hint("此 APK 的架构可能与设备不兼容。")
            DownloadAction(tasks[model.downloads.taskId(repo.repoKey, tag, choice.asset)], model) { model.download(repo, tag, choice.asset) }
        } else Hint(if (options.isEmpty()) "此版本没有提供 APK。" else "没有适合此设备的推荐 APK，可展开手动选择。")
        if (options.isNotEmpty()) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起 APK 列表" else "查看全部 APK（${options.size}）") }
            if (expanded) options.forEach { option ->
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(choice == option, onClick = { selected = option.asset.downloadUrl })
                    Column(Modifier.weight(1f)) {
                        Text(option.asset.name)
                        Hint("${option.abi} · ${FormatUtils.bytes(option.asset.size)}${if (option.debug) " · 调试版" else ""}")
                    }
                }
            }
        }
    }
    if (mirrors && !repo.isPrivate) MirrorPickerBottomSheet(preferences, model::probeMirror,
        { id, prefix -> model.settingsAction { setDownloadSource(id, prefix) } }, { mirrors = false })
}
