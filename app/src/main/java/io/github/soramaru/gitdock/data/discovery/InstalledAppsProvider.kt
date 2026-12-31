package io.github.soramaru.gitdock.data.discovery

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import io.github.soramaru.gitdock.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String?,
    val versionCode: Long,
    val sourceDir: String? = null,
    val lastUpdateTime: Long = 0L,
)

class InstalledAppsProvider(context: Context) {
    private val packages = context.applicationContext.packageManager

    suspend fun lookupInstalled(packageName: String): InstalledAppInfo? = versions(setOf(packageName))[packageName]

    @Suppress("DEPRECATION")
    suspend fun versions(names: Set<String>): Map<String, InstalledAppInfo> = withContext(Dispatchers.IO) {
        names.mapNotNull { name ->
            if (name == BuildConfig.APPLICATION_ID) {
                return@mapNotNull name to InstalledAppInfo(name, "GitDock", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
            }
            try {
                val info = if (Build.VERSION.SDK_INT >= 33) {
                    packages.getPackageInfo(name, PackageManager.PackageInfoFlags.of(0))
                } else packages.getPackageInfo(name, 0)
                name to InstalledAppInfo(name, name, info.versionName, PackageInfoCompat.getLongVersionCode(info),
                    info.applicationInfo?.sourceDir, info.lastUpdateTime)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }.toMap()
    }

    @Suppress("DEPRECATION")
    suspend fun list(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val installed: List<PackageInfo> = if (Build.VERSION.SDK_INT >= 33) {
            packages.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else packages.getInstalledPackages(0)
        installed.mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            if (info.packageName == BuildConfig.APPLICATION_ID || app.flags and systemFlags != 0) {
                return@mapNotNull null
            }
            InstalledAppInfo(info.packageName, app.loadLabel(packages).toString(), info.versionName,
                PackageInfoCompat.getLongVersionCode(info), app.sourceDir, info.lastUpdateTime)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.appName })
    }
}
