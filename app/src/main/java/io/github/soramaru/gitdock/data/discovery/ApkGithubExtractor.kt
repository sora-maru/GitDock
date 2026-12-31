package io.github.soramaru.gitdock.data.discovery

import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.domain.RepoCoordinates
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlinx.serialization.Serializable

@Serializable
enum class ApkSignalType(val weight: Int, val reason: String) {
    API_RELEASE(90, "来自 APK 更新接口"),
    WEB_RELEASE(75, "来自 APK 发布页"),
    REPO_LINK(45, "来自 APK 仓库链接"),
}

@Serializable
data class ApkGithubSignal(
    val coordinates: RepoCoordinates,
    val signalType: ApkSignalType,
    val score: Int,
    val reason: String,
)

internal fun String.normalizedToken() = lowercase().filter { it.isLetterOrDigit() }

internal class AppTokens(packageName: String, appName: String) {
    private val parts = packageName.split('.').map { it.normalizedToken() }
    private val names = listOf(parts.last(), appName.normalizedToken()).filter { it.length >= 3 }

    fun ownerMatches(owner: String) = owner.normalizedToken() in parts.drop(1).dropLast(1)

    fun supports(signal: ApkGithubSignal): Boolean {
        val similarity = similarity(signal.coordinates.repo)
        return similarity == 2 || (similarity == 1 && signal.signalType != ApkSignalType.REPO_LINK &&
            ownerMatches(signal.coordinates.owner))
    }

    fun similarity(repo: String): Int {
        val token = repo.normalizedToken()
        if (token in names) return 2
        if (token.length >= 5 && names.any { it.length >= 5 && (it.contains(token) || token.contains(it)) }) return 1
        return 0
    }
}

object ApkGithubExtractor {
    private const val ENTRY_LIMIT = 24 * 1024 * 1024
    private const val APK_LIMIT = 48 * 1024 * 1024
    private const val WINDOW = 192
    private const val OVERLAP = WINDOW * 2
    private val dex = Regex("classes[0-9]*[.]dex")
    private val url = Regex(
        "^https://(api[.]github[.]com/repos|github[.]com|raw[.]githubusercontent[.]com)/" +
            "([a-z0-9-]{1,39})/([a-z0-9._-]{1,100})(/releases)?(?=$|[/#?&),;:])",
        RegexOption.IGNORE_CASE,
    )
    private val excludedOwners = setOf(
        "google", "android", "androidx", "jetbrains", "kotlin", "square", "coil-kt", "bumptech", "reactivex",
        "apache", "material-components", "mikepenz", "zxing", "airbnb", "facebook", "meta", "bytedance", "tencent",
        "alibaba", "ktorio", "insert-koin", "realm", "firebase", "getsentry", "junit-team", "mockito", "chromium",
        "mozilla", "w3c", "ietf", "github", "actions", "gradle", "openjdk", "eclipse", "oracle", "microsoft", "apple",
        "aws", "cloudflare", "stripe", "paypal", "protocolbuffers", "grpc", "netty", "fasterxml", "slf4j", "qos-ch",
        "jacoco", "detekt", "pinterest", "cashapp", "dropbox", "uber", "lyft", "spotify", "guardsquare",
    )

    fun extractCandidatesFromBytes(
        bytes: ByteArray, packageName: String = "", appName: String = "",
    ): List<ApkGithubSignal> {
        val scanner = Scanner(AppTokens(packageName, appName))
        scanner.read(bytes.inputStream(), ENTRY_LIMIT, bytes.size > ENTRY_LIMIT) {}
        return scanner.results()
    }

    fun extractCandidatesFromApk(
        apkFile: File, packageName: String = "", appName: String = "", checkActive: () -> Unit = {},
    ): List<ApkGithubSignal> {
        val scanner = Scanner(AppTokens(packageName, appName))
        ZipFile(apkFile).use { archive ->
            var remaining = APK_LIMIT
            val entries = archive.entries()
            while (remaining > 0 && entries.hasMoreElements()) {
                checkActive()
                val entry = entries.nextElement()
                if (entry.name != "AndroidManifest.xml" && entry.name != "resources.arsc" && !dex.matches(entry.name)) continue
                archive.getInputStream(entry).use { stream ->
                    val limit = minOf(remaining, ENTRY_LIMIT)
                    remaining -= scanner.read(stream, limit, entry.size !in 0L..limit.toLong(), checkActive)
                }
            }
        }
        return scanner.results()
    }

    private class Scanner(private val tokens: AppTokens) {
        private val buffer = ByteArray(32 * 1024 + OVERLAP)
        private val best = mutableMapOf<String, ApkGithubSignal>()

        fun results() = best.values.sortedWith(compareByDescending<ApkGithubSignal> { it.score }.thenBy { it.coordinates.key })

        fun read(stream: InputStream, limit: Int, mayTruncate: Boolean, checkActive: () -> Unit): Int {
            var total = 0
            var carry = 0
            while (total < limit) {
                checkActive()
                val count = stream.read(buffer, carry, minOf(buffer.size - carry, limit - total))
                if (count <= 0) break
                total += count
                val size = carry + count
                val end = (size - OVERLAP).coerceAtLeast(0)
                scan(end, size)
                buffer.copyInto(buffer, 0, end, size)
                carry = size - end
            }
            scan(carry, carry, mayTruncate && total == limit)
            return total
        }

        private fun scan(end: Int, size: Int, truncated: Boolean = false) {
            for (start in 0 until end) {
                if ((buffer[start].toInt() or 32) != 'h'.code || start + 8 >= size) continue
                val step = if (buffer[start + 1].toInt() == 0) 2 else 1
                if ((buffer[start + step].toInt() or 32) != 't'.code || start + 8 * step >= size ||
                    buffer[start + 7 * step].toInt() != '/'.code) continue
                var index = start
                val link = buildString {
                    while (index + step <= size && length < WINDOW) {
                        val value = buffer[index].toInt()
                        if (value !in 33..126 || value == 34 || value == 39 || value == 60 || value == 62 ||
                            (step == 2 && buffer[index + 1].toInt() != 0)) break
                        append(value.toChar())
                        index += step
                    }
                }
                if (!truncated || index + step <= size) collect(link)
            }
        }

        private fun collect(link: String) {
            val match = url.find(link) ?: return
            val (host, owner, repo, releases) = match.destructured
            if (owner.lowercase() in excludedOwners) return
            val coords = GitHubUrlParser.parse("$owner/$repo") ?: return
            if (coords.key == "rikkaapps/shizuku-api") return
            val tail = link.substring(match.value.length).substringBefore('?').substringBefore('#')
            val type = when {
                host.startsWith("raw.", true) -> ApkSignalType.REPO_LINK
                releases.isEmpty() && tail.startsWith('/') && tail != "/" -> return
                host.startsWith("api.", true) -> ApkSignalType.API_RELEASE
                releases.isNotEmpty() -> ApkSignalType.WEB_RELEASE
                else -> ApkSignalType.REPO_LINK
            }
            val score = type.weight + tokens.similarity(coords.repo) * 4 + if (tokens.ownerMatches(owner)) 2 else 0
            if ((best[coords.key]?.score ?: -1) >= score) return
            best[coords.key] = ApkGithubSignal(coords, type, score, type.reason)
            if (best.size > 32) best.remove(best.minBy { it.value.score }.key)
        }
    }
}
