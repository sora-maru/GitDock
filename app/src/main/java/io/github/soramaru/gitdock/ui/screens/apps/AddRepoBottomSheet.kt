package io.github.soramaru.gitdock.ui.screens.apps

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.Hint
import io.github.soramaru.gitdock.ui.components.InstalledAppPicker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddRepoBottomSheet(model: GitDockViewModel, onDismiss: () -> Unit, onAdded: (String) -> Unit, initialApp: InstalledAppInfo? = null) {
    var input by rememberSaveable { mutableStateOf("") }
    var prerelease by rememberSaveable { mutableStateOf(false) }
    var selected by remember(initialApp) { mutableStateOf(initialApp) }
    var picker by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val parsed = remember(input) { GitHubUrlParser.parse(input) }
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = { if (!adding) onDismiss() }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("添加仓库", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(input, { input = it; failure = null }, modifier = Modifier.fillMaxWidth(), enabled = !adding,
                label = { Text("GitHub 链接或 owner/repo") }, placeholder = { Text("sora-maru/GitDock") }, singleLine = true,
                isError = input.isNotBlank() && parsed == null)
            Hint(parsed?.let { "将追踪 ${it.owner}/${it.repo}" } ?: "支持仓库主页、发布页链接或 owner/repo 简写。")
            OutlinedButton(onClick = { picker = true }, enabled = !adding) { Text(selected?.appName ?: "关联应用（默认自动匹配）") }
            selected?.let { Hint(it.packageName) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("包含预发布版本")
                Switch(prerelease, { prerelease = it }, enabled = !adding)
            }
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (adding) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = {
                adding = true
                failure = null
                scope.launch {
                    try {
                        onAdded(model.add(input, selected, prerelease))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (problem: Exception) {
                        failure = problem.message ?: "添加失败，请稍后重试"
                    } finally {
                        adding = false
                    }
                }
            }, enabled = parsed != null && !adding, modifier = Modifier.fillMaxWidth()) { Text(if (adding) "正在验证仓库" else "开始追踪") }
        }
    }
    if (picker) InstalledAppPicker(model, selected?.packageName, "自动匹配", { selected = it }, { picker = false })
}
