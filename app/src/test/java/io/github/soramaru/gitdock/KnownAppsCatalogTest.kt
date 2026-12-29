package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.KnownApp
import io.github.soramaru.gitdock.domain.GitHubUrlParser
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class KnownAppsCatalogTest {
    @Test fun containsUniquePrecisePackageMappings() {
        val file = listOf(File("src/main/assets/known_apps.json"), File("app/src/main/assets/known_apps.json")).first { it.isFile }
        val catalog = Json.decodeFromString<List<KnownApp>>(file.readText())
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
}
