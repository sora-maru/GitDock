package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.ApkSigningDigests
import io.github.soramaru.gitdock.data.download.signatureMismatchError
import org.junit.Assert.*
import org.junit.Test

class ApkSignatureVerifierTest {
    private val old = ApkSigningDigests(setOf("old"), setOf("old"))
    private val rotated = ApkSigningDigests(setOf("new"), setOf("old", "new"))
    private val multiple = ApkSigningDigests(setOf("old", "other"), emptySet())

    @Test fun acceptsExactSignerSetsAndOnlyForwardRotation() {
        assertNull(signatureMismatchError(old, old))
        assertNull(signatureMismatchError(ApkSigningDigests(setOf("other", "old"), emptySet()), multiple))
        assertNull(signatureMismatchError(rotated, old))
        assertNotNull(signatureMismatchError(old, rotated))
        val fork = ApkSigningDigests(setOf("fork"), setOf("old", "fork"))
        assertNotNull(signatureMismatchError(fork, rotated))
    }

    @Test fun partialOverlapOrSingleToMultipleChangesAreRejected() {
        assertNotNull(signatureMismatchError(multiple, old))
        assertNotNull(signatureMismatchError(old, multiple))
        assertNotNull(signatureMismatchError(ApkSigningDigests(setOf("old", "third"), setOf("other")), multiple))
        assertNotNull(signatureMismatchError(rotated, multiple))
    }

    @Test fun rejectsDifferentOrUnreadableArchiveCertificates() {
        val expected = "安装包签名与本机已装版本不一致，可能来自不同分发渠道（如 F-Droid / Play / GitHub），无法直接覆盖安装"
        assertEquals(expected, signatureMismatchError(ApkSigningDigests(setOf("fdroid"), emptySet()), old))
        assertEquals(expected, signatureMismatchError(ApkSigningDigests(emptySet(), setOf("old")), old))
    }

    @Test fun acceptsWhenPackageIsNotInstalled() {
        assertNull(signatureMismatchError(old, ApkSigningDigests(emptySet(), emptySet())))
    }
}
