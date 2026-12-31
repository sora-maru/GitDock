package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.backup.BackupIgnored
import io.github.soramaru.gitdock.data.backup.BackupPreferences
import io.github.soramaru.gitdock.data.backup.BackupRepo
import io.github.soramaru.gitdock.data.backup.GitDockBackup
import io.github.soramaru.gitdock.data.backup.ImportSummary
import io.github.soramaru.gitdock.data.backup.encodeBackup
import io.github.soramaru.gitdock.data.backup.mergeIdentity
import io.github.soramaru.gitdock.data.backup.parseImportJson
import io.github.soramaru.gitdock.data.backup.restorePreferences
import io.github.soramaru.gitdock.data.local.RepoSource
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity
import io.github.soramaru.gitdock.data.preferences.ThemeMode
import io.github.soramaru.gitdock.data.preferences.InstallMode
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupManagerTest {
    private val committed = ImportSummary(2, 1, 4, 3, false)

    @Test fun reportsCommittedRoomChangesWhenPreferencesFail() = runBlocking {
        val result = committed.restorePreferences(BackupPreferences()) { throw IOException("write failed") }
        assertEquals(committed.copy(preferencesError = "部分偏好设置未恢复"), result)
        assertFalse(result.preferencesApplied)
    }

    @Test fun reportsSuccessfulOrAbsentPreferencesAndPropagatesCancellation() = runBlocking {
        val preferences = BackupPreferences(autoMirrorFallback = false)
        val success = committed.restorePreferences(preferences) { assertFalse(it.autoMirrorFallback) }
        assertEquals(committed.copy(preferencesApplied = true), success)
        assertEquals(committed, committed.restorePreferences(null) { fail("Missing settings must not be written") })
        val cancelled = runCatching { committed.restorePreferences(preferences) { throw CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }

    @Test fun roundTripsNativeBackupWithIgnoredReposAndNonSensitiveSettings() {
        val settings = UserPreferences(themeMode = ThemeMode.DARK, dynamicColor = false, githubToken = "sample-private-token",
            downloadSourceId = "custom", customMirrorPrefix = "https://example.org/{url}", autoMirrorFallback = false,
            autoScanOnLaunch = false, autoCheckOnLaunch = false, enableOnlineCatalogMatch = false, lastScanAt = 321,
            enableApkDeepScan = false, enableUserRepoMatch = false,
            backgroundCheckIntervalHours = 12, backgroundCheckWifiOnly = false, installMode = InstallMode.SHIZUKU,
            lastNotifiedUpdatesSignature = "example/project=v1")
        val backup = GitDockBackup(exportedAt = 123, repos = listOf(
            BackupRepo("example", "project", "应用", "app.example", "app.original", RepoSource.AUTO_SCAN,
                includePrerelease = true, autoLink = false, customDisplayName = true, isPrivate = true),
        ), ignored = listOf(BackupIgnored("app.ignored", "example/ignored", "已忽略", 456)),
            preferences = BackupPreferences.from(settings))
        val json = encodeBackup(backup)
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertFalse(json.contains(settings.githubToken))
        assertFalse(json.contains("githubToken", ignoreCase = true))
        assertFalse(json.contains("lastScanAt"))
        assertTrue(json.contains("enableApkDeepScan"))
        assertTrue(json.contains("enableUserRepoMatch"))
        val decoded = parseImportJson(json)
        assertEquals(backup, decoded.backup)
        assertEquals(0, decoded.skippedNonGitHub)
        assertTrue(decoded.isNative)
        assertFalse(json.contains("lastNotifiedUpdatesSignature"))
        assertEquals(settings.copy(githubToken = "", lastScanAt = 0, lastNotifiedUpdatesSignature = ""), decoded.backup.preferences?.toSettings())
    }

    @Test fun oldV1SettingsDefaultToManualChecksAndSystemInstallation() {
        val raw = """{"schemaVersion":1,"exportedAt":1,"repos":[],"preferences":{"dynamicColor":false}}"""
        val settings = requireNotNull(parseImportJson(raw).backup.preferences).toSettings()
        assertEquals(0, settings.backgroundCheckIntervalHours)
        assertTrue(settings.backgroundCheckWifiOnly)
        assertTrue(settings.enableApkDeepScan)
        assertTrue(settings.enableUserRepoMatch)
        assertEquals(InstallMode.SYSTEM, settings.installMode)
        assertFalse(settings.dynamicColor)
        assertThrows(IllegalStateException::class.java) {
            parseImportJson(raw.replace("dynamicColor\":false", "backgroundCheckIntervalHours\":5"))
        }
    }

    @Test fun legacyAndObtainiumImportsCannotOverwriteCustomNameOrDowngradePrivacy() {
        val current = TrackedRepoEntity("team/app", "team", "app", "本地名称", source = RepoSource.MANUAL,
            customDisplayName = true, isPrivate = true)
        val old = """{"schemaVersion":1,"exportedAt":1,"repos":[{"owner":"team","repo":"app","displayName":"Old"}]}"""
        val obtainium = """{"apps":[{"url":"https://github.com/team/app","name":"Imported"}]}"""
        listOf(old, obtainium).forEach { raw ->
            val imported = parseImportJson(raw).backup.repos.single()
            assertEquals(current, current.mergeIdentity(imported))
            val explicit = imported.copy(displayName = "自定义", customDisplayName = true)
            assertEquals("自定义", current.mergeIdentity(explicit).displayName)
        }
    }

    @Test fun parsesObtainiumAndCountsSkippedEntries() {
        val result = parseImportJson("""
            {"apps":[
              {"url":"https://github.com/Example/Project/releases/latest","id":"app.project","name":"Project App"},
              {"url":"https://github.com/Example/Second.git","id":"invalid-id"},
              {"url":"https://gitlab.com/example/project","name":"GitLab"},
              {"url":"https://github.com.evil.test/example/project"},
              {"url":"owner/not-a-url"}
            ]}
        """)
        assertFalse(result.isNative)
        assertEquals(3, result.skippedNonGitHub)
        assertEquals(listOf(BackupRepo("Example", "Project", "Project App", "app.project"),
            BackupRepo("Example", "Second", "Second")), result.backup.repos)
        assertNull(result.backup.preferences)
        assertTrue(result.backup.ignored.isEmpty())
    }

    @Test fun ignoresInjectedTokenAndRejectsInvalidSchemaAndRepository() {
        val parsed = parseImportJson("""{"schemaVersion":1,"exportedAt":5,"repos":[],"preferences":{"githubToken":"not-imported"}}""")
        assertEquals("", parsed.backup.preferences?.toSettings()?.githubToken)
        assertThrows(IllegalStateException::class.java) { parseImportJson("""{"schemaVersion":2,"repos":[]}""") }
        assertThrows(IllegalStateException::class.java) {
            parseImportJson("""{"schemaVersion":1,"exportedAt":5,"repos":[{"owner":"bad/user","repo":"example","displayName":"Bad"}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) { parseImportJson("{ invalid json") }
    }
}
