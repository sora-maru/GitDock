package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.DeepDiscoveryResolver
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.local.ApkScanCacheDao
import io.github.soramaru.gitdock.data.local.ApkScanCacheEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class DeepDiscoveryResolverTest {
    private val server = MockWebServer()
    private lateinit var resolver: DeepDiscoveryResolver
    private val apk = File.createTempFile("discovery", ".apk")
    private val app = InstalledAppInfo("com.nico.big_smallweekcalendar", "日历", "1", 1, apk.path, 123L)
    private val settings = UserPreferences()
    private val calendar = "sora-maru/big_small_week_calendar"
    private val cache = object : ApkScanCacheDao {
        var entry: ApkScanCacheEntity? = null
        override suspend fun get(packageName: String) = entry?.takeIf { it.packageName == packageName }
        override suspend fun save(item: ApkScanCacheEntity) { entry = item }
    }

    @Before fun start() {
        server.start()
        val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        resolver = DeepDiscoveryResolver(GitHubApiClient(http, server.url("/")), cache)
    }

    @After fun stop() {
        server.shutdown()
        apk.delete()
    }

    private fun writeApk(links: String) {
        ZipOutputStream(apk.outputStream()).use { output ->
            output.putNextEntry(ZipEntry("classes.dex"))
            output.write(links.toByteArray())
            output.closeEntry()
        }
    }

    private fun release(list: Boolean = false) {
        val json = """{"id":1,"tag_name":"1","assets":[{"name":"app.APK","browser_download_url":"https://example.org/app.apk"}]}"""
        server.enqueue(MockResponse().setBody(if (list) "[$json]" else json))
    }

    @Test fun verifiedApiIsAutomaticAndUnchangedPackageReusesScanAndProbe() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest")
        release()
        val result = resolver.resolve(listOf(app), settings).single()
        assertTrue(result.automatic)
        assertEquals(calendar, result.candidates.single().repoKey)
        assertEquals(123L, cache.entry?.apkLastModified)
        writeApk("no links")
        assertTrue(resolver.resolve(listOf(app), settings).single().automatic)
        assertEquals(1, server.requestCount)
        assertTrue(resolver.resolve(listOf(app.copy(lastUpdateTime = 124)), settings).single().candidates.isEmpty())
    }

    @Test fun multipleValidReleasesAndOrdinaryLinksRequireConfirmation() = runBlocking {
        writeApk("https://github.com/team/one/releases https://github.com/team/two/releases/latest https://github.com/team/three")
        release()
        release()
        val result = resolver.resolve(listOf(app), settings).single()
        assertFalse(result.automatic)
        assertEquals(setOf("team/one", "team/two"), result.candidates.map { it.repoKey }.toSet())
        assertEquals(2, server.requestCount)
        writeApk("https://github.com/team/one")
        assertFalse(resolver.resolve(listOf(app.copy(lastUpdateTime = 456)), settings).single().automatic)
    }

    @Test fun githubPackageFallsBackOn404AndRequiresApk() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        release(list = true)
        val options = settings.copy(enableApkDeepScan = false)
        val result = resolver.resolve(listOf(app.copy(packageName = "io.github.maker.SecretRec")), options).single()
        assertTrue(result.automatic)
        assertEquals("maker/secretrec", result.candidates.single().repoKey)
        assertEquals("/repos/maker/SecretRec/releases/latest", server.takeRequest().path)
        assertEquals("/repos/maker/SecretRec/releases?per_page=1", server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""{"id":1,"tag_name":"v1","assets":[]}"""))
        assertTrue(resolver.resolve(listOf(app.copy(packageName = "com.github.maker.other")), options).single().candidates.isEmpty())
        assertNull(cache.entry)
    }

    @Test fun matchesNormalizedPrivateRepositoryAndRequiresReviewForPartialName() = runBlocking {
        val options = settings.copy(enableApkDeepScan = false, githubToken = "sample")
        val account = """[{"name":"big_small_week_calendar","owner":{"login":"sora-maru"},"private":true}]"""
        server.enqueue(MockResponse().setBody(account))
        release()
        val result = resolver.resolve(listOf(app), options).single()
        assertTrue(result.automatic)
        assertEquals(calendar, result.candidates.single().repoKey)
        val request = server.takeRequest()
        assertEquals("/user/repos", request.requestUrl?.encodedPath)
        assertEquals("owner,collaborator", request.requestUrl?.queryParameter("affiliation"))
        assertEquals("Bearer sample", request.getHeader("Authorization"))
        server.enqueue(MockResponse().setBody(account))
        val partial = resolver.resolve(listOf(app.copy(packageName = "com.nico.calendar")), options).single()
        assertFalse(partial.automatic)
        assertEquals(calendar, partial.candidates.single().repoKey)
    }

    @Test fun rateLimitDoesNotTurnAmbiguityIntoAutomaticMatch() = runBlocking {
        writeApk("https://github.com/team/one/releases https://github.com/team/two/releases")
        release()
        server.enqueue(MockResponse().setResponseCode(429))
        val result = resolver.resolve(listOf(app), settings).single()
        assertFalse(result.automatic)
        assertTrue(result.incomplete)
        assertEquals(1, result.candidates.size)
    }
}
