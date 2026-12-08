package com.rootbeergroup.rootbeer.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {

    @Test
    fun versionComparisonHandlesMajorMinorAndHotfixTags() {
        assertTrue(Updater.isNewer("1.30", "1.29"))
        assertTrue(Updater.isNewer("1.30", "1.12.2.1"))
        assertTrue(Updater.isNewer("1.12.2.2", "1.12.2.1"))
        assertFalse(Updater.isNewer("1.30", "1.30"))
        assertFalse(Updater.isNewer("1.29", "1.30"))
    }

    @Test
    fun normalizeVersionStripsLeadingV() {
        assertEquals("1.30", Updater.normalizeVersion("v1.30"))
        assertEquals("1.30", Updater.normalizeVersion("V1.30"))
        assertEquals("1.30", Updater.normalizeVersion(" 1.30 "))
    }
}
