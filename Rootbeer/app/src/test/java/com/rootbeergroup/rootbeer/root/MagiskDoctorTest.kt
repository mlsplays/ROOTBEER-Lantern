package com.rootbeergroup.rootbeer.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MagiskDoctorTest {

    @Test
    fun parseKeyValuesReadsLiveProbeOutput() {
        val raw = """
            ENF=0
            DAEMON_UID=0
            MAGISK_PID=12491
            MIRROR_ID=1048677:2
            DAEMON_ID=1048677:2
            ZYGISK=1
        """.trimIndent()
        val parsed = MagiskDoctor.parseKeyValues(raw)
        assertEquals("0", parsed["ENF"])
        assertEquals("12491", parsed["MAGISK_PID"])
        assertEquals("1048677:2", parsed["MIRROR_ID"])
        assertEquals("1", parsed["ZYGISK"])
    }

    @Test
    fun parseModulesExtractsPropAndFlags() {
        val raw = """
            __MOD_BEGIN__
            id=quest_led
            enabled=1
            remove=0
            name=Rainbow LED
            version=v1.2
            author=Rootbeer
            description=Cycle Quest LEDs
            __MOD_END__
            __MOD_BEGIN__
            id=zygisk_lsposed
            enabled=0
            remove=1
            name=LSPosed
            version=1.9.3
            author=LSPosed
            description=Zygisk framework
            __MOD_END__
        """.trimIndent()
        val modules = MagiskDoctor.parseModules(raw)
        assertEquals(2, modules.size)
        assertEquals("LSPosed", modules[0].name)
        assertFalse(modules[0].enabled)
        assertTrue(modules[0].pendingRemove)
        assertEquals("Rainbow LED", modules[1].name)
        assertTrue(modules[1].enabled)
        assertFalse(modules[1].pendingRemove)
    }
}
