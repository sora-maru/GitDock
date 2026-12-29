package io.github.soramaru.gitdock

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.soramaru.gitdock.ui.GitDockViewModel
import io.github.soramaru.gitdock.ui.screens.apps.AppsScreen
import io.github.soramaru.gitdock.ui.screens.detail.RepoDetailScreen
import io.github.soramaru.gitdock.ui.screens.downloads.DownloadsScreen
import io.github.soramaru.gitdock.ui.screens.settings.SettingsScreen
import io.github.soramaru.gitdock.ui.theme.GitDockTheme

class MainActivity : ComponentActivity() {
    private val model by viewModels<GitDockViewModel> { GitDockViewModel.factory((application as GitDockApplication).container) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshInstalledVersions() }
            val preferences by model.preferences.collectAsStateWithLifecycle()
            GitDockTheme(preferences) {
                val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
                val view = LocalView.current
                SideEffect {
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = light
                        isAppearanceLightNavigationBars = light
                    }
                }
                GitDockRoot(model)
            }
        }
    }
}

private enum class DockTab(val route: String, val label: String, val icon: ImageVector) {
    APPS("apps", "应用", Icons.Default.Apps),
    DOWNLOADS("downloads", "下载", Icons.Default.Download),
    SETTINGS("settings", "设置", Icons.Default.Settings),
}

@Composable
private fun GitDockRoot(model: GitDockViewModel) {
    val navigation = rememberNavController()
    val current by navigation.currentBackStackEntryAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model) {
        model.notices.collect { event ->
            val action = snackbar.showSnackbar(event.message, if (event.undo == null) null else "撤销", duration = SnackbarDuration.Short)
            if (action == SnackbarResult.ActionPerformed && event.undo != null) model.undo(event.undo)
        }
    }
    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0), snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
        if (current?.destination?.route != "detail/{key}") {
            NavigationBar {
                DockTab.entries.forEach { tab ->
                    NavigationBarItem(selected = current?.destination?.route == tab.route, onClick = {
                        navigation.navigate(tab.route) {
                            popUpTo(navigation.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }, icon = { Icon(tab.icon, null) }, label = { Text(tab.label) })
                }
            }
        }
    }) { padding ->
        NavHost(navigation, startDestination = DockTab.APPS.route, modifier = Modifier.padding(padding).consumeWindowInsets(padding)) {
            composable(DockTab.APPS.route) { AppsScreen(model, onOpen = { navigation.navigate("detail/${Uri.encode(it)}") }) }
            composable(DockTab.DOWNLOADS.route) { DownloadsScreen(model) }
            composable(DockTab.SETTINGS.route) { SettingsScreen(model) }
            composable("detail/{key}") { entry ->
                RepoDetailScreen(requireNotNull(entry.arguments?.getString("key")), model, { navigation.popBackStack() }, Modifier.navigationBarsPadding())
            }
        }
    }
}
