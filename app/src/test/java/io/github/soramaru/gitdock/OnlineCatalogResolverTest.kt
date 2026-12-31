package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.ONLINE_LOOKUP_TTL_MS
import io.github.soramaru.gitdock.data.discovery.OnlineCatalogResolver
import io.github.soramaru.gitdock.data.discovery.parseFDroidYaml
import io.github.soramaru.gitdock.data.discovery.parseIzzyOnDroidHtml
import io.github.soramaru.gitdock.data.local.OnlineLookupCacheDao
import io.github.soramaru.gitdock.data.local.OnlineLookupCacheEntity
import io.github.soramaru.gitdock.domain.RepoCoordinates
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class OnlineCatalogResolverTest {
    private val expected = RepoCoordinates("example", "project")
    private val sourceLink = "<a class='paddedlink' href='https://github.com/example/project'>Source</a>"

    private fun izzyPage(id: String, links: String = sourceLink) = """
        <div id="appdetails">
          <div id="keydata"><table><tr><td><b>AppID:</b></td><td>$id</td></tr></table></div>
          <div class="package"><center>$links</center></div>
        </div>
    """.trimIndent()

    @Test fun fdroidUsesTopLevelSourceFieldsOnly() {
        assertEquals(expected, parseFDroidYaml("""
            Website: https://github.com/other/website
            SourceCode: 'https://github.com/example/project' # upstream
            Repo: https://github.com/other/fork.git
        """.trimIndent()))
        assertEquals(expected, parseFDroidYaml("SourceCode: https://gitlab.com/other/project\nRepo: https://github.com/example/project.git"))
        assertNull(parseFDroidYaml("Donate: https://github.com/other/project\n  Repo: https://github.com/other/project"))
        assertNull(parseFDroidYaml("SourceCode: https://github.com.evil.test/example/project"))
    }

    @Test fun izzyOnlyAcceptsExplicitSourceLinksOrMetadataLabels() {
        assertEquals(expected, parseIzzyOnDroidHtml("app.found", izzyPage("app.found")))
        assertEquals(expected, parseIzzyOnDroidHtml("app.found", """
            <title>Example (app.found) - IzzyOnDroid</title>
            <div class="package"><a href="https://github.com/other/site">Website</a>
            <a href="https://github.com/example/project.git"><strong>Source</strong> Code</a></div>
            <div id="desc"><a href="https://github.com/other/site">Source</a></div>
            <a href="https://github.com/other/unrelated">Source</a>
            <footer><a href="https://github.com/site/footer">Source</a></footer>
            <div class="sponsors"><a href="https://github.com/site/sponsor">Source</a></div>
        """))
        assertEquals(expected, parseIzzyOnDroidHtml("app.found", """
            <span class="package-name">app.found</span>
            <table><tr><th>Repository:</th><td><a href="https://github.com/example/project/">GitHub</a></td></tr></table>
        """))
        assertEquals(expected, parseIzzyOnDroidHtml("app.found", """
            <span id="appid">app.found</span>
            <dl><dt>Sources</dt><dd><a href='https://github.com/example/project'>Open on GitHub</a></dd></dl>
        """))
    }

    @Test fun izzyRequiresExactIdentityAndScopedMetadata() {
        val links = "<div class='package'>$sourceLink</div>"
        assertNull(parseIzzyOnDroidHtml("app.found", "<p>app.found not found</p>$links"))
        assertNull(parseIzzyOnDroidHtml("app.found", "<title>app.found.extra</title>$links"))
        assertNull(parseIzzyOnDroidHtml("app.found", "<title>app.found</title>" + izzyPage("app.other")))
        assertNull(parseIzzyOnDroidHtml("app.found", izzyPage("app.Found")))
        assertNull(parseIzzyOnDroidHtml("app.found", "<title>app.found</title>$sourceLink"))
        assertNull(parseIzzyOnDroidHtml("app.found", "<title>app.found</title><footer>$links</footer>"))
    }

    @Test fun izzyRejectsFooterSponsorsLookalikesAndAmbiguousSources() {
        assertNull(parseIzzyOnDroidHtml("app.found", izzyPage("app.found", """
            <div id="footer"><a href="https://github.com/site/index">Source</a></div>
            <a href="https://github.com/site/funding">Sponsor</a>
            <a href="https://github.com.evil.test/example/project">Source</a>
            <a href="https://github.com/example/project/releases">Repo</a>
            <a href="https://github.com/sponsors/example">Repo</a>
            <script>let x = '<a href="https://github.com/site/index">Source</a>'</script>
        """)))
        assertNull(parseIzzyOnDroidHtml("app.found", izzyPage("app.found", """
            <a href="https://github.com/example/project">Source</a>
            <a href="https://github.com/other/project">Repo</a>
        """)))
    }

    @Test fun unverifiedIzzyPagesAreNeitherHitsNorSevenDayMisses() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cache = MemoryCache()
            val resolver = OnlineCatalogResolver(OkHttpClient(), cache, server.url("/fdroid/"), server.url("/izzy/"))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody(izzyPage("app.other")))
            assertNull(resolver.resolve("app.found"))
            assertNull(cache.get("app.found"))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody(izzyPage("app.found", "")))
            assertNull(resolver.resolve("app.found"))
            assertEquals("none", cache.get("app.found")?.source)
        }
    }

    @Test fun persistsHitsAndMissesAcrossResolverInstancesAndExpiresAtSevenDays() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cache = MemoryCache()
            var now = 1000L
            val client = OkHttpClient()
            fun resolver() = OnlineCatalogResolver(client, cache, server.url("/fdroid/"), server.url("/izzy/")) { now }
            server.enqueue(MockResponse().setResponseCode(404))
            cache.save(OnlineLookupCacheEntity("app.found", "other", "unverified", "izzyondroid", now))
            server.enqueue(MockResponse().setBody(izzyPage("app.found")))
            assertEquals(expected, resolver().resolve("app.found"))
            assertEquals("/fdroid/app.found.yml", server.takeRequest().path)
            assertEquals("/izzy/app.found", server.takeRequest().path)
            assertEquals("izzyondroid_verified", cache.get("app.found")?.source)
            assertEquals(expected, resolver().cached("app.found"))
            assertEquals(expected, resolver().resolve("app.found"))

            repeat(2) { server.enqueue(MockResponse().setResponseCode(404)) }
            assertNull(resolver().resolve("app.missing"))
            assertEquals("none", cache.get("app.missing")?.source)
            now += ONLINE_LOOKUP_TTL_MS - 1
            assertNull(resolver().resolve("app.missing"))
            assertEquals(4, server.requestCount)

            now++
            server.enqueue(MockResponse().setBody("SourceCode: https://github.com/example/project"))
            assertEquals(expected, resolver().resolve("app.missing"))
            assertEquals("fdroid", cache.get("app.missing")?.source)
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun manualScanRetriesCachedMissButKeepsConfirmedHits() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cache = MemoryCache()
            cache.save(OnlineLookupCacheEntity("app.retry", null, null, "none", System.currentTimeMillis()))
            val resolver = OnlineCatalogResolver(OkHttpClient(), cache, server.url("/fdroid/"), server.url("/izzy/"))
            assertNull(resolver.resolve("app.retry"))
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse().setBody("SourceCode: https://github.com/example/project"))
            assertEquals(expected, resolver.resolve("app.retry", retryMiss = true))
            assertEquals(expected, resolver.resolve("app.retry", retryMiss = true))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun temporaryHttpFailureIsNotCachedAsMissing() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cache = MemoryCache()
            val resolver = OnlineCatalogResolver(OkHttpClient(), cache, server.url("/fdroid/"), server.url("/izzy/"))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setResponseCode(404))
            assertNull(resolver.resolve("app.retry"))
            assertNull(cache.get("app.retry"))
        }
    }

    private class MemoryCache : OnlineLookupCacheDao {
        private val entries = mutableMapOf<String, OnlineLookupCacheEntity>()
        override suspend fun get(packageName: String) = entries[packageName]
        override suspend fun save(item: OnlineLookupCacheEntity) { entries[item.packageName] = item }
    }
}
