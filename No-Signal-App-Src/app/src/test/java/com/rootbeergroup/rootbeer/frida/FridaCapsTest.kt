package com.rootbeergroup.rootbeer.frida

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FridaCapsTest {

    @Test
    fun magiskSuChildHasNoPtrace() {
        // adbd's bounding set is CAP_SETUID|CAP_SETGID; magiskd execs its su
        // children with it, so uid 0 alone is not enough to attach.
        val caps = "00000000000000c0"
        assertTrue(FridaCaps.hasCap(caps, 6))
        assertTrue(FridaCaps.hasCap(caps, 7))
        assertFalse(FridaCaps.hasCap(caps, FridaCaps.CAP_SYS_PTRACE))
        assertFalse(FridaCaps.privileged("0", caps))
    }

    @Test
    fun exploitRootKeepsPtrace() {
        // Shape of the capability set written by the exploit: CAP_SYS_PTRACE
        // (bit 19) is present, CAP_DAC_OVERRIDE (bit 1) is not.
        val caps = "ffffff87b76cffe4"
        assertTrue(FridaCaps.hasCap(caps, FridaCaps.CAP_SYS_PTRACE))
        assertFalse(FridaCaps.hasCap(caps, 1))
        assertTrue(FridaCaps.privileged("0", caps))
    }

    @Test
    fun acceptsPrefixAndUppercase() {
        assertTrue(FridaCaps.hasCap("0x0000000000080000", 19))
        assertTrue(FridaCaps.hasCap("FFFFFF87B76CFFE4", 19))
        assertTrue(FridaCaps.privileged(" 0 ", "0X0000000000080000"))
    }

    @Test
    fun rejectsMissingCapabilityAndNonRoot() {
        assertFalse(FridaCaps.hasCap("0000000000080000", 20))
        assertFalse(FridaCaps.privileged("2000", "0000000000080000"))
        assertFalse(FridaCaps.privileged("0", "not-hex"))
        assertFalse(FridaCaps.hasCap("", 19))
    }
}
