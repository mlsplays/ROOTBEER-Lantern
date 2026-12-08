package com.rootbeergroup.rootbeer.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The payload is pushed under its asset name, so a script that looks for a
 * different on-device name silently does nothing. That exact drift shipped
 * once: session.sh looked for rootbeer_guard.sh while the APK pushed guard.sh.
 */
class PayloadLayoutTest {

    private fun assetsDir(): File {
        val candidates = listOf(
            File("src/main/assets/payload"),
            File("app/src/main/assets/payload"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate the payload assets from ${File(".").absolutePath}")
    }

    private fun tmpSuRule(name: String): String {
        val text = File(assetsDir(), name).readText()
        val begin = text.indexOf("# BEGIN tmp-su rule")
        val end = text.indexOf("# END tmp-su rule")
        assertTrue("$name has no tmp-su rule markers", begin >= 0 && end > begin)
        return text.substring(begin, end + "# END tmp-su rule".length)
    }

    @Test
    fun supervisorIsShippedUnderTheNameSessionStarts() {
        val assets = assetsDir()
        val guard = File(assets, "guard.sh")
        assertTrue("guard.sh is not packaged in the APK payload", guard.isFile)

        val session = File(assets, "session.sh").readText()
        assertTrue(
            "session.sh does not start /data/local/tmp/guard.sh",
            session.contains("GUARD=/data/local/tmp/guard.sh"),
        )
        assertFalse(
            "session.sh still references the old inline guard path",
            session.contains("rootbeer_guard.sh"),
        )
    }

    @Test
    fun sessionStartsTheGuardOnlyAfterAPayloadAttempt() {
        val session = File(assetsDir(), "session.sh").readText()
        // Starting it before the payload could restart magiskd while Magisk is
        // still installing, so the guard start must come after the payload
        // block and before the result file is written.
        val guardAt = session.indexOf("GUARD=/data/local/tmp/guard.sh")
        val payloadAt = session.indexOf("sh /data/local/tmp/singularity_magisk.sh")
        val resultAt = session.indexOf("RESULT=/data/local/tmp/rootbeer_result")
        assertTrue(guardAt > 0 && payloadAt > 0 && resultAt > 0)
        assertTrue("guard starts before the Magisk payload", guardAt > payloadAt)
        assertTrue("guard starts after the result file is written", guardAt < resultAt)
    }

    @Test
    fun sessionPublishesTmpSuForNativeRootTools() {
        val session = File(assetsDir(), "session.sh").readText()
        // Quest Tools and several patchers look for this exact path instead of
        // resolving su from PATH. Publish it only after the backend is known
        // to be Magisk's su, so a daemon-only session never links a dead path.
        val backendAt = session.indexOf("echo \"root_backend=${'$'}FALLBACK\"")
        val tmpSuAt = session.indexOf("TMP_SU=/data/local/tmp/su")
        assertTrue(backendAt in 0 until tmpSuAt)
        assertTrue(
            "session.sh does not link /data/local/tmp/su to /system/bin/su",
            session.contains("ln -s \"${'$'}SU_BIN\" \"${'$'}TMP_SU.rootbeer-new\""),
        )
        assertTrue(
            "session.sh does not replace a byte-identical copy",
            session.contains("tmp_su=replaced"),
        )
        assertTrue(
            "session.sh does not re-probe app-UID su before publishing",
            session.contains("app_uid_su_link="),
        )
        assertTrue(
            "session.sh publishes the link without an app-UID su check",
            session.contains("[ \"${'$'}LINK_SU_OK\" = yes ]"),
        )
    }

    @Test
    fun tmpSuRuleIsIdenticalInSessionAndGuard() {
        // The two copies must not drift: a guard that keeps a copy while the
        // session replaces it (or vice versa) makes the patcher path unstable.
        assertEquals(tmpSuRule("session.sh"), tmpSuRule("guard.sh"))
    }

    @Test
    fun tmpSuRuleNeverExecutesTheStagedFile() {
        // /data/local/tmp is world-writable. Running a planted su as Rootbeer
        // would expose its private data and Keystore identity.
        val rule = tmpSuRule("session.sh")
        assertFalse("the rule must not exec a staged su", rule.contains("asuid"))
        assertTrue("the rule must compare a copy before replacing it", rule.contains("cmp -s"))
    }

    @Test
    fun sessionInitializesAppUidBeforeMagiskBranch() {
        val session = File(assetsDir(), "session.sh").readText()
        val initAt = session.indexOf("APPUID=\"\"")
        val magiskBranchAt = session.indexOf("if [ \"\$MAGISK_ATTEMPT\" = yes ]; then")
        assertTrue("APPUID must be initialized before the MAGISK_ATTEMPT branch", initAt in 0 until magiskBranchAt)
    }

    @Test
    fun magiskPayloadParsesSqliteValueAndRestagesStubApk() {
        val magisk = File(assetsDir(), "singularity_magisk.sh").readText()
        assertTrue(
            "singularity_magisk.sh must strip value= from magisk --sqlite output",
            magisk.contains("sed -n 's/^value=//p'"),
        )
        assertTrue(
            "singularity_magisk.sh must re-stage stub.apk before restarting magiskd",
            magisk.contains("restage_stub_apk"),
        )
        assertTrue(
            "singularity_magisk.sh must re-prepare worker dirs on post-fs-data retry",
            magisk.contains("prepare_intlroot_worker"),
        )
    }

    @Test
    fun guardRepairsDbAndStubBeforeRestartingMagiskd() {
        val guard = File(assetsDir(), "guard.sh").readText()
        val startFn = guard.substringAfter("start_magiskd() {").substringBefore("\n}\n")
        assertTrue("start_magiskd must call repair_db_perms", startFn.contains("repair_db_perms"))
        assertTrue("start_magiskd must restage stub.apk", startFn.contains("stub.apk"))
    }

    @Test
    fun sessionResetsStaleMagiskManagerProcess() {
        val session = File(assetsDir(), "session.sh").readText()
        assertTrue(
            "session.sh must force-stop stale Magisk Manager so Superuser tab is not greyed out",
            session.contains("am force-stop \"\$MGR_PKG\""),
        )
    }
}
