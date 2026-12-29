package io.github.soramaru.gitdock.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import io.github.soramaru.gitdock.data.preferences.ThemeMode
import io.github.soramaru.gitdock.data.preferences.UserPreferences

private val Light = lightColorScheme(
    primary = Color(0xFF006782), onPrimary = Color.White,
    primaryContainer = Color(0xFFB9EBFB), onPrimaryContainer = Color(0xFF001F29),
    secondary = Color(0xFF35665F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFC1EEE3), onSecondaryContainer = Color(0xFF00201C),
    tertiary = Color(0xFF4C5D88), tertiaryContainer = Color(0xFFDBE2FF), onTertiaryContainer = Color(0xFF071943),
    background = Color(0xFFF5FAFC), onBackground = Color(0xFF172126),
    surface = Color(0xFFF5FAFC), onSurface = Color(0xFF172126),
    surfaceVariant = Color(0xFFDBE5EA), onSurfaceVariant = Color(0xFF3E484D),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEFF5F8),
    surfaceContainer = Color(0xFFE9F0F4), surfaceContainerHigh = Color(0xFFE3EBEF), surfaceContainerHighest = Color(0xFFDCE6EA),
    outline = Color(0xFF6C797F), outlineVariant = Color(0xFFBAC9D0),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF87D1EC), onPrimary = Color(0xFF003545),
    primaryContainer = Color(0xFF004D64), onPrimaryContainer = Color(0xFFB9EBFB),
    secondary = Color(0xFFA5D3C9), onSecondary = Color(0xFF07372F),
    secondaryContainer = Color(0xFF1E4D46), onSecondaryContainer = Color(0xFFC1EEE3),
    tertiary = Color(0xFFB5C6FA), tertiaryContainer = Color(0xFF35456C), onTertiaryContainer = Color(0xFFDBE2FF),
    background = Color(0xFF10191E), onBackground = Color(0xFFDEE7EC),
    surface = Color(0xFF10191E), onSurface = Color(0xFFDEE7EC),
    surfaceVariant = Color(0xFF3E484D), onSurfaceVariant = Color(0xFFBDC9CE),
    surfaceContainerLowest = Color(0xFF0A1418), surfaceContainerLow = Color(0xFF162127),
    surfaceContainer = Color(0xFF1A252C), surfaceContainerHigh = Color(0xFF253039), surfaceContainerHighest = Color(0xFF303B43),
    outline = Color(0xFF87939A), outlineVariant = Color(0xFF3E484D),
)

@Composable
fun GitDockTheme(preferences: UserPreferences, content: @Composable () -> Unit) {
    val dark = when (preferences.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        preferences.dynamicColor && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = colors, content = content)
}
