package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.KnownApp
import io.github.soramaru.gitdock.data.discovery.fetchOfficialCatalog
import io.github.soramaru.gitdock.data.discovery.parseKnownAppsCatalog
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class KnownAppsCatalogTest {
    @Test fun fetchesOnlyFromOfficialUrlAndRejectsRedirects() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/mirror"))
            server.enqueue(MockResponse().setBody("official"))
            val originalUrls = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                originalUrls += chain.request().url.toString()
                chain.proceed(chain.request().newBuilder().url(server.url("/catalog")).build())
            }.build()
            assertTrue(runCatching { fetchOfficialCatalog(client) }.exceptionOrNull() is IllegalStateException)
            assertEquals(1, server.requestCount)
            assertEquals("official", fetchOfficialCatalog(client).toString(Charsets.UTF_8))
            val url = "https://raw.githubusercontent.com/sora-maru/GitDock/main/app/src/main/assets/known_apps.json"
            assertEquals(listOf(url, url), originalUrls)
        }
    }

    @Test fun containsUniquePrecisePackageMappings() {
        val file = listOf(File("src/main/assets/known_apps.json"), File("app/src/main/assets/known_apps.json")).first { it.isFile }
        val catalog = Json.decodeFromString<List<KnownApp>>(file.readText())
        assertEquals(catalog, parseKnownAppsCatalog(file.readText()))
        assertTrue(catalog.size >= 100)
        val seen = mutableSetOf<String>()
        val pattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
        catalog.forEach { row ->
            (row.aliases + row.packageName).forEach { id ->
                assertTrue(id, pattern.matches(id))
                assertTrue(id, seen.add(id))
            }
            assertTrue(row.displayName.isNotBlank())
            assertNotNull(row.packageName, GitHubUrlParser.parse("${row.owner}/${row.repo}"))
        }
        assertEquals("Seal", catalog.single { it.packageName == "com.junkfood.seal" }.repo)
    }

    @Test fun rejectsTruncatedDuplicateAndUntrustedCatalogs() {
        assertThrows(IllegalArgumentException::class.java) { parseKnownAppsCatalog("[]") }
        val rows = (1..80).map { KnownApp("app.example$it", "example", "project", "Example") }
        assertEquals(80, parseKnownAppsCatalog(Json.encodeToString(rows)).size)
        assertThrows(IllegalArgumentException::class.java) {
            parseKnownAppsCatalog(Json.encodeToString(rows + rows.first()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseKnownAppsCatalog(Json.encodeToString(rows + KnownApp("app.invalid", "example/other", "project", "Invalid")))
        }
    }
}
