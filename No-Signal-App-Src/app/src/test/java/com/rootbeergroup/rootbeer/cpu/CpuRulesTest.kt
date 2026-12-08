package com.rootbeergroup.rootbeer.cpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuRulesTest {

    private fun policy(
        path: String = "/sys/devices/system/cpu/cpufreq/policy0",
        governors: List<String> = listOf("schedutil", "performance", "powersave"),
        hwMin: Long = 300_000,
        hwMax: Long = 2_400_000,
        min: Long = 300_000,
        max: Long = 2_400_000,
        governor: String = "schedutil",
        available: List<Long> = listOf(300_000, 600_000, 1_200_000, 2_400_000),
    ) = CpuPolicy(
        id = "0",
        path = path,
        cpus = listOf(0, 1, 2, 3),
        governor = governor,
        governors = governors,
        hardwareMinKhz = hwMin,
        hardwareMaxKhz = hwMax,
        minKhz = min,
        maxKhz = max,
        currentKhz = 1_200_000,
        availableKhz = available,
    )

    @Test
    fun `accepts a supported governor inside the hardware range`() {
        assertNull(CpuRules.validate(policy(), "performance", 300_000, 2_400_000))
    }

    @Test
    fun `refuses a governor the kernel does not list`() {
        val error = CpuRules.validate(policy(), "interactive", 300_000, 2_400_000)
        assertNotNull(error)
        assertTrue(error!!.contains("not an available governor"))
    }

    @Test
    fun `refuses a frequency the policy does not advertise`() {
        val error = CpuRules.validate(policy(), "schedutil", 300_000, 1_000_000)
        assertNotNull(error)
        assertTrue(error!!.contains("not a frequency"))
    }

    @Test
    fun `refuses a request above the hardware maximum`() {
        val p = policy(available = listOf(300_000, 900_000))
        val error = CpuRules.validate(p, "schedutil", 300_000, 3_000_000)
        assertNotNull(error)
        assertTrue(error!!.contains("outside the hardware range"))
    }

    @Test
    fun `refuses min above max`() {
        val error = CpuRules.validate(policy(), "schedutil", 1_200_000, 600_000)
        assertNotNull(error)
        assertTrue(error!!.contains("minimum cannot be higher"))
    }

    @Test
    fun `refuses a path outside the cpufreq policy interface`() {
        val error = CpuRules.validate(
            policy(path = "/sys/class/thermal/thermal_zone0"),
            "schedutil",
            300_000,
            600_000,
        )
        assertNotNull(error)
        assertTrue(error!!.contains("outside a cpufreq policy"))
    }

    @Test
    fun `refuses traversal in the policy path`() {
        assertFalse(
            CpuRules.isSafePolicyPath(
                "/sys/devices/system/cpu/cpufreq/policy0/../../../../etc"
            )
        )
    }

    @Test
    fun `accepts only the exact policy directory shape`() {
        assertTrue(CpuRules.isSafePolicyPath("/sys/devices/system/cpu/cpufreq/policy0"))
        assertTrue(CpuRules.isSafePolicyPath("/sys/devices/system/cpu/cpufreq/policy12"))
        assertFalse(CpuRules.isSafePolicyPath("/sys/devices/system/cpu/cpufreq/policyX"))
        assertFalse(CpuRules.isSafePolicyPath("/sys/devices/system/cpu/cpufreq"))
    }

    @Test
    fun `parses cpu lists`() {
        assertEquals(listOf(0, 1, 2, 3), CpuRules.parseCpuList("0 1 2 3"))
        assertEquals(listOf(4, 5), CpuRules.parseCpuList("4,5"))
        assertEquals(listOf(0, 4), CpuRules.parseCpuList(" 4 0 "))
        assertEquals(emptyList<Int>(), CpuRules.parseCpuList(""))
    }

    @Test
    fun `parses frequency lists sorted and deduplicated`() {
        assertEquals(
            listOf(300_000L, 600_000L, 1_200_000L),
            CpuRules.parseFreqList("1200000 300000 600000 1200000"),
        )
        assertEquals(emptyList<Long>(), CpuRules.parseFreqList(""))
    }

    @Test
    fun `detects an unchanged policy`() {
        assertTrue(CpuRules.isUnchanged(policy(), "schedutil", 300_000, 2_400_000))
        assertFalse(CpuRules.isUnchanged(policy(), "performance", 300_000, 2_400_000))
    }

    @Test
    fun `formats mhz without inventing precision`() {
        assertEquals("2400 MHz", CpuRules.mhz(2_400_000))
        assertEquals("—", CpuRules.mhz(0))
    }
}
