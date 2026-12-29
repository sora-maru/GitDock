package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.domain.GitHubUrlParser
import io.github.soramaru.gitdock.domain.RepoCoordinates
import org.junit.Assert.*
import org.junit.Test

class GitHubUrlParserTest {
    @Test fun acceptsSupportedGitHubForms() {
        val expected = RepoCoordinates("sora-maru", "GitDock")
        listOf("sora-maru/GitDock", "sora-maru/GitDock.git", "github.com/sora-maru/GitDock/",
            "HTTP://GITHUB.COM/sora-maru/GitDock.git", "https://github.com/sora-maru/GitDock/releases",
            "https://github.com/sora-maru/GitDock/releases/tag/v1.0?from=app#notes",
            "https://github.com/sora-maru/GitDock/tree/main/app").forEach {
            assertEquals(it, expected, GitHubUrlParser.parse("  $it  "))
        }
        assertEquals("sora-maru/gitdock", expected.key)
    }

    @Test fun rejectsUntrustedHostsAndMalformedPaths() {
        listOf("", "owner", "bad--name/repo", "-name/repo", "owner/a b", "owner/repo/extra", "owner/..",
            "https://github.com.evil.test/name/repo", "https://github.com@evil.test/name/repo",
            "https://gitlab.com/name/repo", "ftp://github.com/name/repo", "https://github.com/name/repo/issues",
            "https://github.com/owner//repo", "owner/${"r".repeat(101)}", "${"a".repeat(40)}/repo").forEach {
            assertNull(it, GitHubUrlParser.parse(it))
        }
    }
}
