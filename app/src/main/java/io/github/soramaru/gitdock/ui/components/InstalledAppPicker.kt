package io.github.soramaru.gitdock.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.ui.GitDockViewModel
import kotlinx.coroutines.CancellationException

@Composable
fun InstalledAppPicker(model: GitDockViewModel, selected: String?, nullLabel: String, onSelect: (InstalledAppInfo?) -> Unit, dismiss: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledAppInfo>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(model) {
        try { apps = model.installed() } catch (failure: CancellationException) { throw failure } catch (_: Exception) { failed = true }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("关联本机应用") }, text = {
        Column {
            OutlinedTextField(search, { search = it }, label = { Text("搜索应用名称或包名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val results = apps?.filter { it.appName.contains(search, true) || it.packageName.contains(search, true) }
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                item { ListItem(headlineContent = { Text(nullLabel) }, modifier = Modifier.clickable { onSelect(null); dismiss() }) }
                when {
                    failed -> item { Hint("无法读取已安装的应用") }
                    results == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    results.isEmpty() -> item { Hint("没有找到匹配的应用") }
                    else -> items(results, key = { it.packageName }) { app ->
                        ListItem(headlineContent = { Text(app.appName) }, supportingContent = { Hint(app.packageName) },
                            leadingContent = { AppIcon(app.appName, app.packageName, size = 36.dp) },
                            trailingContent = { if (selected == app.packageName) Text("已关联") },
                            modifier = Modifier.clickable { onSelect(app); dismiss() })
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } })
}
