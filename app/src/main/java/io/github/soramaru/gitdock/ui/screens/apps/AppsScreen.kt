package io.github.soramaru.gitdock.ui.screens.apps

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.download.ApkAssetSelector
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.repository.decodeAssets
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.*

enum class RepoFilter(val label: String) {
    ALL("全部"), UPDATE("可更新"), AUTO("自动发现"), TRACK("仅追踪");

    fun matches(repo: TrackedRepoEntity) = when (this) {
        ALL -> true
        UPDATE -> repo.checkStatus == CheckStatus.UPDATE_AVAILABLE
        AUTO -> repo.source == RepoSource.AUTO_SCAN
        TRACK -> repo.checkStatus == CheckStatus.TRACK_ONLY || repo.installedVersionCode == null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
    model: GitDockViewModel, onOpen: (String) -> Unit, showUpdates: Boolean, onHandled: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val repos by model.repos.collectAsStateWithLifecycle()
    val candidates by model.discoveryCandidates.collectAsStateWithLifecycle()
    var review by rememberSaveable { mutableStateOf(false) }
    var unmatched by rememberSaveable { mutableStateOf(false) }
    var initialApp by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var editing by remember { mutableStateOf<TrackedRepoEntity?>(null) }
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val counts = remember(repos) { RepoFilter.entries.associateWith { repos.count(it::matches) } }
    val updates = counts.getValue(RepoFilter.UPDATE)
    val listState = rememberLazyListState()
    val scanning by model.scanning.collectAsStateWithLifecycle()
    val deepScanStatus by model.deepScanStatus.collectAsStateWithLifecycle()
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    var add by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RepoFilter.ALL) }
    LaunchedEffect(showUpdates) {
        if (showUpdates) {
            filter = RepoFilter.UPDATE
            query = ""
            searchOpen = false
            add = false
            initialApp = null
            review = false
            unmatched = false
            listState.scrollToItem(0)
            onHandled()
        }
    }
    val visible = remember(repos, filter, query) {
        repos.filter { repo -> filter.matches(repo) && listOf(repo.repoKey, repo.displayName, repo.packageName.orEmpty()).any { it.contains(query.trim(), true) } }
    }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(modifier.nestedScroll(behavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            MediumTopAppBar(title = { Text("GitDock") }, scrollBehavior = behavior, actions = {
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) query = "" }) {
                    Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search, if (searchOpen) "关闭搜索" else "搜索仓库")
                }
            })
        }, floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { add = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("添加仓库") })
        }) { padding ->
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { model.refresh() }, modifier = Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 94.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Column(Modifier.fillMaxWidth().animateContentSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("船坞总览", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = { unmatched = true }) { Text("未识别应用") }
                            }
                            Text("上次扫描：${FormatUtils.relative(preferences.lastScanAt)}", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                                DockMetric(updates, "可更新")
                                DockMetric(repos.size, "追踪仓库")
                            }
                            if (updates > 0) {
                                Button(onClick = { model.updateAll() }, enabled = !refreshing, modifier = Modifier.fillMaxWidth()) {
                                    Text("全部更新（$updates）")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { model.scan() }, enabled = !scanning) {
                                    Icon(Icons.Default.Apps, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (scanning) "扫描中" else "扫描应用")
                                }
                                FilledTonalButton(onClick = { model.refresh() }, enabled = !refreshing) {
                                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("检查更新")
                                }
                            }
                            deepScanStatus?.let { status ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(status, style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp),
                                        trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f))
                                }
                            }
                        }
                    }
                }
                if (candidates.isNotEmpty()) item {
                    Surface(onClick = { review = true }, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text("发现 ${candidates.size} 个待确认仓库 · 点击审核", Modifier.fillMaxWidth().padding(18.dp),
                            style = MaterialTheme.typography.titleMedium)
                    }
                }
                if (searchOpen) item {
                    OutlinedTextField(query, { query = it }, label = { Text("搜索名称、仓库或包名") },
                        leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RepoFilter.entries.forEach { value ->
                            FilterChip(filter == value, { filter = value }, { Text("${value.label} (${counts.getValue(value)})") })
                        }
                    }
                }
                if (visible.isEmpty()) {
                    if (scanning && repos.isEmpty()) items(3) { ShimmerCard() }
                    else item {
                        DockCard {
                            Text(if (repos.isEmpty()) "船坞还空着" else "没有符合条件的仓库", style = MaterialTheme.typography.titleLarge)
                            Hint(if (repos.isEmpty()) "扫描已安装应用，或添加一个感兴趣的 GitHub 仓库。" else "试试其他关键词，或者切换筛选条件。")
                        }
                    }
                }
                items(visible, key = { it.repoKey }) { repo -> RepoCard(repo, model, { editing = repo }) { onOpen(repo.repoKey) } }
            }
        }
    }
    editing?.let { EditRepoDialog(it, model, { editing = null }) { editing = null } }
    if (review) DiscoveryCandidatesBottomSheet(model, candidates) { review = false }
    if (unmatched) UnmatchedAppsBottomSheet(model, repos, { unmatched = false }) {
        initialApp = it
        unmatched = false
        add = true
    }
    if (add) AddRepoBottomSheet(model, onDismiss = { add = false; initialApp = null },
        onAdded = { add = false; initialApp = null; onOpen(it) }, initialApp = initialApp)
}

