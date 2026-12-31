package io.github.soramaru.gitdock.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.ui.GitDockViewModel
import kotlinx.coroutines.launch

@Composable
fun EditRepoDialog(repo: TrackedRepoEntity, model: GitDockViewModel, onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    var name by rememberSaveable(repo.repoKey) { mutableStateOf(repo.displayName) }
    var input by rememberSaveable(repo.repoKey) { mutableStateOf("${repo.owner}/${repo.repo}") }
    var prerelease by rememberSaveable(repo.repoKey) { mutableStateOf(repo.includePrerelease) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val parsed = remember(input) { GitHubUrlParser.parse(input) }
    val nameChanged = name.trim() != repo.displayName.trim()
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, title = { Text("编辑仓库") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it; failure = null }, singleLine = true, enabled = !saving,
                modifier = Modifier.fillMaxWidth(), label = { Text("自定义显示名称") },
                placeholder = { Text(parsed?.repo ?: "默认仓库名") })
            TextButton(onClick = { name = "" }, enabled = !saving && name.isNotEmpty()) { Text("恢复默认名") }
            if (!nameChanged && !repo.customDisplayName && parsed != null && parsed.key != repo.repoKey) {
                Hint("换链后将使用新仓库的默认名称")
            }
            OutlinedTextField(input, { input = it; failure = null }, enabled = !saving, singleLine = true,
                modifier = Modifier.fillMaxWidth(), label = { Text("GitHub 链接或 owner/repo") }, isError = parsed == null,
                supportingText = { Text(parsed?.let { "${it.owner} / ${it.repo}" } ?: "请输入有效的 GitHub 仓库地址") })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("包含预发布版本（Pre-release）", Modifier.weight(1f))
                Switch(prerelease, { prerelease = it }, enabled = !saving)
            }
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = {
        Button(enabled = parsed != null && !saving, onClick = {
            saving = true
            failure = null
            scope.launch {
                val result = model.editRepository(repo.repoKey, name, input, prerelease)
                saving = false
                result.fold(onSaved) { failure = it.message ?: "保存失败，请稍后重试" }
            }
        }) { Text(if (saving) "保存中…" else "保存") }
    }, dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") } })
}
