package io.github.soramaru.gitdock.ui.screens.settings

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.soramaru.gitdock.BuildConfig
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.preferences.ThemeMode
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(model: GitDockViewModel, modifier: Modifier = Modifier) {
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val ignored by model.ignored.collectAsStateWithLifecycle(initialValue = emptyList())
    val latest by model.rateLimit.collectAsStateWithLifecycle()
    val catalogCount by model.catalogCount.collectAsStateWithLifecycle()
    val updatingCatalog by model.updatingCatalog.collectAsStateWithLifecycle()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { result ->
        if (result != null) model.exportBackup(result)
    }
    val importDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { result ->
        if (result != null) model.importBackup(result)
    }
    val uri = LocalUriHandler.current
    var mirror by rememberSaveable { mutableStateOf(false) }
    var token by rememberSaveable { mutableStateOf(false) }
    var manageIgnored by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    Scaffold(modifier, contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = { TopAppBar(title = { Text("设置") }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                DockCard {
                    GroupTitle("下载源与镜像加速")
                    FilledTonalButton(onClick = { mirror = true }) { Text(MirrorPresets.find(preferences.downloadSourceId).label + " · 更换") }
                    Toggle("镜像下载失败时自动回退", preferences.autoMirrorFallback) { enabled ->
                        model.settingsAction { setAutoMirrorFallback(enabled) }
                    }
                    Hint("镜像下载失败时可尝试其他镜像，最后使用 GitHub 官方直链。不会向镜像发送 GitHub Token。")
                }
            }
            item {
                DockCard {
                    GroupTitle("GitHub API")
                    TextButton(onClick = { token = true }) { Text(if (preferences.githubToken.isBlank()) "配置 GitHub Token" else "修改或清除 GitHub Token") }
                    Hint("剩余额度：${latest?.remaining ?: "尚未获取"}")
                    Hint("重置时间：${latest?.resetAt?.let { FormatUtils.date(it) } ?: "尚未获取"}")
                }
            }
            item {
                DockCard {
                    GroupTitle("自动扫描与检查")
                    Toggle("启动时扫描本机应用", preferences.autoScanOnLaunch) { enabled -> model.settingsAction { setAutoScan(enabled) } }
                    Hint("上次扫描：${FormatUtils.relative(preferences.lastScanAt)}")
                    Toggle("匹配在线开源索引", preferences.enableOnlineCatalogMatch) { enabled -> model.setOnlineCatalog(enabled) }
                    Hint("开启后，未命中的包名会用于查询 F-Droid 与 IzzyOnDroid 的公开索引。")
                    Toggle("启动时检查更新", preferences.autoCheckOnLaunch) { enabled -> model.settingsAction { setAutoCheck(enabled) } }
                    Hint(catalogCount?.let { "当前应用映射库：$it 条" } ?: "尚未读取应用映射库")
                    TextButton(enabled = !updatingCatalog, onClick = { model.updateCatalog() }) {
                        Text(if (updatingCatalog) "正在更新映射库…" else "更新内置应用映射库")
                    }
                    TextButton(onClick = { manageIgnored = true }) { Text("已忽略的应用（${ignored.size}）") }
                }
            }
            item {
                DockCard {
                    GroupTitle("外观与主题")
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        ThemeMode.entries.forEachIndexed { index, mode ->
                            SegmentedButton(selected = preferences.themeMode == mode,
                                shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                                onClick = { model.settingsAction { setTheme(mode) } }) {
                                Text(when (mode) { ThemeMode.SYSTEM -> "跟随系统"; ThemeMode.LIGHT -> "浅色"; ThemeMode.DARK -> "深色" })
                            }
                        }
                    }
                    Toggle("Material You 动态取色", preferences.dynamicColor, Build.VERSION.SDK_INT >= 31) { enabled ->
                        model.settingsAction { setDynamicColor(enabled) }
                    }
                    if (Build.VERSION.SDK_INT < 31) Hint("动态取色需要 Android 12 或更高版本。")
                }
            }
            item {
                DockCard {
                    GroupTitle("备份与恢复")
                    Hint("导出追踪仓库、忽略记录和设置，不包含 GitHub Token。可导入 GitDock 或 Obtainium 的 JSON 文件。")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                            export.launch("gitdock-backup-$date.json")
                        }) { Text("导出备份") }
                        TextButton(onClick = { importDocument.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                            Text("导入配置")
                        }
                    }
                }
            }
            item {
                DockCard {
                    GroupTitle("关于 GitDock")
                    Hint("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
                    if (BuildConfig.TEMPORARY_SIGNING) Hint("临时测试签名，后续版本可能无法覆盖安装。")
                    TextButton(onClick = {
                        runCatching { uri.openUri("https://github.com/sora-maru/GitDock") }.onFailure { model.notice("无法打开 GitHub 链接") }
                    }) { Text("查看开源仓库") }
                    TextButton(onClick = { confirmClear = true }) { Text("清理已下载的 APK") }
                }
            }
        }
    }
    if (mirror) MirrorPickerBottomSheet(preferences, model::probeMirror,
        { id, prefix -> model.settingsAction { setDownloadSource(id, prefix) } }, { mirror = false })
    if (token) TokenDialog(model, preferences.githubToken) { token = false }
    if (manageIgnored) AlertDialog(onDismissRequest = { manageIgnored = false }, title = { Text("已忽略的应用") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (ignored.isEmpty()) item { Hint("没有已忽略的应用。") }
            items(ignored, key = { it.packageName }) { ignoredItem ->
                ListItem(headlineContent = { Text(ignoredItem.appName) }, supportingContent = { Hint(ignoredItem.packageName) },
                    trailingContent = { TextButton(onClick = { model.restore(ignoredItem.packageName) }) { Text("恢复") } })
            }
        }
    }, confirmButton = { TextButton(onClick = { manageIgnored = false }) { Text("完成") } },
        dismissButton = { TextButton(enabled = ignored.isNotEmpty(), onClick = { model.clearIgnored() }) { Text("全部清空") } })
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清理已下载的 APK？") },
        text = { Text("不会影响正在下载的任务或已经安装的应用。") },
        confirmButton = { TextButton(onClick = { confirmClear = false; model.clearDownloads() }) { Text("清理") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
}

@Composable
private fun GroupTitle(value: String) = Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Toggle(title: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f)); Switch(value, onChange, enabled = enabled)
    }
}

@Composable
private fun TokenDialog(model: GitDockViewModel, initial: String, dismiss: () -> Unit) {
    var value by remember { mutableStateOf(initial) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = dismiss, title = { Text("GitHub Token") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Hint("只需要读取公开信息的权限。Token 加密保存在本机，留空保存即可清除。")
            OutlinedTextField(value, { value = it; error = null }, singleLine = true, enabled = !checking,
                visualTransformation = PasswordVisualTransformation(), label = { Text("个人访问令牌") })
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(enabled = !checking, onClick = {
        val token = value.trim()
        checking = true
        scope.launch {
            try {
                model.saveToken(token)
                dismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "验证失败，请重试"
            } finally {
                checking = false
            }
        }
    }) { Text("保存") } }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}
