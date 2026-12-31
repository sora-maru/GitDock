package io.github.soramaru.gitdock.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.soramaru.gitdock.BuildConfig
import io.github.soramaru.gitdock.data.download.MirrorPresets
import io.github.soramaru.gitdock.data.install.ShizukuInstallerBridge
import io.github.soramaru.gitdock.data.install.ShizukuState
import io.github.soramaru.gitdock.data.notification.NotificationHelper
import io.github.soramaru.gitdock.data.preferences.InstallMode
import io.github.soramaru.gitdock.data.preferences.ThemeMode
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.repository.gitDockRepo
import io.github.soramaru.gitdock.domain.FormatUtils
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.components.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(model: GitDockViewModel, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val ignored by model.ignored.collectAsStateWithLifecycle(initialValue = emptyList())
    val ignoredCandidates by model.ignoredCandidateCount.collectAsStateWithLifecycle(initialValue = 0)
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
                SettingsGroup(Icons.Default.CloudDownload, "下载源与镜像加速") {
                    Action(Icons.Default.Download, "下载源", MirrorPresets.find(preferences.downloadSourceId).label) { mirror = true }
                    Toggle(Icons.Default.Sync, "镜像失败时自动回退", "尝试其他镜像，最后使用官方直链。镜像不会收到 GitHub Token。",
                        preferences.autoMirrorFallback) { model.settingsAction { setAutoMirrorFallback(it) } }
                }
            }
            item { BackgroundSettings(model, preferences) }
            item { InstallSettings(model, preferences.installMode) }
            item {
                SettingsGroup(Icons.Default.Apps, "自动扫描与检查") {
                    Toggle(Icons.Default.Search, "启动时扫描本机应用", "上次扫描：${FormatUtils.relative(preferences.lastScanAt)}",
                        preferences.autoScanOnLaunch) { model.settingsAction { setAutoScan(it) } }
                    Toggle(Icons.Default.Public, "匹配在线开源索引", "用包名查询 F-Droid 与 IzzyOnDroid，并核验包名对应的 GitHub 仓库。",
                        preferences.enableOnlineCatalogMatch) { model.setOnlineCatalog(it) }
                    Toggle(Icons.Default.ManageSearch, "深度扫描本地 APK 线索",
                        "本地读取 APK 内的 GitHub 链接，在线核验发布资产，识别未上架 F-Droid 的独立应用。",
                        preferences.enableApkDeepScan) { model.setApkDeepScan(it) }
                    Toggle(Icons.Default.AccountCircle, "匹配我的 GitHub 仓库",
                        "配置 Token 后，比对账号下可访问的公开和私有 APK 仓库。",
                        preferences.enableUserRepoMatch, preferences.githubToken.isNotBlank()) { model.setUserRepoMatch(it) }
                    Toggle(Icons.Default.Refresh, "启动时检查更新", "刷新所有追踪仓库的发布版本", preferences.autoCheckOnLaunch) {
                        model.settingsAction { setAutoCheck(it) }
                    }
                    Action(Icons.Default.CloudSync, if (updatingCatalog) "正在更新映射库…" else "更新内置应用映射库",
                        catalogCount?.let { "当前共 $it 条映射" } ?: "尚未读取应用映射库", !updatingCatalog) { model.updateCatalog() }
                    Action(Icons.Default.Block, "已忽略的应用与候选", "${ignored.size} 个应用 · $ignoredCandidates 个候选") { manageIgnored = true }
                }
            }
            item {
                SettingsGroup(Icons.Default.Backup, "备份与恢复") {
                    Action(Icons.Default.Upload, "导出备份", "保存仓库、忽略记录和设置，不含 GitHub Token。") {
                        val date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                        export.launch("gitdock-backup-$date.json")
                    }
                    Action(Icons.Default.Restore, "导入配置", "支持 GitDock 或 Obtainium 的 JSON 文件") {
                        importDocument.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }
                }
            }
            item {
                SettingsGroup(Icons.Default.Code, "GitHub API") {
                    Action(Icons.Default.Key, if (preferences.githubToken.isBlank()) "配置 GitHub Token" else "修改或清除 GitHub Token",
                        "剩余额度：${latest?.remaining ?: "尚未获取"} · 重置：${latest?.resetAt?.let { FormatUtils.date(it) } ?: "尚未获取"}") { token = true }
                }
            }
            item {
                SettingsGroup(Icons.Default.Palette, "外观与主题") {
                    SettingRow(Icons.Default.DarkMode, "主题模式", "选择浅色、深色或跟随系统")
                    Choices(listOf("跟随系统", "浅色", "深色"), preferences.themeMode.ordinal) { index ->
                        model.settingsAction { setTheme(ThemeMode.entries[index]) }
                    }
                    Toggle(Icons.Default.ColorLens, "Material You 动态取色", "从系统壁纸提取配色，需要 Android 12 或更高版本。",
                        preferences.dynamicColor, Build.VERSION.SDK_INT >= 31) { model.settingsAction { setDynamicColor(it) } }
                }
            }
            item {
                val update by model.selfUpdate.collectAsStateWithLifecycle()
                val repos by model.repos.collectAsStateWithLifecycle()
                val tracked = repos.any { it.repoKey == gitDockRepo.key && it.packageName == BuildConfig.APPLICATION_ID }
                val scope = rememberCoroutineScope()
                var opening by remember { mutableStateOf(false) }
                SettingsGroup(Icons.Default.Info, "关于 GitDock") {
                    Action(Icons.Default.SystemUpdate, "检查 GitDock 更新",
                        "版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）" +
                            if (BuildConfig.TEMPORARY_SIGNING) " · 临时测试签名，后续版本可能无法覆盖安装。" else "") { model.checkSelfUpdate() }
                    Action(Icons.Default.AddCircle, if (tracked) "打开追踪详情" else "加入追踪列表",
                        update?.let { "发现新版 $it · 前往详情下载" } ?: "sora-maru/GitDock · 自动关联本机版本", !opening) {
                        opening = true
                        scope.launch {
                            try {
                                onOpen(model.trackSelf())
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                model.notice("无法打开 GitDock 追踪详情")
                            } finally {
                                opening = false
                            }
                        }
                    }
                    Action(Icons.Default.Language, "查看开源仓库", gitDockRepo.url) {
                        runCatching { uri.openUri(gitDockRepo.url) }.onFailure { model.notice("无法打开 GitHub 链接") }
                    }
                    Action(Icons.Default.DeleteOutline, "清理已下载的 APK", "仅删除已完成的安装包") { confirmClear = true }
                }
            }
        }
    }
    if (mirror) MirrorPickerBottomSheet(preferences, model::probeMirror,
        { id, prefix -> model.settingsAction { setDownloadSource(id, prefix) } }, { mirror = false })
    if (token) TokenDialog(model, preferences.githubToken) { token = false }
    if (manageIgnored) AlertDialog(onDismissRequest = { manageIgnored = false }, title = { Text("已忽略的应用") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (ignoredCandidates > 0) item { Hint("已单独忽略 $ignoredCandidates 个候选，全部清空后可重新发现。") }
            if (ignored.isEmpty() && ignoredCandidates == 0) item { Hint("没有已忽略的应用。") }
            items(ignored, key = { it.packageName }) { ignoredItem ->
                ListItem(headlineContent = { Text(ignoredItem.appName) }, supportingContent = { Hint(ignoredItem.packageName) },
                    trailingContent = { TextButton(onClick = { model.restore(ignoredItem.packageName) }) { Text("恢复") } })
            }
        }
    }, confirmButton = { TextButton(onClick = { manageIgnored = false }) { Text("完成") } },
        dismissButton = { TextButton(enabled = ignored.isNotEmpty() || ignoredCandidates > 0, onClick = { model.clearIgnored() }) { Text("全部清空") } })
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清理已下载的 APK？") },
        text = { Text("不会影响正在下载的任务或已经安装的应用。") },
        confirmButton = { TextButton(onClick = { confirmClear = false; model.clearDownloads() }) { Text("清理") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
}

@Composable
private fun SettingsGroup(icon: ImageVector, title: String, content: @Composable ColumnScope.() -> Unit) {
    DockCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Column(content = content)
    }
}

