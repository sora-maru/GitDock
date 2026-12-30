package io.github.soramaru.gitdock.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private val Context.gitDockPreferences by preferencesDataStore(name = "gitdock_preferences")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val githubToken: String = "",
    val downloadSourceId: String = "direct",
    val customMirrorPrefix: String = "",
    val autoScanOnLaunch: Boolean = true,
    val autoCheckOnLaunch: Boolean = true,
    val enableOnlineCatalogMatch: Boolean = true,
    val lastScanAt: Long = 0L,
    val autoMirrorFallback: Boolean = true,
)

class UserPreferencesRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val encryptToken: (String) -> String = TokenCipher::encrypt,
) {
    constructor(context: Context) : this(context.applicationContext.gitDockPreferences)

    private val theme = stringPreferencesKey("theme_mode")
    private val dynamicKey = booleanPreferencesKey("dynamic_color")
    private val token = stringPreferencesKey("github_token")
    private val downloadSource = stringPreferencesKey("download_source")
    private val customMirror = stringPreferencesKey("custom_mirror")
    private val autoScan = booleanPreferencesKey("auto_scan")
    private val autoCheck = booleanPreferencesKey("auto_check")
    private val online = booleanPreferencesKey("online_catalog")
    private val scanAt = longPreferencesKey("last_scan_at")
    private val mirrorFallback = booleanPreferencesKey("auto_mirror_fallback")

    val values = store.data.catch { failure ->
        if (failure is IOException) emit(emptyPreferences()) else throw failure
    }.map { values ->
        UserPreferences(
            themeMode = ThemeMode.entries.firstOrNull { it.name == values[theme] } ?: ThemeMode.SYSTEM,
            dynamicColor = values[dynamicKey] ?: true,
            githubToken = TokenCipher.decrypt(values[token].orEmpty()),
            downloadSourceId = values[downloadSource] ?: "direct",
            customMirrorPrefix = values[customMirror].orEmpty(),
            autoScanOnLaunch = values[autoScan] ?: true,
            autoCheckOnLaunch = values[autoCheck] ?: true,
            enableOnlineCatalogMatch = values[online] ?: true,
            lastScanAt = values[scanAt] ?: 0L,
            autoMirrorFallback = values[mirrorFallback] ?: true,
        )
    }.flowOn(Dispatchers.IO)

    private suspend fun edit(change: (MutablePreferences) -> Unit) {
        store.edit { change(it) }
    }

    suspend fun migrateLegacyTokenIfNeeded() {
        try {
            edit { values ->
                val storedToken = values[token].orEmpty()
                if (TokenCipher.isLegacy(storedToken)) values[token] = encryptToken(storedToken)
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            return
        }
    }

    private suspend fun <T> write(key: Preferences.Key<T>, value: T) = edit { it[key] = value }
    suspend fun setTheme(value: ThemeMode) = write(theme, value.name)
    suspend fun setDynamicColor(value: Boolean) = write(dynamicKey, value)
    suspend fun setToken(value: String) = edit { it[token] = encryptToken(value.trim()) }
    suspend fun setDownloadSource(id: String, prefix: String? = null) {
        edit { values ->
            values[downloadSource] = id
            if (prefix != null) values[customMirror] = prefix.trim()
        }
    }
    suspend fun setAutoMirrorFallback(value: Boolean) = write(mirrorFallback, value)
    suspend fun setAutoScan(value: Boolean) = write(autoScan, value)
    suspend fun setAutoCheck(value: Boolean) = write(autoCheck, value)
    suspend fun setOnlineCatalog(value: Boolean) = write(online, value)
    suspend fun setLastScanAt(value: Long) = write(scanAt, value)

    internal suspend fun restoreSettings(settings: UserPreferences) = edit { values ->
        values[theme] = settings.themeMode.name
        values[dynamicKey] = settings.dynamicColor
        values[downloadSource] = settings.downloadSourceId
        values[customMirror] = settings.customMirrorPrefix
        values[mirrorFallback] = settings.autoMirrorFallback
        values[autoScan] = settings.autoScanOnLaunch
        values[autoCheck] = settings.autoCheckOnLaunch
        values[online] = settings.enableOnlineCatalogMatch
    }
}
