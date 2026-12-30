package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.signatureMismatchError
import org.junit.Assert.*
import org.junit.Test

class ApkSignatureVerifierTest {
    @Test fun acceptsSharedCertificateIncludingRotatedHistory() {
        assertNull(signatureMismatchError(setOf("current"), setOf("current")))
        assertNull(signatureMismatchError(setOf("current", "previous"), setOf("previous")))
    }

    @Test fun rejectsDifferentOrUnreadableArchiveCertificates() {
        val expected = "安装包签名与本机已装版本不一致，可能来自不同分发渠道（如 F-Droid / Play / GitHub），无法直接覆盖安装"
        assertEquals(expected, signatureMismatchError(setOf("fdroid"), setOf("github")))
        assertEquals(expected, signatureMismatchError(emptySet(), setOf("github")))
    }

    @Test fun acceptsWhenPackageIsNotInstalled() {
        assertNull(signatureMismatchError(setOf("github"), emptySet()))
    }
}
