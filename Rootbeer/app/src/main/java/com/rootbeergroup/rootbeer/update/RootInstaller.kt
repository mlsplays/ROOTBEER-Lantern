package com.rootbeergroup.rootbeer.update

import android.util.Log
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.AdbState
import kotlinx.coroutines.delay
import java.io.File

/**
 * Installs a downloaded APK through a root backend (or wireless ADB shell) so
 * the user gets silent OTA updates and can cross versionCode jumps via
 * `pm install -r -d --user 0` without PackageManager denying the update.
 */
internal class RootInstaller(private val adb: AdbController) {

    private val rootBackends = listOf(
        RB_SU,
        "/system/bin/su",
        "/debug_ramdisk/su",
    )

    /**
     * Returns a command prefix (`<su> -c` or empty for plain ADB shell) when
     * ADB is connected, preferring a live root backend so `-d` downgrades work
     * on release builds too.
     */
    suspend fun availableBackend(): String? {
        if (adb.state.value !is AdbState.Connected) return null
        val magiskAlive = runCatching {
            adb.shell("pidof magiskd 2>/dev/null").output.trim().isNotEmpty()
        }.getOrDefault(false)
        for (backend in rootBackends) {
            val present = runCatching {
                adb.shell("test -e $backend 2>/dev/null && echo yes").output.trim() == "yes"
            }.getOrDefault(false)
            if (!present) continue
            if (backend != RB_SU && !magiskAlive) continue
            if (probe(backend)) return backend
        }
        // Plain ADB shell (uid 2000) can still perform silent `pm install -r`
        // (and `-d` on debuggable builds).
        return ADB_SHELL
    }

    /** Returns null once `pm` reports success; otherwise an error to show. */
    suspend fun install(apk: File, allowDowngrade: Boolean = true): String? {
        if (!apk.isFile) return "The downloaded update is missing."
        val backend = availableBackend() ?: return "Wireless ADB is not connected."
        val flags = if (allowDowngrade) "-r -d" else "-r"
        val pmCmd = "/system/bin/pm install $flags --user 0 $STAGED"
        val inner = if (backend == ADB_SHELL) pmCmd else "$backend -c \"$pmCmd\""
        return try {
            adb.push(apk, STAGED)
            // Detach from the ADB shell's process group: replacing Rootbeer
            // kills this app, and the install must finish after that.
            adb.shell(
                "rm -f $RC_FILE $LOG_FILE; " +
                    "setsid sh -c '$inner > $LOG_FILE 2>&1; " +
                    "echo \$? > $RC_FILE; rm -f $STAGED' " +
                    "< /dev/null > /dev/null 2>&1 & echo ROOTBEER_INSTALL_STARTED"
            )
            pollInstall()
        } catch (e: Exception) {
            Log.w(TAG, "silent install failed", e)
            "Could not start the silent install: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun probe(backend: String): Boolean = runCatching {
        adb.shell("timeout -k 2 8 $backend -c 'id -u' 2>/dev/null").output.trim() == "0"
    }.getOrDefault(false)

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
        return "The silent install timed out."
    }

    private companion object {
        private const val TAG = "RootbeerUpdate"
        private const val ADB_SHELL = "__ADB_SHELL__"
        private const val RB_SU = "/data/local/tmp/rb_su"
        private const val STAGED = "/data/local/tmp/rootbeer-update.apk"
        private const val RC_FILE = "/data/local/tmp/rootbeer-update.rc"
        private const val LOG_FILE = "/data/local/tmp/rootbeer-update.log"
        private const val POLL_MS = 2_000L
        private const val MAX_WAIT_MS = 180_000L
    }
}
