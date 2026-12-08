package com.rootbeergroup.rootbeer.core

import com.rootbeergroup.rootbeer.adb.AdbController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What the device actually allows, not what the app wishes were true.
 *
 * `available` is only set when `su -c id -u` really returns 0, or when the
 * uid-0 Rootbeer daemon answers. A `su` file that exists but cannot run, or a
 * daemon that refuses the request, is reported as unavailable with the reason
 * attached.
 */
data class RootStatus(
    val available: Boolean = false,
    val uid: String = "",
    val implementation: String = "Not detected",
    val suPaths: List<String> = emptyList(),
    val selinuxEnforcing: Boolean? = null,
    val detail: String = "Not checked yet",
    val checkedAt: Long = 0L,
    val viaDaemon: Boolean = false,
)

object RootOps {

    private const val DAEMON = "/data/local/tmp/rb_su"

    private val CANDIDATE_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
    )

    /**
     * [adb] is optional because some callers only have the app's own process.
     * The fallback daemon is reachable through an ADB shell (uid 2000); the app
     * itself is not allowed to connect to that socket. Pass the controller when
     * the caller has one so a daemon-only root session still counts as root.
     */
    suspend fun detect(adb: AdbController? = null): RootStatus = withContext(Dispatchers.IO) {
        val enforcing = readSelinux()
        val paths = CANDIDATE_PATHS.filter { File(it).exists() }

        val probe = Shell.run("su -c 'id -u' 2>&1", timeoutMs = 6_000)
        val uid = firstUid(probe.output)
        if (uid == "0") {
            return@withContext RootStatus(
                available = true,
                uid = uid,
                implementation = detectImplementation(),
                suPaths = paths,
                selinuxEnforcing = enforcing,
                detail = "su returned uid 0.",
                checkedAt = System.currentTimeMillis(),
            )
        }

        val daemonUid = daemonProbe(adb)
        if (daemonUid == "0") {
            return@withContext RootStatus(
                available = true,
                uid = "0",
                implementation = "Rootbeer uid-0 daemon",
                suPaths = paths,
                selinuxEnforcing = enforcing,
                detail = "The uid-0 Rootbeer daemon answered; Magisk su is unavailable " +
                    "on this boot. Root commands run through ${DAEMON}.",
                checkedAt = System.currentTimeMillis(),
                viaDaemon = true,
            )
        }

        if (probe.timedOut) {
            return@withContext RootStatus(
                available = false,
                suPaths = paths,
                selinuxEnforcing = enforcing,
                detail = "su did not answer within 6 s. The root daemon may be waiting " +
                    "for an approval prompt that this app cannot show. " +
                    "Daemon probe: ${daemonUid.ifBlank { "no answer" }}.",
                checkedAt = System.currentTimeMillis(),
            )
        }
        val why = probe.output.ifBlank { "exit ${probe.exitCode}" }
        RootStatus(
            available = false,
            uid = uid,
            suPaths = paths,
            selinuxEnforcing = enforcing,
            detail = if (paths.isEmpty()) {
                "No su binary is present and no root daemon answered ($why). Root is " +
                    "not active for this boot."
            } else {
                "A su binary exists, but `su -c id -u` returned \"$why\"; " +
                    "daemon probe: ${daemonUid.ifBlank { "no answer" }}."
            },
            checkedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Runs one command as root. Returns null when neither su nor the uid-0
     * daemon is usable. When [adb] is present the daemon is invoked through the
     * shell user, which is the only uid the daemon accepts besides root.
     */
    suspend fun runAsRoot(
        command: String,
        timeoutMs: Long = 10_000,
        adb: AdbController? = null,
    ): LocalShellResult? = withContext(Dispatchers.IO) {
        val escaped = command.replace("'", "'\\''")
        val probe = Shell.run("su -c 'id -u' 2>&1", timeoutMs = 6_000)
        if (!probe.timedOut && firstUid(probe.output) == "0") {
            return@withContext Shell.run("su -c '$escaped'", timeoutMs)
        }

        if (adb != null && daemonProbe(adb) == "0") {
            val daemon = runCatching {
                adb.shell(
                    "timeout -k 2 ${(timeoutMs / 1000L).coerceAtLeast(1)} " +
                        "$DAEMON -c '$escaped' 2>&1",
                    timeoutMs = timeoutMs + 5_000L,
                )
            }.getOrNull() ?: return@withContext null
            return@withContext LocalShellResult(daemon.output.trim(), daemon.exitCode)
        }
        null
    }

    /** Cheap synchronous check for UI paths that must not flicker. */
    fun suBinaryPresent(): Boolean = CANDIDATE_PATHS.any { File(it).exists() }

    private suspend fun daemonProbe(adb: AdbController?): String {
        if (adb == null) return ""
        return runCatching {
            adb.shell("timeout -k 2 8 $DAEMON -c 'id -u' 2>/dev/null").output.trim()
        }.getOrDefault("")
    }

    private fun firstUid(output: String): String = output.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
        .orEmpty()

    private fun detectImplementation(): String {
        val magisk = Shell.run("su -c 'magisk -V' 2>/dev/null", timeoutMs = 5_000)
        if (magisk.exitCode == 0 && magisk.output.isNotBlank()) {
            val version = magisk.output.lineSequence().first().trim()
            return "Magisk $version"
        }
        val ksu = Shell.run("su -c 'ksud -V' 2>/dev/null", timeoutMs = 5_000)
        if (ksu.exitCode == 0 && ksu.output.isNotBlank()) {
            return "KernelSU ${ksu.output.lineSequence().first().trim()}"
        }
        val apatch = Shell.run("su -c 'apd -V' 2>/dev/null", timeoutMs = 4_000)
        if (apatch.exitCode == 0 && apatch.output.isNotBlank()) {
            return "APatch ${apatch.output.lineSequence().first().trim()}"
        }
        return "su (implementation not identified)"
    }

    private fun readSelinux(): Boolean? = Shell.readText("/sys/fs/selinux/enforce")?.let {
        when (it.trim()) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }
}
