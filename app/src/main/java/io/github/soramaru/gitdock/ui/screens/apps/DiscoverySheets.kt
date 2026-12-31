package io.github.soramaru.gitdock.ui.screens.apps

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.local.DiscoveryCandidateEntity
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.AppIcon
import io.github.soramaru.gitdock.ui.components.DockCard
import io.github.soramaru.gitdock.ui.components.Hint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiscoveryCandidatesBottomSheet(
    model: GitDockViewModel, candidates: List<DiscoveryCandidateEntity>, dismiss: () -> Unit,
) {
    LaunchedEffect(candidates.isEmpty()) { if (candidates.isEmpty()) dismiss() }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("待确认仓库", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.headlineSmall)
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(candidates, key = { "${it.packageName}:${it.repoKey}" }) { candidate ->
                DockCard {
                    LocalAppTitle(candidate.appName, candidate.packageName)
                    Text("${candidate.owner}/${candidate.repo}", style = MaterialTheme.typography.titleMedium)
                    Hint(candidate.reason)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { model.ignoreCandidate(candidate) }) { Text("忽略") }
                        FilledTonalButton(onClick = { model.confirmCandidate(candidate) }) { Text("确认追踪") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnmatchedAppsBottomSheet(
    model: GitDockViewModel, repos: List<TrackedRepoEntity>, dismiss: () -> Unit, bind: (InstalledAppInfo) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledAppInfo>?>(null) }
    var active by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh) {
        try {
            apps = model.installed()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            apps = emptyList()
            message = "无法读取已安装的应用"
        }
    }
    val visible = remember(apps, repos, query) {
        val tracked = repos.mapNotNullTo(mutableSetOf()) { it.packageName }
        val search = query.trim()
        apps.orEmpty().filter { it.packageName !in tracked && (it.packageName.contains(search, true) || it.appName.contains(search, true)) }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("未识别应用", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(query, { query = it }, label = { Text("搜索应用名称或包名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            if (apps == null || active != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (apps != null && visible.isEmpty()) Hint("没有符合条件的未识别应用")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(visible, key = { it.packageName }) { app ->
                    DockCard {
                        LocalAppTitle(app.appName, app.packageName, app.versionName ?: app.versionCode.toString())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { bind(app) }, enabled = active == null) { Text("手动绑定") }
                            FilledTonalButton(enabled = active == null, onClick = {
                                active = app.packageName
                                message = null
                                scope.launch {
                                    try {
                                        message = "${app.appName}：${model.deepScan(app)}"
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        message = failure.message ?: "扫描失败，请稍后重试"
                                    } finally {
                                        active = null
                                    }
                                }
                            }) { Text(if (active == app.packageName) "扫描中…" else "深度扫描") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalAppTitle(name: String, packageName: String, version: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AppIcon(name, packageName, size = 44.dp)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Hint(packageName)
            if (version != null) Hint("版本 $version")
        }
    }
}