@Composable
private fun DockMetric(count: Int, label: String) {
    Column {
        Text(count.toString(), style = MaterialTheme.typography.displaySmall)
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun RepoCard(repo: TrackedRepoEntity, model: GitDockViewModel, onEdit: () -> Unit, onOpen: () -> Unit) {
    val tasks by model.downloads.tasks.collectAsStateWithLifecycle()
    val choice = remember(repo.latestAssetsJson) { ApkAssetSelector.recommend(decodeAssets(repo.latestAssetsJson), android.os.Build.SUPPORTED_ABIS.toList()) }
    val tag = repo.latestTagName
    val task = if (choice != null && tag != null) tasks[model.downloads.taskId(repo.repoKey, tag, choice.asset)] else null
    Surface(onClick = onOpen, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(repo.displayName, repo.packageName, repo.avatarUrl)
                Column(Modifier.weight(1f)) {
                    Text(repo.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Hint("${repo.owner}/${repo.repo}")
                }
                Hint(if (repo.source == RepoSource.AUTO_SCAN) "自动发现" else "手动添加")
                RepoMenu(repo, model, onEdit)
            }
            StatusBadge(repo)
            repo.lastError?.let { Hint(it) }
            if (choice != null && tag != null && (repo.checkStatus == CheckStatus.UPDATE_AVAILABLE || task != null)) {
                DownloadAction(task, model) { model.download(repo, tag, choice.asset) }
            }
            Hint("上次检查：${FormatUtils.relative(repo.lastCheckedAt)}")
        }
    }
}

@Composable
private fun RepoMenu(repo: TrackedRepoEntity, model: GitDockViewModel, onEdit: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var log by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "更多操作") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("检查更新") }, enabled = repo.checkStatus != CheckStatus.CHECKING,
                onClick = { expanded = false; model.check(repo.repoKey) })
            DropdownMenuItem(text = { Text("查看更新日志") }, onClick = { expanded = false; log = true })
            DropdownMenuItem(text = { Text("编辑名称与链接") }, onClick = { expanded = false; onEdit() })
            DropdownMenuItem(text = { Text("移除追踪") }, onClick = {
                expanded = false
                model.remove(repo.repoKey, false) {}
            })
            if (repo.source == RepoSource.AUTO_SCAN) {
                DropdownMenuItem(text = { Text("移除并忽略") }, onClick = {
                    expanded = false
                    model.remove(repo.repoKey, true) {}
                })
            }
        }
    }
    if (log) AlertDialog(onDismissRequest = { log = false }, title = { Text("${repo.displayName} · 更新日志") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            MarkdownContent(repo.latestReleaseBody?.takeIf { it.isNotBlank() } ?: "暂无更新说明。", repo.repoKey)
        }
    }, confirmButton = { TextButton(onClick = { log = false }) { Text("关闭") } })
}
