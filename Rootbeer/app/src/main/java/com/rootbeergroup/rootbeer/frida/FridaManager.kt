package com.rootbeergroup.rootbeer.frida

import android.content.Context
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.ShellResult
import com.rootbeergroup.rootbeer.core.ActivityLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class FridaStatus(
    val installed: Boolean,
    val running: Boolean,
    val pid: String,
    val binaryPath: String,
    val version: String,
    val deviceAbi: String,
    val logTail: String,
    val detail: String,
)

enum class ElfArch(val label: String, val machine: Int) {
    ARM("arm", 40),
    ARM64("arm64", 183),
    X86("x86", 3),
    X86_64("x86_64", 62),
    UNKNOWN("unknown", -1),
}

/**
 * Frida support is deliberately a thin, explicit wrapper around ADB.
 *
 * ROOTBEER never downloads a Frida build itself and never injects into a
 * process.  The user supplies a binary they obtained from Frida's official
 * releases; the app verifies what it can, copies it to /data/local/tmp only after
 * confirmation, and can always stop and remove it.
 */
class FridaManager(
    private val context: Context,
    private val adb: AdbController,
    private val log: ActivityLog,
) {

    private val remoteName = "frida-server"

    suspend fun status(): FridaStatus = withContext(Dispatchers.IO) {
        runCatching { readStatus() }.getOrElse { error ->
            FridaStatus(
                installed = false,
                running = false,
                pid = "",
                binaryPath = "",
                version = "",
                deviceAbi = "unknown",
                logTail = "",
                detail = "Wireless ADB is not available: ${error.message ?: error.javaClass.simpleName}",
            )
        }
    }

    private suspend fun readStatus(): FridaStatus {
        val abi = adb.shell("getprop ro.product.cpu.abi").output.trim().ifBlank { "unknown" }
        val listing = adb.shell("ls -1 /data/local/tmp/$remoteName* 2>/dev/null")
        val paths = listing.output.lines().map { it.trim() }.filter { it.isNotBlank() }
        val binary = paths.firstOrNull { it.endsWith(remoteName) } ?: paths.firstOrNull()
        val pid = adb.shell("pidof $remoteName 2>/dev/null").output.trim()
        val running = pid.isNotBlank() && pid.all { it.isDigit() || it == ' ' }
        val version = if (binary != null) {
            adb.shell("$binary --version 2>&1").output.lines().firstOrNull()?.trim().orEmpty()
        } else {
            ""
        }
        val logTail = if (binary != null) {
            adb.shell("tail -n 40 /data/local/tmp/$remoteName.log 2>/dev/null")
                .output.trim()
        } else {
            ""
        }
        return FridaStatus(
            installed = binary != null,
            running = running,
            pid = pid,
            binaryPath = binary.orEmpty(),
            version = version,
            deviceAbi = abi,
            logTail = logTail,
            detail = when {
                binary == null -> "No frida-server binary in /data/local/tmp."
                running -> "frida-server is running (pid $pid)."
                else -> "Binary present but not running."
            },
        )
    }

    /** SHA-256 of the exact bytes that will be pushed. */
    fun digestOf(file: File): String = runCatching {
        MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    /**
     * Reads the ELF header so an x86 build cannot be pushed to an arm64 Quest
     * while the UI claims it is fine.
     */
    fun archOf(file: File): ElfArch = runCatching {
        val header = ByteArray(20)
        val read = file.inputStream().use { input -> input.read(header) }
        if (read < 20 || header[0] != 0x7F.toByte() || header[1] != 'E'.code.toByte()) {
            ElfArch.UNKNOWN
        } else {
            val machine = (header[18].toInt() and 0xFF) or ((header[19].toInt() and 0xFF) shl 8)
            ElfArch.entries.firstOrNull { it.machine == machine } ?: ElfArch.UNKNOWN
        }
    }.getOrDefault(ElfArch.UNKNOWN)

    suspend fun install(
        localFile: File,
        expectedDigest: String?,
        onStage: (String) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        val digest = digestOf(localFile)
        if (digest.isBlank()) return@withContext Result.failure(IllegalStateException("Cannot read the file."))
        if (!expectedDigest.isNullOrBlank() && !digest.equals(expectedDigest.trim(), ignoreCase = true)) {
            log.record("FRIDA", "Rejected a Frida binary", "SHA-256 mismatch", ok = false)
            return@withContext Result.failure(
                IllegalStateException("SHA-256 does not match the value you supplied.")
            )
        }
        val arch = archOf(localFile)
        if (arch == ElfArch.UNKNOWN) {
            return@withContext Result.failure(
                IllegalStateException("This file is not an ELF binary.")
            )
        }
        val status = status()
        val deviceArch = deviceArchFor(status.deviceAbi)
        if (deviceArch != ElfArch.UNKNOWN && arch != deviceArch) {
            return@withContext Result.failure(
                IllegalStateException(
                    "The binary is ${arch.label} but this device is ${status.deviceAbi}."
                )
            )
        }
        onStage("Copying to the device")
        val remote = "/data/local/tmp/$remoteName"
        val push = runCatching { adb.push(localFile, remote) }
        if (push.isFailure) {
            return@withContext Result.failure(
                IllegalStateException(
                    "ADB push failed: ${push.exceptionOrNull()?.message ?: "unknown error"}"
                )
            )
        }
        adb.shell("chmod 755 $remote")
        val remoteDigest = adb.shell("sha256sum $remote 2>/dev/null | awk '{print \$1}'")
            .output.trim()
        if (remoteDigest.isNotBlank() && !remoteDigest.equals(digest, ignoreCase = true)) {
            adb.shell("rm -f $remote")
            log.record("FRIDA", "Discarded a corrupted push", "device digest $remoteDigest", ok = false)
            return@withContext Result.failure(
                IllegalStateException("The copy on the device does not match the local file.")
            )
        }
        log.record(
            "FRIDA",
            "Installed frida-server",
            "$remote · ${arch.label} · sha256 ${digest.take(16)}…",
        )
        Result.success("$remote ($arch.label) sha256 ${digest.take(16)}…")
    }

    suspend fun start(): ShellResult = withContext(Dispatchers.IO) {
        val remote = "/data/local/tmp/$remoteName"
        val result = adb.shell(
            "kill \$(pidof $remoteName 2>/dev/null) 2>/dev/null; " +
                "setsid $remote -l 127.0.0.1 > /data/local/tmp/$remoteName.log 2>&1 < /dev/null & " +
                "sleep 1; pidof $remoteName 2>/dev/null"
        )
        val pid = result.output.trim()
        if (pid.isNotBlank()) {
            log.record("FRIDA", "Started frida-server", "pid $pid")
        } else {
            log.record("FRIDA", "frida-server did not start", result.output.take(160), ok = false)
        }
        result
    }

    suspend fun stop(): ShellResult = withContext(Dispatchers.IO) {
        val result = adb.shell(
            "pid=\$(pidof $remoteName 2>/dev/null); if [ -n \"\$pid\" ]; then kill \$pid; fi; " +
                "sleep 1; pidof $remoteName 2>/dev/null"
        )
        val remaining = result.output.trim()
        if (remaining.isBlank()) {
            log.record("FRIDA", "Stopped frida-server")
        } else {
            log.record("FRIDA", "frida-server still running", "pid $remaining", ok = false)
        }
        result
    }

    suspend fun uninstall(): Boolean = withContext(Dispatchers.IO) {
        val result = adb.shell(
            "pid=\$(pidof $remoteName 2>/dev/null); if [ -n \"\$pid\" ]; then kill \$pid; fi; " +
                "rm -f /data/local/tmp/$remoteName /data/local/tmp/$remoteName.log; " +
                "ls /data/local/tmp/$remoteName 2>/dev/null"
        )
        val gone = result.output.isBlank()
        log.record("FRIDA", if (gone) "Removed frida-server" else "Removal incomplete", "", ok = gone)
        gone
    }

    fun deviceArchFor(abi: String): ElfArch = when {
        abi.contains("arm64") -> ElfArch.ARM64
        abi.startsWith("arm") -> ElfArch.ARM
        abi.contains("x86_64") -> ElfArch.X86_64
        abi.startsWith("x86") -> ElfArch.X86
        else -> ElfArch.UNKNOWN
    }
}
