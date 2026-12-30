package io.github.soramaru.gitdock.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.data.download.MirrorProbeResult
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MirrorPickerBottomSheet(
    preferences: UserPreferences,
    probe: suspend (String, String) -> MirrorProbeResult,
    onSelect: (String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var custom by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf(preferences.customMirrorPrefix) }
    val results = remember(preferences.customMirrorPrefix) { mutableStateMapOf<String, MirrorProbeResult>() }
    var probing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            Text("选择下载源", style = MaterialTheme.typography.headlineSmall)
            Hint("镜像由第三方提供；如有疑虑，请使用 GitHub 官方直链。", Modifier.padding(vertical = 8.dp))
            OutlinedButton(enabled = !probing, onClick = {
                probing = true
                results.clear()
                scope.launch {
                    try {
                        coroutineScope {
                            MirrorPresets.all.forEach { preset ->
                                launch { results[preset.id] = probe(preset.id, preferences.customMirrorPrefix) }
                            }
                        }
                    } finally {
                        probing = false
                    }
                }
            }) { Text(if (probing) "正在测速…" else "一键测速") }
            MirrorPresets.all.forEach { preset ->
                val select = { if (preset.id == "custom") custom = true else { onSelect(preset.id, null); onDismiss() } }
                Row(Modifier.fillMaxWidth().clickable(onClick = select).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(preferences.downloadSourceId == preset.id, onClick = select)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(preset.label)
                        val prefix = preset.prefix ?: if (preset.id == "custom") preferences.customMirrorPrefix else ""
                        if (prefix.isNotBlank()) Hint(prefix)
                    }
                    val result = results[preset.id]
                    val badge = when {
                        result?.reachable == true -> "${result.latencyMs} ms"
                        result != null -> result.detail
                        probing -> "检测中…"
                        else -> null
                    }
                    if (badge != null) {
                        Spacer(Modifier.width(8.dp))
                        Surface(shape = MaterialTheme.shapes.small, color = when {
                            result?.reachable == true -> MaterialTheme.colorScheme.primaryContainer
                            result == null -> MaterialTheme.colorScheme.surfaceVariant
                            else -> MaterialTheme.colorScheme.errorContainer
                        }) { Text(badge, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
    }
    if (custom) {
        val preview = remember(input) { runCatching { MirrorUrlBuilder.build(MirrorUrlBuilder.example, "custom", input) }.getOrNull() }
        AlertDialog(onDismissRequest = { custom = false }, title = { Text("自定义镜像") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(input, { input = it }, label = { Text("HTTPS 前缀或模板") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Hint("GitDock 会拼接原始下载链接，也可以用 {url} 指定插入位置。")
                Hint(preview ?: "请输入有效的 HTTPS 镜像地址")
            }
        }, confirmButton = { TextButton(onClick = { onSelect("custom", input); onDismiss() }, enabled = preview != null) { Text("保存并使用") } },
            dismissButton = { TextButton(onClick = { custom = false }) { Text("取消") } })
    }
}
