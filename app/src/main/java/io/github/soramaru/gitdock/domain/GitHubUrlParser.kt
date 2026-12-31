package io.github.soramaru.gitdock.domain

import java.net.URI
import java.util.Locale

@kotlinx.serialization.Serializable
data class RepoCoordinates(val owner: String, val repo: String) {
    val key: String get() = "$owner/$repo".lowercase(Locale.ROOT)
    val url: String get() = "https://github.com/$owner/$repo"
}

object GitHubUrlParser {
    private val ownerPattern = Regex("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*")
    private val repoPattern = Regex("[A-Za-z0-9._-]{1,100}")
    private val reservedOwners = setOf("about", "apps", "collections", "events", "explore", "features", "login", "marketplace", "new", "notifications", "orgs", "pricing", "search", "settings", "signup", "sponsors", "topics", "trending", "users")

    fun parse(input: String): RepoCoordinates? {
        val value = input.trim()
        val isUrl = "://" in value || value.startsWith("github.com/", ignoreCase = true)
        val path = if (isUrl) {
            val uri = runCatching { URI(if ("://" in value) value else "https://$value") }.getOrNull() ?: return null
            if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return null
            if (!uri.host.equals("github.com", true) || uri.userInfo != null || uri.port != -1) return null
            uri.rawPath.removePrefix("/")
        } else value
        val parts = path.removeSuffix("/").split('/')
        if (parts.size < 2 || parts.any { it.isBlank() }) return null
        val tail = parts.drop(2)
        if (tail.isNotEmpty() && (!isUrl || when (tail.first()) {
                "releases" -> tail.size != 1 && !(tail.getOrNull(1) == "tag" && tail.size >= 3) && tail != listOf("releases", "latest")
                "tree" -> tail.size < 2
                else -> true
            })) return null
        val owner = parts[0]
        val repo = parts[1].removeSuffix(".git")
        if (owner.length > 39 || !ownerPattern.matches(owner) || owner.lowercase(Locale.ROOT) in reservedOwners ||
            !repoPattern.matches(repo) || repo in setOf(".", "..")) return null
        return RepoCoordinates(owner, repo)
    }
}
