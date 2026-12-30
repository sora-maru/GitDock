package io.github.soramaru.gitdock.data.discovery

import android.content.Context
import android.util.AtomicFile
import io.github.soramaru.gitdock.data.download.MirrorUrlBuilder
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.remote.consume
import io.github.soramaru.gitdock.data.remote.gitDockJson
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun parseKnownAppsCatalog(raw: String): List<KnownApp> {
    val rows = gitDockJson.decodeFromString<List<KnownApp>>(raw)
    require(rows.size >= 80) { "映射库条目不足，未替换现有映射库" }
    val packages = mutableSetOf<String>()
    require(rows.all { row ->
        val coordinates = GitHubUrlParser.parse("${row.owner}/${row.repo}")
        row.displayName.isNotBlank() && coordinates != null && coordinates.owner == row.owner && coordinates.repo == row.repo &&
            (row.aliases + row.packageName).all { androidPackagePattern.matches(it) && packages.add(it) }
    }) { "映射库包含无效或重复条目，未替换现有映射库" }
    return rows
}

class KnownAppsCatalogStore(context: Context, private val http: OkHttpClient) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "catalog")
    private val updated = AtomicFile(File(directory, "known_apps.json"))
    private val lock = Mutex()
    private var catalog: Map<String, KnownApp>? = null
    private val mutableCount = MutableStateFlow<Int?>(null)
    val count = mutableCount.asStateFlow()

    internal suspend fun entries(): Map<String, KnownApp> = withContext(Dispatchers.IO) {
        lock.withLock {
            catalog ?: run {
                val rows = runCatching { parseKnownAppsCatalog(updated.readFully().toString(Charsets.UTF_8)) }.getOrNull()
                    ?: app.assets.open("known_apps.json").bufferedReader().use { parseKnownAppsCatalog(it.readText()) }
                publish(rows)
            }
        }
    }

    suspend fun refreshRemoteCatalog(settings: UserPreferences): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val original = "https://raw.githubusercontent.com/sora-maru/GitDock/main/app/src/main/assets/known_apps.json"
            val url = MirrorUrlBuilder.build(original, settings.downloadSourceId, settings.customMirrorPrefix)
            val request = Request.Builder().url(url).header("User-Agent", "GitDock-Android").build()
            val raw = http.newCall(request).consume { response ->
                check(response.isSuccessful) { "映射库下载失败（HTTP ${response.code}）" }
                val limit = 1024L * 1024
                val bytes = response.peekBody(limit + 1).bytes()
                require(bytes.size <= limit) { "映射库文件过大" }
                bytes
            }
            val rows = parseKnownAppsCatalog(raw.toString(Charsets.UTF_8))
            check(directory.isDirectory || directory.mkdirs()) { "无法创建映射库目录" }
            val output = updated.startWrite()
            try {
                output.write(raw)
                updated.finishWrite(output)
            } catch (failure: Exception) {
                updated.failWrite(output)
                throw failure
            }
            publish(rows)
            rows.size
        }
    }

    private fun publish(rows: List<KnownApp>): Map<String, KnownApp> = buildMap<String, KnownApp> {
        rows.forEach { row ->
            put(row.packageName, row)
            row.aliases.forEach { put(it, row) }
        }
    }.also {
        catalog = it
        mutableCount.value = rows.size
    }
}
