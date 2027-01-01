package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.ApkGithubExtractor
import io.github.soramaru.gitdock.data.discovery.ApkSignalType
import io.github.soramaru.gitdock.data.discovery.DeepDiscoveryResolver
import io.github.soramaru.gitdock.data.discovery.InstalledAppInfo
import io.github.soramaru.gitdock.data.discovery.verifiedFor
import io.github.soramaru.gitdock.data.local.ApkScanCacheDao
import io.github.soramaru.gitdock.data.local.ApkScanCacheEntity
import io.github.soramaru.gitdock.data.preferences.UserPreferences
import io.github.soramaru.gitdock.data.remote.AnonymousDiscoveryBudget
import io.github.soramaru.gitdock.data.remote.GitHubApiClient
import io.github.soramaru.gitdock.data.remote.gitDockJson
import io.github.soramaru.gitdock.data.repository.failureMessage
import io.github.soramaru.gitdock.data.repository.matchOnlineRemainder
import io.github.soramaru.gitdock.data.repository.preservePendingCandidates
import io.github.soramaru.gitdock.domain.RepoCoordinates
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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
    private val app = InstalledAppInfo("com.nico.big_smallweekcalendar", "大小周日历", "1", 1, apk.path, 123L)
    private val settings = UserPreferences()
    private val calendar = "sora-maru/big_small_week_calendar"
    private val cache = object : ApkScanCacheDao {
        val entries = ConcurrentHashMap<String, ApkScanCacheEntity>()
        val entry get() = entries[app.packageName]
        override suspend fun get(packageName: String) = entries[packageName]
        override suspend fun save(item: ApkScanCacheEntity) { entries[item.packageName] = item }
        override suspend fun setVerification(name: String, modified: Long, verified: Long) {
            get(name)?.takeIf { it.apkLastModified == modified }?.let { save(it.copy(verifiedLastModified = verified)) }
        }
        override suspend fun invalidateVerification() { entries.replaceAll { _, item -> item.copy(verifiedLastModified = 0L) } }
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

    private fun release(list: Boolean = false, prerelease: Boolean = false) {
        val json = """{"id":1,"tag_name":"1","prerelease":$prerelease,"assets":[{"name":"app.APK","browser_download_url":"https://example.org/app.apk"}]}"""
        server.enqueue(MockResponse().setBody(if (list) "[$json]" else json))
    }

    @Test fun verifiedApiIsAutomaticAndUnchangedPackageReusesScanAndProbe() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest")
        release()
        val result = resolver.resolve(listOf(app), settings).single()
        assertTrue(result.automatic)
        assertEquals("1", result.automaticProbe?.release?.tagName)
        assertEquals(calendar, result.candidates.single().repoKey)
        assertEquals(123L, cache.entry?.apkLastModified)
        writeApk("no links")
        assertTrue(resolver.resolve(listOf(app), settings).single().automatic)
        assertEquals(1, server.requestCount)
        assertTrue(resolver.resolve(listOf(app.copy(lastUpdateTime = 124)), settings).single().candidates.isEmpty())
    }

    @Test fun anonymousDiscoverySkipsFifteenUnrelatedLinksAndFindsCalendarLastInAlphabet() = runBlocking {
        var attempts = ""
        val budget = AnonymousDiscoveryBudget(persist = { attempts = it })
        val api = GitHubApiClient(OkHttpClient(), server.url("/"), budget)
        val commercial = List(15) { index ->
            val other = app.copy(packageName = "com.vendor.product$index", appName = "App $index", sourceDir = null)
            val signals = ApkGithubExtractor.extractCandidatesFromBytes(
                "https://github.com/dependency/library$index".toByteArray(), other.packageName, other.appName)
            assertEquals(ApkSignalType.REPO_LINK, signals.single().signalType)
            assertEquals(45, signals.single().score)
            cache.save(ApkScanCacheEntity(other.packageName, other.lastUpdateTime, gitDockJson.encodeToString(signals)))
            other
        }.sortedBy { it.appName }
        writeApk("https://api.github.com/repos/$calendar/releases/latest")
        release()
        val results = DeepDiscoveryResolver(api, cache).resolve(commercial + app, settings)
        val match = results.single { it.automatic }
        assertEquals(app, match.app)
        assertEquals(calendar, match.candidates.single().repoKey)
        assertEquals(98, match.candidates.single().confidence)
        assertEquals(15, results.count { !it.incomplete && it.candidates.isEmpty() })
        assertEquals(1, server.requestCount)
        assertEquals("/repos/$calendar/releases/latest", server.takeRequest().path)
        assertEquals(1, attempts.split(',').count { it.isNotBlank() })
    }

    @Test fun strongestAppIsSavedBeforeLowerScoredProbesBegin() = runBlocking {
        val other = app.copy(packageName = "io.github.maker.Other", appName = "Alpha", sourceDir = null)
        writeApk("https://api.github.com/repos/$calendar/releases/latest https://github.com/vendor/library")
        release()
        release()
        val saved = mutableListOf<String>()
        resolver.resolve(listOf(other, app), settings, onVerifying = {
            assertNotNull(cache.entry)
            assertEquals(0, server.requestCount)
        }, onResults = { batch ->
            saved.add(batch.single().app.packageName)
            assertEquals(saved.size, server.requestCount)
        })
        assertEquals(listOf(app.packageName, other.packageName), saved)
        assertEquals("/repos/$calendar/releases/latest", server.takeRequest().path)
        assertEquals("/repos/maker/Other/releases/latest", server.takeRequest().path)
    }

    @Test fun weakLinksRemainAvailableToManualAndAuthenticatedScans() = runBlocking {
        writeApk("https://github.com/team/one https://github.com/team/two https://github.com/team/three")
        val skipped = resolver.resolve(listOf(app), settings).single()
        assertFalse(skipped.incomplete)
        assertTrue(skipped.candidates.isEmpty())
        assertEquals(0, server.requestCount)
        repeat(3) { release() }
        val manual = resolver.resolve(listOf(app), settings, force = true).single()
        assertEquals(3, manual.candidates.size)
        assertFalse(manual.automatic)
        repeat(2) {
            release()
            server.enqueue(MockResponse().setBody("""{"name":"repo","owner":{"login":"team"}}"""))
        }
        val authenticated = settings.copy(githubToken = "sample", enableUserRepoMatch = false)
        assertEquals(2, resolver.resolve(listOf(app), authenticated).single().candidates.size)
        assertEquals(7, server.requestCount)
    }

    @Test fun anonymousWeakLinkSkipKeepsManualCandidateOutOfOnlineLookup() = runBlocking {
        writeApk("https://github.com/team/library")
        val background = resolver.resolve(listOf(app), settings).single()
        release()
        val manual = resolver.resolve(listOf(app), settings, force = true).single()
        val pending = manual.candidates.single()
        assertEquals(app.lastUpdateTime, pending.apkLastModified)
        assertFalse(manual.skippedWeakLinks)
        assertTrue(background.skippedWeakLinks)
        assertTrue(background.preservePendingCandidates(manual = false))
        assertFalse(background.preservePendingCandidates(manual = true))
        assertFalse(background.copy(skippedWeakLinks = false).preservePendingCandidates(manual = false))
        matchOnlineRemainder(listOf(background), setOf(pending.packageName),
            lookup = { error("已有同版手动候选，不应查询在线索引") },
            save = { error("不应覆盖手动候选") })
        assertEquals(1, server.requestCount)
    }

    @Test fun offlineManualScanRetainsExtractedCoordinatesAndDiagnosis() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest")
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        val result = DeepDiscoveryResolver(GitHubApiClient(offline, server.url("/")), cache)
            .resolve(listOf(app), settings, force = true).single()
        assertTrue(result.incomplete)
        assertEquals(RepoCoordinates("sora-maru", "big_small_week_calendar"), result.extractedHint)
        assertEquals("在 APK 中发现 $calendar，但连接 GitHub API 失败/受限，请检查网络或配置 Token 后重试，也可直接手动绑定",
            result.failureMessage())
    }

    @Test fun multipleValidReleasesRequireConfirmationAndUnrelatedLinkIsSkipped() = runBlocking {
        writeApk("https://github.com/team/one/releases https://github.com/team/two/releases/latest https://github.com/team/three")
        release()
        release()
        val result = resolver.resolve(listOf(app), settings).single()
        assertFalse(result.automatic)
        assertFalse(result.incomplete)
        assertEquals(setOf("team/one", "team/two"), result.candidates.map { it.repoKey }.toSet())
        assertEquals(2, server.requestCount)
        writeApk("https://github.com/team/one")
        assertFalse(resolver.resolve(listOf(app.copy(lastUpdateTime = 456)), settings).single().automatic)
    }

    @Test fun unrelatedShizukuReleaseNeedsReviewEvenWithApkAsset() = runBlocking {
        writeApk("https://github.com/RikkaApps/Shizuku/releases/latest")
        release()
        val result = resolver.resolve(listOf(app), settings).single()
        assertFalse(result.automatic)
        assertEquals("rikkaapps/shizuku", result.candidates.single().repoKey)
    }

    @Test fun unverifiedThirdCompetitorPreventsAutomaticBinding() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest https://github.com/team/one/releases https://github.com/team/two/releases")
        release()
        server.enqueue(MockResponse().setBody("""{"id":2,"tag_name":"v2"}"""))
        val result = resolver.resolve(listOf(app), settings).single()
        assertEquals(calendar, result.candidates.single().repoKey)
        assertTrue(result.incomplete)
        assertFalse(result.automatic)
        assertEquals(2, server.requestCount)
    }

    @Test fun ignoresOnlyTheSpecificPackageAndRepositoryBeforeRanking() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest https://github.com/team/one/releases")
        val skipped = setOf(app.packageName to calendar)
        release()
        val result = resolver.resolve(listOf(app), settings, ignored = skipped).single()
        assertEquals("team/one", result.candidates.single().repoKey)
        assertFalse(result.automatic)
        assertEquals("/repos/team/one/releases/latest", server.takeRequest().path)
        assertFalse(resolver.resolve(listOf(app.copy(lastUpdateTime = 222)), settings, ignored = skipped).single().automatic)
        release()
        val other = app.copy(packageName = "com.other.calendar")
        val otherResult = resolver.resolve(listOf(other), settings, ignored = skipped).single()
        assertTrue(otherResult.candidates.any { it.repoKey == calendar })
    }

    @Test fun extractionAloneIsNotVerificationAndFailedProbeCanRetry() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest")
        server.enqueue(MockResponse().setResponseCode(500))
        assertTrue(resolver.resolve(listOf(app), settings).single().incomplete)
        val entry = requireNotNull(cache.entry)
        assertFalse(entry.verifiedFor(app))
        cache.setVerification(app.packageName, app.lastUpdateTime, app.lastUpdateTime)
        val verified = requireNotNull(cache.entry)
        assertTrue(verified.verifiedFor(app))
        assertFalse(verified.verifiedFor(app.copy(lastUpdateTime = 500)))
        writeApk("no longer readable")
        release()
        assertTrue(resolver.resolve(listOf(app), settings).single().automatic)
        assertEquals(2, server.requestCount)
    }

    @Test fun prereleaseOnlyIsNeverAddedAsStable() = runBlocking {
        writeApk("https://api.github.com/repos/$calendar/releases/latest")
        server.enqueue(MockResponse().setResponseCode(404))
        release(list = true, prerelease = true)
        val result = resolver.resolve(listOf(app), settings).single()
        assertFalse(result.automatic)
        assertTrue(result.candidates.single().includePrerelease)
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
        assertTrue(result.candidates.single().isPrivate)
        assertEquals(calendar, result.candidates.single().repoKey)
        val request = server.takeRequest()
        assertEquals("/user/repos", request.requestUrl?.encodedPath)
        assertEquals("owner,collaborator", request.requestUrl?.queryParameter("affiliation"))
        assertEquals("Bearer sample", request.getHeader("Authorization"))
        server.enqueue(MockResponse().setBody(account))
        val partial = resolver.resolve(listOf(app.copy(packageName = "com.nico.calendar")), options).single()
        assertFalse(partial.automatic)
        assertTrue(partial.candidates.single().isPrivate)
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
