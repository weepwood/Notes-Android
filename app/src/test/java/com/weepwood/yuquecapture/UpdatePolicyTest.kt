package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    @Test fun numericComparison() {
        assertTrue(UpdatePolicy.isNewer("0.9.9","v0.10.0"))
        assertTrue(UpdatePolicy.isNewer("0.1.0","v1.0.0"))
        assertTrue(UpdatePolicy.isNewer("1.2.3","v1.2.4"))
    }
    @Test fun equalAndOlder() {
        assertFalse(UpdatePolicy.isNewer("1.2.3","v1.2.3"))
        assertFalse(UpdatePolicy.isNewer("1.2.3","v1.1.99"))
    }
    @Test fun developmentBuildOnlyAcceptsStableReleases() {
        assertTrue(UpdatePolicy.isNewer("0.4.0-dev","v0.4.0"))
        assertTrue(UpdatePolicy.isNewer("0.4.0-dev","v0.4.1"))
        assertFalse(UpdatePolicy.isNewer("0.4.0-dev","v0.3.9"))
        assertFalse(UpdatePolicy.isNewer("0.4.0-dev","v0.5.0-dev"))
        assertFalse(UpdatePolicy.isNewer("0.4.0-dev-dev","v0.5.0"))
        assertFalse(UpdatePolicy.isNewer("0.4.0-beta","v0.5.0"))
        assertNull(UpdatePolicy.releaseUrl("v0.4.0-dev"))
        assertNull(UpdatePolicy.assetUrl("v0.5.0-dev"))
    }
    @Test fun invalidAndPrerelease() {
        listOf("v1.0","v1.0.0-beta","v01.0.0","v999999999999.0.0","../v2.0.0").forEach {
            assertFalse(UpdatePolicy.isNewer("0.1.0",it))
            assertNull(UpdatePolicy.releaseUrl(it))
        }
    }
    @Test fun fixedReleaseDestination() {
        assertEquals("https://github.com/weepwood/Notes-Android/releases/tag/v1.2.3",UpdatePolicy.releaseUrl("v1.2.3"))
        assertEquals("https://github.com/weepwood/Notes-Android/releases/download/v1.2.3/Notes.apk",UpdatePolicy.assetUrl("v1.2.3"))
    }
}
