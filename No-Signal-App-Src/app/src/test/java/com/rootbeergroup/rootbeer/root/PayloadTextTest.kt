package com.rootbeergroup.rootbeer.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayloadTextTest {

    @Test
    fun `crlf and doubled cr are removed`() {
        val broken = "#!/system/bin/sh\r\r\nset -u\r\n"
        assertEquals("#!/system/bin/sh\nset -u\n", PayloadText.normalizeScript(broken))
    }

    @Test
    fun `only sh files are scripts`() {
        assertTrue(PayloadText.isScript("session.sh"))
        assertTrue(PayloadText.isScript("singularity_magisk.sh"))
        assertFalse(PayloadText.isScript("Lantern-3"))
        assertFalse(PayloadText.isScript("rb_su"))
    }
}
