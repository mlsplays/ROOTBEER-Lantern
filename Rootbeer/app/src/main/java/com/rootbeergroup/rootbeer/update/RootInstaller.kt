package com.rootbeergroup.rootbeer.update

import android.util.Log
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.AdbState
import kotlinx.coroutines.delay
import java.io.File

/**
 * Installs a downloaded APK through an already-rooted backend so the user
 * never sees Android's package-installer prompt.
 *
 * The install runs on Rootbeer's ADB connection, not from the app process.
 * `untrusted_app` cannot execute binaries in `/data/local/tmp` (and the Magisk
 * `su` mirror is not always healthy), but the ADB shell can run both the
 * prompt-free Rootbeer daemon (`rb_su`) and Magisk `su`.  Rootbeer only offers
 * Root while ADB is connected, so the same connection is available whenever a
 * silent install is possible.
 *
 * The APK is pushed to `/data/local/tmp` first: the package manager cannot
 * read it from the app's private cache, and that directory already has the
 * SELinux label `pm install` expects.
 */
internal class RootInstaller(private val adb: AdbController) {

    /** Ordered: prompt-free Rootbeer daemon first, Magisk `su` as the fallback. */
    private val backends = listOf(
        RB_SU,
        "/system/bin/su",
        "/debug_ramdisk/su",
    )

    /**
     * The first backend that exists and answers `id -u` as uid 0.
     *
     * Probing stops at the first success: a stale `/system/bin/su` mirror
     * with no magiskd can take adbd down, so it must never be touched when
     * the prompt-free daemon is already answering.  A leftover `rb_su` after
     * a reboot is likewise filtered out, so the updater falls back to the
     * installer prompt only when root is genuinely unavailable.
     */
    suspend fun availableBackend(): String? {
        if (adb.state.value !is AdbState.Connected) return null
        val magiskAlive = runCatching {
            adb.shell("pidof magiskd 2>/dev/null").output.trim().isNotEmpty()
        }.getOrDefault(false)
        for (backend in backends) {
            val present = runCatching {
                adb.shell("test -e $backend 2>/dev/null && echo yes").output
                    .trim() == "yes"
            }.getOrDefault(false)
            if (!present) continue
            if (backend != RB_SU && !magiskAlive) continue
            if (probe(backend)) return backend
        }
        return null
    }

    /** Returns null once `pm` reports success; otherwise an error to show. */
    suspend fun install(apk: File): String? {
        if (!apk.isFile) return "The downloaded update is missing."
        val backend = availableBackend() ?: return "Root is not available."
        return try {
            adb.push(apk, STAGED)
            // Detach from the ADB shell's process group: installing Rootbeer
            // kills this app, and the install must finish after that.  The
            // exit status goes to a file the app can read while it survives.
            adb.shell(
                "rm -f $RC_FILE $LOG_FILE; " +
                    "setsid sh -c '$backend -c \"/system/bin/pm install -r -d " +
                    "--user 0 $STAGED\" > $LOG_FILE 2>&1; " +
                    "echo \$? > $RC_FILE; rm -f $STAGED' " +
                    "< /dev/null > /dev/null 2>&1 & echo ROOTBEER_INSTALL_STARTED"
            )
            pollInstall()
        } catch (e: Exception) {
            Log.w(TAG, "root install failed", e)
            "Could not start the root install: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun probe(backend: String): Boolean = runCatching {
        adb.shell("timeout 8 $backend -c 'id -u' 2>/dev/null").output.trim() == "0"
    }.getOrDefault(false)

    /**
     * Waits for the detached `pm install`.  On success the app is normally
     * killed first; if it survives, the exit status and log are read here.
     */
    private suspend fun pollInstall(): String? {
        repeat((MAX_WAIT_MS / POLL_MS).toInt()) {
            delay(POLL_MS)
            if (adb.state.value !is AdbState.Connected) {
                return "Lost the ADB connection while installing the update."
            }
            val rcText = runCatching {
                adb.shell("cat $RC_FILE 2>/dev/null").output.trim()
            }.getOrDefault("")
            val rc = rcText.toIntOrNull()
            if (rc != null) {
                val log = runCatching {
                    adb.shell("cat $LOG_FILE 2>/dev/null").output
                }.getOrDefault("")
                runCatching { adb.shell("rm -f $RC_FILE $LOG_FILE 2>/dev/null") }
                Log.i(TAG, "pm install rc=$rc: ${log.trim()}")
                return if (rc == 0 && !log.contains("Failure", ignoreCase = true)) {
                    null
                } else {
                    log.lineSequence().lastOrNull { it.isNotBlank() }
                        ?: "pm install failed (exit $rc)"
                }
            }
        }
        return "The root install timed out."
    }

    private companion object {
        private const val TAG = "RootbeerUpdate"
        private const val RB_SU = "/data/local/tmp/rb_su"
        private const val STAGED = "/data/local/tmp/rootbeer-update.apk"
        private const val RC_FILE = "/data/local/tmp/rootbeer-update.rc"
        private const val LOG_FILE = "/data/local/tmp/rootbeer-update.log"
        private const val POLL_MS = 2_000L
        private const val MAX_WAIT_MS = 180_000L
    }
}
