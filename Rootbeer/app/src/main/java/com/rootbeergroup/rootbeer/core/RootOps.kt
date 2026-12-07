package com.rootbeergroup.rootbeer.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What the device actually allows, not what the app wishes were true.
 *
 * `available` is only set when `su -c id -u` really returns 0.  A `su` file that
 * exists but cannot run, or a daemon that refuses the request, is reported as
 * unavailable with the reason attached.
 */
data class RootStatus(
    val available: Boolean = false,
    val uid: String = "",
    val implementation: String = "Not detected",
    val suPaths: List<String> = emptyList(),
    val selinuxEnforcing: Boolean? = null,
    val detail: String = "Not checked yet",
    val checkedAt: Long = 0L,
)

object RootOps {

    private val CANDIDATE_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
    )

    suspend fun detect(): RootStatus = withContext(Dispatchers.IO) {
        val enforcing = readSelinux()
        val paths = CANDIDATE_PATHS.filter { File(it).exists() }

        val probe = Shell.run("su -c 'id -u' 2>&1", timeoutMs = 6_000)
        val uid = probe.output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
            .orEmpty()

        if (probe.timedOut) {
            return@withContext RootStatus(
                available = false,
                suPaths = paths,
                selinuxEnforcing = enforcing,
                detail = "su did not answer within 6 s. The root daemon may be waiting " +
                    "for an approval prompt that this app cannot show.",
                checkedAt = System.currentTimeMillis(),
            )
        }
        if (uid != "0") {
            val why = probe.output.ifBlank { "exit ${probe.exitCode}" }
            return@withContext RootStatus(
                available = false,
                uid = uid,
                suPaths = paths,
                selinuxEnforcing = enforcing,
                detail = if (paths.isEmpty()) {
                    "No su binary is present and no root daemon answered. Root is not " +
                        "active for this boot."
                } else {
                    "A su binary exists, but `su -c id -u` returned \"$why\"."
                },
                checkedAt = System.currentTimeMillis(),
            )
        }

        RootStatus(
            available = true,
            uid = uid,
            implementation = detectImplementation(),
            suPaths = paths,
            selinuxEnforcing = enforcing,
            detail = "su returned uid 0.",
            checkedAt = System.currentTimeMillis(),
        )
    }

    /** Runs one command as root. Returns null when root is not usable. */
    suspend fun runAsRoot(command: String, timeoutMs: Long = 10_000): LocalShellResult? =
        withContext(Dispatchers.IO) {
            val probe = Shell.run("su -c 'id -u' 2>&1", timeoutMs = 6_000)
            val uid = probe.output.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
            if (probe.timedOut || uid != "0") return@withContext null
            val escaped = command.replace("'", "'\\''")
            Shell.run("su -c '$escaped'", timeoutMs)
        }

    /** Cheap synchronous check for UI paths that must not flicker. */
    fun suBinaryPresent(): Boolean = CANDIDATE_PATHS.any { File(it).exists() }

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