@Composable
private fun SettingRow(
    icon: ImageVector, title: String, subtitle: String, modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListItem(modifier = modifier, headlineContent = { Text(title) }, supportingContent = { Hint(subtitle) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(21.dp)) },
        trailingContent = trailing, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
}

@Composable
private fun Action(icon: ImageVector, title: String, subtitle: String, enabled: Boolean = true, onClick: () -> Unit) {
    SettingRow(icon, title, subtitle, Modifier.clickable(enabled = enabled, onClick = onClick)) {
        Icon(Icons.Default.ChevronRight, null)
    }
}

@Composable
private fun Toggle(icon: ImageVector, title: String, subtitle: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingRow(icon, title, subtitle, Modifier.clickable(enabled = enabled) { onChange(!value) }) {
        Switch(value, onChange, enabled = enabled)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choices(labels: List<String>, selected: Int, choose: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(selected = selected == index, shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                onClick = { choose(index) }) { Text(label) }
        }
    }
}

@Composable
private fun BackgroundSettings(model: GitDockViewModel, preferences: UserPreferences) {
    val context = LocalContext.current
    val hours = listOf(0, 12, 24)
    var permitted by remember { mutableStateOf(NotificationHelper.canPostNotifications(context)) }
    var requested by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requested = true
        permitted = NotificationHelper.canPostNotifications(context)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permitted = NotificationHelper.canPostNotifications(context) }
    SettingsGroup(Icons.Default.Notifications, "后台更新与通知") {
        SettingRow(Icons.Default.Schedule, "检查周期", "系统在网络和电量允许时执行")
        Choices(listOf("关闭", "每 12 小时", "每 24 小时"), hours.indexOf(preferences.backgroundCheckIntervalHours)) { index ->
            model.settingsAction { setBackgroundCheckIntervalHours(hours[index]) }
        }
        Toggle(Icons.Default.Wifi, "仅 Wi-Fi 检查", "使用 Wi-Fi 等不计流量的网络", preferences.backgroundCheckWifiOnly) {
            model.settingsAction { setBackgroundCheckWifiOnly(it) }
        }
        SettingRow(Icons.Default.NotificationsActive, "通知权限", if (permitted) "已允许更新与下载提醒" else "未开启，下载仍可继续") {
            if (!permitted) {
                if (Build.VERSION.SDK_INT >= 33 && !requested) {
                    FilledTonalButton(onClick = { request.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("授权") }
                } else {
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }.onFailure { model.notice("请在系统设置中开启通知") }
                    }) { Text("去设置") }
                }
            }
        }
    }
}

