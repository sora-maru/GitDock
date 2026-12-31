package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.discovery.ApkGithubExtractor
import io.github.soramaru.gitdock.data.discovery.ApkSignalType
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ApkGithubExtractorTest {
    private val calendar = "sora-maru/big_small_week_calendar"
    private val api = "https://api.github.com/repos/$calendar/releases/latest"

    @Test fun scansCompiledEntriesAcrossChunksAndRanksReleaseApiFirst() {
        val apk = File.createTempFile("calendar", ".apk")
        try {
            ZipOutputStream(apk.outputStream()).use { output ->
                fun entry(name: String, bytes: ByteArray) {
                    output.putNextEntry(ZipEntry(name))
                    output.write(bytes)
                    output.closeEntry()
                }
                entry("classes.dex", ByteArray(32762) + api.toByteArray())
                entry("classes2.dex", "https://github.com/$calendar".toByteArray())
                entry("resources.arsc", ByteArray(32763) + "https://github.com/team/tool/releases/download/1/app.apk".toByteArray(Charsets.UTF_16LE))
                entry("AndroidManifest.xml", "https://github.com/maker/page".toByteArray(Charsets.UTF_16LE))
                entry("assets/classes.dex", "https://github.com/test/ignored".toByteArray())
            }
            val result = ApkGithubExtractor.extractCandidatesFromApk(apk, "com.nico.big_smallweekcalendar", "BigSmallWeekCalendar")
            assertEquals(listOf(calendar, "team/tool", "maker/page"), result.map { it.coordinates.key })
            assertEquals(listOf(ApkSignalType.API_RELEASE, ApkSignalType.WEB_RELEASE, ApkSignalType.REPO_LINK), result.map { it.signalType })
            assertTrue(result.first().score > result[1].score)
        } finally {
            apk.delete()
        }
    }

    @Test fun ignoresPartialCoordinatesAtEntryLimitAndStopsAtApkLimit() {
        val apk = File.createTempFile("bounded", ".apk")
        try {
            val block = ByteArray(64 * 1024)
            val prefix = "https://github.com/team/part".toByteArray()
            ZipOutputStream(apk.outputStream()).use { output ->
                for (entry in listOf("classes.dex", "classes2.dex")) {
                    output.putNextEntry(ZipEntry(entry))
                    repeat(383) { output.write(block) }
                    output.write(block, 0, block.size - prefix.size)
                    output.write(prefix)
                    output.write("ial".toByteArray())
                    output.closeEntry()
                }
                output.putNextEntry(ZipEntry("resources.arsc"))
                output.write(api.toByteArray())
                output.closeEntry()
            }
            assertTrue(ApkGithubExtractor.extractCandidatesFromApk(apk).isEmpty())
        } finally {
            apk.delete()
        }
    }

    @Test fun excludesLibrariesButNotShizukuItself() {
        val links = listOf("square/okhttp", "Google/gson", "coil-kt/coil", "RikkaApps/Shizuku-API", "RikkaApps/Shizuku")
            .joinToString(0.toChar().toString()) { "https://github.com/$it" }
        val result = ApkGithubExtractor.extractCandidatesFromBytes(links.toByteArray())
        assertEquals("rikkaapps/shizuku", result.single().coordinates.key)
    }

    @Test fun rejectsInvalidCoordinatesAndDistinguishesReleasePaths() {
        val links = listOf("https://github.com.evil.test/team/tool", "https://github.com/-bad/name",
            "https://api.github.com/repos/team/issues/issues", "https://api.github.com/repos/team/api",
            "https://raw.githubusercontent.com/team/raw/main/file", "https://github.com/team/page/releases/tag/test")
        val result = ApkGithubExtractor.extractCandidatesFromBytes(links.joinToString(" ").toByteArray())
        assertEquals(listOf("team/api", "team/page", "team/raw"), result.map { it.coordinates.key })
    }
}
