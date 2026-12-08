package com.rootbeergroup.rootbeer.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelCompatibilityTest {

    @Test
    fun `supported quest 3 kernels pass`() {
        val r1 = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g6deb404545b9",
            osBuild = "53145330026600520",
        )
        assertEquals(CompatibilityStatus.SUPPORTED, r1.status)
        assertTrue(r1.isSupported)

        val r2 = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g5f77d6a0d7d3",
            osBuild = "53145330033300520",
        )
        assertEquals(CompatibilityStatus.SUPPORTED, r2.status)
        assertTrue(r2.isSupported)
    }

    @Test
    fun `supported quest 3s kernels pass`() {
        val r = KernelCompatibility.evaluate(
            device = "panther",
            kernel = "5.10.252-g5f77d6a0d7d3",
            osBuild = "4183210021300610",
        )
        assertEquals(CompatibilityStatus.SUPPORTED, r.status)
        assertEquals("Quest 3S", r.deviceDisplay)
    }

    @Test
    fun `patched builds are flagged clearly`() {
        val q3 = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g999999999999",
            osBuild = "53145330034700520",
        )
        assertEquals(CompatibilityStatus.PATCHED_BUILD, q3.status)
        assertFalse(q3.isSupported)
        assertTrue(q3.guidance.isNotEmpty())

        val q3s = KernelCompatibility.evaluate(
            device = "panther",
            kernel = "5.10.252-g5f77d6a0d7d3",
            osBuild = "4183210022500610",
        )
        assertEquals(CompatibilityStatus.PATCHED_BUILD, q3s.status)
    }

    @Test
    fun `mismatched kernel provides actionable guidance`() {
        val r = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g000000000000",
            osBuild = "53145330099900520",
        )
        assertEquals(CompatibilityStatus.UNSUPPORTED_KERNEL, r.status)
        assertFalse(r.isSupported)
        assertTrue(r.summary.contains("5.10.252-g000000000000"))
        assertTrue(r.copyableSummary().contains("5.10.252-g000000000000"))
    }

    @Test
    fun `non quest 3 device is rejected cleanly`() {
        val r = KernelCompatibility.evaluate(
            device = "hollywood",
            kernel = "5.10.252-g6deb404545b9",
            osBuild = "12345",
        )
        assertEquals(CompatibilityStatus.UNSUPPORTED_DEVICE, r.status)
        assertFalse(r.isSupported)
    }

    @Test
    fun `blank kernel returns unknown`() {
        val r = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "",
            osBuild = "",
        )
        assertEquals(CompatibilityStatus.UNKNOWN, r.status)
        assertFalse(r.isSupported)
    }
}