@Composable
private fun InstallSettings(model: GitDockViewModel, mode: InstallMode) {
    val state by ShizukuInstallerBridge.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ShizukuInstallerBridge.refresh() }
    SettingsGroup(Icons.Default.InstallMobile, "安装方式") {
        SettingRow(Icons.Default.Android, "安装 APK", "点击安装时使用选定方式，静默安装失败将回退到系统安装器。")
        Choices(listOf("系统安装器", "Shizuku 静默安装"), mode.ordinal) { index ->
            model.settingsAction { setInstallMode(InstallMode.entries[index]) }
        }
        SettingRow(Icons.Default.VerifiedUser, "Shizuku", if (state == ShizukuState.NOT_RUNNING) "请先启动 Shizuku 服务" else "安装服务已连接") {
            Surface(shape = CircleShape, color = if (state == ShizukuState.READY) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.secondaryContainer) {
                Text(when (state) {
                    ShizukuState.NOT_RUNNING -> "未运行"
                    ShizukuState.PERMISSION_REQUIRED -> "待授权"
                    ShizukuState.READY -> "已授权"
                }, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
        if (state == ShizukuState.PERMISSION_REQUIRED) {
            FilledTonalButton(onClick = {
                if (!ShizukuInstallerBridge.requestPermission()) model.notice("请在 Shizuku 中授权 GitDock")
            }, modifier = Modifier.fillMaxWidth()) { Text("请求 Shizuku 授权") }
        }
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
            Hint("仅为需要匹配的私有仓库授予读取权限。Token 加密保存在本机，留空保存即可清除。")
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
