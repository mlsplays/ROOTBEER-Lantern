package com.rootbeergroup.rootbeer.frida

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FridaDoctorTest {

    @Test
    fun isPortListeningDetectsFridaDefaultPort27042() {
        val listening = "   1: 0100007F:69A2 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0"
        val established = "   2: 0100007F:69A2 0100007F:C410 01 00000000:00000000 00:00000000 00000000     0"
        val otherPort = "   3: 0100007F:15B3 00000000:0000 0A 00000000:00000000 00:00000000     0"
        assertTrue(FridaDoctor.isPortListening(listening))
        assertFalse(FridaDoctor.isPortListening(established))
        assertFalse(FridaDoctor.isPortListening(otherPort))
    }

    @Test
    fun parseMonitorReadsBatteryTempRamAndTopProcs() {
        val raw = """
            BATT=82
            BSTAT=Charging
            TEMP=38500
            MEM_TOT=8192000
            MEM_AV=4096000
            UP=3725
            __PROCS__
            PID RSS NAME
            1234 512000 com.example.game
            5678 128000 com.rootbeergroup.rootbeer
        """.trimIndent()
        val snap = FridaDoctor.parseMonitor(raw)
        assertEquals(82, snap.batteryPercent)
        assertEquals("Charging", snap.batteryStatus)
        assertEquals(38.5f, snap.tempCelsius ?: 0f, 0.01f)
        assertEquals(4000L, snap.ramUsedMb)
        assertEquals(8000L, snap.ramTotalMb)
        assertEquals("1h 2m", snap.uptimeLabel)
        assertEquals(2, snap.topProcs.size)
        assertEquals("com.example.game", snap.topProcs.first().name)
    }
}
