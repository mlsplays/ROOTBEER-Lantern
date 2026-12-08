package com.rootbeergroup.rootbeer.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun legacyTagSchemeSortsAboveNewerBuilds() {
        // 1.12.2.2 (versionCode 8) sorts above 1.2.4 (versionCode 26) as a tag.
        // OTA selection must therefore use publish time, never the tag alone.
        assertTrue(Updater.isNewer("1.12.2.2", "1.2.4"))
        assertFalse(Updater.isNewer("1.2.4", "1.12.2.2"))
    }

    @Test
    fun newestPublishedReleaseWinsOverStickyLatestTag() {
        val sticky = Updater.Release(
            "1.12.2.2", "", "https://example.invalid/1.12.2.2.apk", 1,
            "2026-12-08T04:01:34Z",
        )
        val newer = Updater.Release(
            "1.2.3", "", "https://example.invalid/1.2.3.apk", 1,
            "2026-12-08T05:31:17Z",
        )
        assertEquals(newer, Updater.selectNewestWithApk(listOf(sticky, newer)))
    }

    @Test
    fun releaseWithoutApkIsSkipped() {
        val live = Updater.Release(
            "1.2.3", "", "https://example.invalid/1.2.3.apk", 1,
            "2026-12-08T05:31:17Z",
        )
        val uploading = Updater.Release(
            "1.2.4", "", null, 0, "2026-12-08T06:30:00Z",
        )
        assertEquals(live, Updater.selectNewestWithApk(listOf(live, uploading)))
        assertNull(Updater.selectNewestWithApk(emptyList()))
    }
}
