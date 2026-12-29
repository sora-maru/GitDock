package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.domain.VersionComparator
import org.junit.Assert.*
import org.junit.Test

class VersionComparatorTest {
    private fun newer(left: String, right: String) {
        assertTrue("$left > $right", requireNotNull(VersionComparator.compare(left, right)) > 0)
        assertTrue("$right < $left", requireNotNull(VersionComparator.compare(right, left)) < 0)
    }

    @Test fun comparesNumbersNotStrings() {
        newer("1.10.0", "1.9.2")
        newer("v10.2.0.1", "V10.2")
        newer("1.9999999999999999999999", "1.8999999999999999999999")
        newer("2025-10-01", "2025.9.30")
        newer("20250201", "20241231")
    }

    @Test fun normalizesPrefixesMetadataAndReleaseStages() {
        assertEquals(0, VersionComparator.compare("release-v1.2.0+build.7", "android-1.2"))
        assertEquals(0, VersionComparator.compare("v3.1-foss", "3.1.0"))
        assertEquals(0, VersionComparator.compare("v1.2.3 (105)", "1.2.3-build.10"))
        assertEquals(0, VersionComparator.compare("1.2.3-12-gac011be", "1.2.3"))
        newer("2.0.0", "2.0.0-beta.1")
        newer("v2.0-rc1", "2.0-beta.10")
        newer("2.0-beta.10", "2.0-beta.2")
        assertNull(VersionComparator.compare("nightly", "1.2.0"))
        assertNull(VersionComparator.compare("", ""))
    }
}
