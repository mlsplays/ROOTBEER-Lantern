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
    val serverUid: String = "",
    val caps: String = "",
    val backend: String = "",
    val privileged: Boolean = false,
)

data class FridaLaunch(
    val ok: Boolean,
    val pid: String = "",
    val backend: String = "",
    val uid: String = "",
    val privileged: Boolean = false,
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
 * Pure capability helpers, kept out of [FridaManager] so they can be unit
 * tested without adb or a device.
 */
object FridaCaps {
    /** CAP_SYS_PTRACE is the capability frida-server needs to attach. */
    const val CAP_SYS_PTRACE = 19

    fun hasCap(capEff: String, bit: Int): Boolean {
        val clean = capEff.trim().removePrefix("0x").removePrefix("0X")
        val value = clean.toULongOrNull(16) ?: return false
        return (value shr bit) and 1UL == 1UL
    }

    fun privileged(uid: String, capEff: String): Boolean =
        uid.trim() == "0" && hasCap(capEff, CAP_SYS_PTRACE)
}

/**
 * Frida support is deliberately a thin, explicit wrapper around ADB.
 *
 * ROOTBEER never downloads a Frida build itself and never injects into a
 * process. The user supplies a binary from Frida's official releases; the app
 * verifies what it can, copies it to /data/local/tmp only after confirmation,
 * and can always stop and remove it.
 *
 * Starting the server through the plain adb shell (uid 2000) is not enough:
 * a shell-owned frida-server cannot attach to other apps, and the shell cannot
 * signal a root-owned process. The server is therefore launched through a root
 * backend and its real uid/capability set is reported.
 *
 * frida-server needs uid 0 and CAP_SYS_PTRACE. Which root backend keeps that
 * capability is firmware-dependent: on the Quest 3 used for this work both the
 * Rootbeer daemon and a Magisk-launched server reported bit 19, but the app
 * probes CapEff instead of assuming either. The daemon is preferred when it
 * qualifies because it never opens Magisk's unrenderable VR approval prompt.
 */
class FridaManager(
    private val context: Context,
    private val adb: AdbController,
    private val log: ActivityLog,
) {

    private val remoteName = "frida-server"

    /** Avoids re-running a failed Magisk probe on every status refresh. */
    @Volatile
    private var magiskDownUntil = 0L

    private data class Backend(
        val name: String,
        val command: String,
        val uid: String,
        val caps: String,
    ) {
        val privileged: Boolean get() = FridaCaps.privileged(uid, caps)
    }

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
        val paths = listing.output.lines().map { it.trim() }
            .filter {
                it.isNotBlank() && !it.endsWith(".log") &&
                    !it.endsWith(".backend") && !it.endsWith(".part")
            }
        val binary = paths.firstOrNull { it.endsWith(remoteName) } ?: paths.firstOrNull()
        // Probing a root backend can touch Magisk's su path, which is exactly
        // what must not happen just to render an empty screen. Only look for a
        // server when a binary could actually be running.
        val backend = if (binary != null) bestBackend() else null
        val pid = if (binary != null) visiblePid(backend) else ""
        val running = pid.isNotBlank()

        val procStatus = if (running) readProcStatus(backend, pid) else ""
        val serverUid = field(procStatus, "Uid")
        val caps = field(procStatus, "CapEff")
        val privileged = FridaCaps.privileged(serverUid, caps)
        // The start script records the backend that actually launched this
        // server; a later probe may prefer a different (also valid) one.
        val marker = if (running) {
            adb.shell("cat /data/local/tmp/$remoteName.backend 2>/dev/null").output.trim()
        } else {
            ""
        }
        val backendName = if (running) {
            marker.ifBlank { backend?.name ?: "shell" }
        } else {
            ""
        }

        val version = if (binary != null) {
            val quoted = "'" + binary.replace("'", "'\\''") + "'"
            adb.shell("$quoted --version 2>&1").output.lines().firstOrNull()?.trim().orEmpty()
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
            serverUid = serverUid,
            caps = caps,
            backend = backendName,
            privileged = privileged,
            detail = detailFor(binary, pid, serverUid, caps, backendName),
        )
    }

    private fun detailFor(
        binary: String?,
        pid: String,
        uid: String,
        caps: String,
        backend: String,
    ): String = when {
        binary == null -> "No frida-server binary in /data/local/tmp."
        pid.isBlank() -> "Binary present but not running."
        FridaCaps.privileged(uid, caps) ->
            "frida-server is running as root with CAP_SYS_PTRACE (pid $pid, via $backend)."
        uid == "0" ->
            "frida-server is running as root but its capability set has no " +
                "CAP_SYS_PTRACE, so it cannot attach to apps. Tap Restart as root " +
                "to try the other backend."
        uid.isNotBlank() ->
            "frida-server is running as uid $uid, not root. It can only inspect " +
                "debuggable apps. Tap Restart as root."
        else -> "frida-server is running (pid $pid)."
    }

    /** SHA-256 of the exact bytes that will be pushed. */
    fun digestOf(file: File): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                md.update(buffer, 0, read)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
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
        val verify = runCatching {
            adb.shell("chmod 755 $remote")
            adb.shell("sha256sum $remote 2>/dev/null | awk '{print \$1}'").output.trim()
        }
        if (verify.isFailure) {
            return@withContext Result.failure(
                IllegalStateException(
                    "ADB command failed after push: ${verify.exceptionOrNull()?.message ?: "unknown error"}"
                )
            )
        }
        val remoteDigest = verify.getOrDefault("")
        if (remoteDigest.isNotBlank() && !remoteDigest.equals(digest, ignoreCase = true)) {
            runCatching { adb.shell("rm -f $remote") }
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
        Result.success("$remote (${arch.label}) sha256 ${digest.take(16)}…")
    }

    /**
     * Starts (or restarts) frida-server as root. The backend is chosen by
     * capability, not by name: the daemon is used whenever a shell launched
     * through it keeps CAP_SYS_PTRACE, otherwise Magisk's su is tried.
     */
    suspend fun start(): FridaLaunch = withContext(Dispatchers.IO) {
        runCatching { startInternal() }.getOrElse { err ->
            val msg = err.message ?: err.javaClass.simpleName
            log.record("FRIDA", "Could not start frida-server", msg, ok = false)
            FridaLaunch(ok = false, detail = "Could not start frida-server: $msg")
        }
    }

    private suspend fun startInternal(): FridaLaunch {
        val binary = "/data/local/tmp/$remoteName"
        val present = adb.shell("test -x $binary && echo yes").output.trim() == "yes"
        if (!present) {
            return FridaLaunch(
                ok = false,
                detail = "Install a frida-server binary first.",
            )
        }
        val backend = bestBackend()
        if (backend == null) {
            log.record("FRIDA", "Could not start frida-server", "no root backend", ok = false)
            return FridaLaunch(
                ok = false,
                detail = "Neither Magisk su nor the Rootbeer daemon answers. Root the " +
                    "headset first; a server started as the adb shell cannot attach to apps.",
            )
        }
        val script = stageScript(START_SCRIPT, shell(buildStartScript()))
        val out = adb.shell(
            "timeout -k 2 25 ${backend.command} 'sh $script ${backend.name}' 2>&1"
        ).output.trim()
        val pid = value(out, "pid")
        val uid = value(out, "uid")
        val caps = value(out, "capeff")
        val privileged = FridaCaps.privileged(uid, caps)
        if (pid.isBlank()) {
            val tail = adb.shell("tail -n 20 /data/local/tmp/$remoteName.log 2>/dev/null")
                .output.trim()
            log.record(
                "FRIDA",
                "frida-server did not start",
                "backend ${backend.name}: ${out.take(160).ifBlank { tail.take(160) }}",
                ok = false,
            )
            return FridaLaunch(
                ok = false,
                backend = backend.name,
                detail = "frida-server did not start through the ${backend.name} backend. " +
                    (tail.ifBlank { out }.take(200)),
            )
        }
        val detail = if (privileged) {
            "frida-server started as root with CAP_SYS_PTRACE (pid $pid, via ${backend.name})."
        } else {
            "frida-server started as uid ${uid.ifBlank { "?" }} (pid $pid) but without " +
                "CAP_SYS_PTRACE; attaches will fail. No backend on this boot exposes it."
        }
        log.record(
            "FRIDA",
            if (privileged) "Started frida-server as root" else "Started limited frida-server",
            "pid $pid · uid ${uid.ifBlank { "?" }} · backend ${backend.name}",
            ok = privileged,
        )
        return FridaLaunch(
            ok = true,
            pid = pid,
            backend = backend.name,
            uid = uid,
            privileged = privileged,
            detail = detail,
        )
    }

    suspend fun stop(): ShellResult = withContext(Dispatchers.IO) {
        runCatching {
            val backend = bestBackend()
            val script = stageScript(STOP_SCRIPT, shell(STOP_SCRIPT_BODY))
            val result = if (backend != null) {
                adb.shell("timeout -k 2 12 ${backend.command} 'sh $script' 2>&1")
            } else {
                adb.shell("timeout -k 2 12 sh $script 2>&1")
            }
            val remaining = result.output.trim()
            if (remaining.contains("stopped")) {
                log.record("FRIDA", "Stopped frida-server", "via ${backend?.name ?: "adb shell"}")
            } else {
                log.record(
                    "FRIDA",
                    "frida-server still running",
                    remaining.take(120).ifBlank { "no answer" },
                    ok = false,
                )
            }
            result
        }.getOrElse { err ->
            val msg = err.message ?: err.javaClass.simpleName
            log.record("FRIDA", "Could not stop frida-server", msg, ok = false)
            ShellResult(msg, -1)
        }
    }

    suspend fun uninstall(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val stopped = stop()
            val stillRunning = stopped.output.contains("still=")
            val backend = bestBackend()
            val command = "rm -f /data/local/tmp/$remoteName /data/local/tmp/$remoteName.log " +
                "/data/local/tmp/$remoteName.backend; " +
                "test -e /data/local/tmp/$remoteName && echo present || echo gone"
            val out = if (backend != null) {
                adb.shell("timeout -k 2 8 ${backend.command} '$command' 2>&1").output
            } else {
                adb.shell("timeout -k 2 8 sh -c '$command' 2>&1").output
            }
            // Deleting the file is not removal if the process survived: without a
            // root backend the shell can unlink a root-owned binary but cannot
            // signal the running server, which would keep attaching until reboot.
            val removed = out.contains("gone") && !stillRunning
            log.record(
                "FRIDA",
                if (removed) "Removed frida-server" else "Removal incomplete",
                if (!removed && stillRunning) "the server is still running" else "",
                ok = removed,
            )
            removed
        }.getOrElse { err ->
            log.record("FRIDA", "Removal failed", err.message ?: err.javaClass.simpleName, ok = false)
            false
        }
    }

    suspend fun clearLog(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val backend = bestBackend()
            val cmd = ": > /data/local/tmp/$remoteName.log 2>/dev/null; chmod 666 /data/local/tmp/$remoteName.log 2>/dev/null"
            if (backend != null) {
                adb.shell("timeout -k 2 8 ${backend.command} '$cmd' 2>&1")
            } else {
                adb.shell("timeout -k 2 8 sh -c '$cmd' 2>&1")
            }
            true
        }.getOrDefault(false)
    }

    fun deviceArchFor(abi: String): ElfArch = when {
        abi.contains("arm64") -> ElfArch.ARM64
        abi.startsWith("arm") -> ElfArch.ARM
        abi.contains("x86_64") -> ElfArch.X86_64
        abi.startsWith("x86") -> ElfArch.X86
        else -> ElfArch.UNKNOWN
    }

    // --- root backends -------------------------------------------------------

    /**
     * Probes a root backend without ever waiting on the unrenderable VR
     * approval prompt. Returns null unless uid 0 is reported.
     */
    private suspend fun probeBackend(name: String, command: String): Backend? {
        val out = runCatching {
            adb.shell("timeout -k 2 6 $command 'id -u; grep ^CapEff: /proc/self/status' 2>/dev/null")
                .output
        }.getOrDefault("")
        val uid = out.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        if (uid != "0") return null
        val caps = out.lineSequence().firstOrNull { it.trim().startsWith("CapEff:") }
            ?.substringAfter("CapEff:")?.trim().orEmpty()
        return Backend(name, command, uid, caps)
    }

    private suspend fun bestBackend(): Backend? {
        // Prefer Magisk (u:r:magisk:s0) when /system/bin/su is present and
        // privileged so frida-server does not run inside u:r:shell:s0. Fall
        // back to the uid-0 daemon whenever Magisk is unavailable or limited.
        val now = System.currentTimeMillis()
        val magisk = if (now >= magiskDownUntil) {
            val suPresent = adb.shell("test -e /system/bin/su && echo yes")
                .output.trim() == "yes"
            if (!suPresent) {
                magiskDownUntil = now + 30_000
                null
            } else {
                probeBackend("magisk", "su -c").also {
                    if (it == null) magiskDownUntil = System.currentTimeMillis() + 30_000
                }
            }
        } else {
            null
        }
        if (magisk?.privileged == true) return magisk
        val daemon = probeBackend("daemon", "$DAEMON -c")
        if (daemon?.privileged == true) return daemon
        return magisk ?: daemon
    }

    private suspend fun visiblePid(backend: Backend?): String {
        val output = if (backend == null) {
            adb.shell("pidof $remoteName 2>/dev/null").output
        } else {
            adb.shell("timeout -k 2 6 ${backend.command} 'pidof $remoteName 2>/dev/null' 2>/dev/null")
                .output
        }
        return output.lineSequence().flatMap { it.trim().split(' ').asSequence() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }.orEmpty()
    }

    private suspend fun readProcStatus(backend: Backend?, pid: String): String = runCatching {
        if (backend != null) {
            adb.shell(
                "timeout -k 2 6 ${backend.command} 'grep -E \"^(Uid|CapEff):\" /proc/$pid/status' 2>/dev/null"
            ).output
        } else {
            adb.shell("grep -E \"^(Uid|CapEff):\" /proc/$pid/status 2>/dev/null").output
        }
    }.getOrDefault("")

    private suspend fun stageScript(name: String, body: String): String {
        val remote = "/data/local/tmp/$name"
        val file = File(context.cacheDir, name)
        file.writeText(body.replace("\r\n", "\n"), Charsets.UTF_8)
        adb.push(file, remote)
        adb.shell("chmod 755 $remote")
        return remote
    }

    /**
     * The generated scripts are raw strings, so `$` would start a Kotlin
     * template. They use the `@@` sentinel instead and are expanded here.
     */
    private fun shell(body: String): String =
        body.trimIndent().replace("@@", "$") + "\n"

    private fun buildStartScript(): String = """
        #!/system/bin/sh
        NAME=frida-server
        BIN=/data/local/tmp/@@NAME
        LOG=/data/local/tmp/@@NAME.log
        BACKEND=@@{1:-unknown}
        for pid in @@(pidof @@NAME 2>/dev/null); do kill "@@pid" 2>/dev/null; done
        sleep 0.3
        rm -rf /data/local/tmp/re.frida.server 2>/dev/null || true
        : > "@@LOG" 2>/dev/null
        chmod 666 "@@LOG" 2>/dev/null
        echo "@@BACKEND" > /data/local/tmp/@@NAME.backend 2>/dev/null
        setsid "@@BIN" -l 127.0.0.1 >>"@@LOG" 2>&1 </dev/null &
        sleep 1
        pid=@@(pidof @@NAME 2>/dev/null | awk '{print @@1}')
        if [ -z "@@pid" ]; then
          echo "start_failed"
          tail -n 20 "@@LOG" 2>/dev/null
          exit 1
        fi
        echo "pid=@@pid"
        echo "uid=@@(awk '/^Uid:/{print @@2}' /proc/@@pid/status 2>/dev/null)"
        echo "capeff=@@(awk '/^CapEff:/{print @@2}' /proc/@@pid/status 2>/dev/null)"
        exit 0
    """

    private fun value(output: String, key: String): String =
        output.lineSequence().firstOrNull { it.startsWith("$key=") }
            ?.substringAfter('=')?.trim().orEmpty()

    /** First value of a `Name:\tvalue` line from /proc/<pid>/status. */
    private fun field(status: String, name: String): String =
        status.lineSequence().firstOrNull { it.trim().startsWith("$name:") }
            ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.firstOrNull().orEmpty()

    companion object {
        private const val DAEMON = "/data/local/tmp/rb_su"
        private const val START_SCRIPT = "rootbeer_frida_start.sh"
        private const val STOP_SCRIPT = "rootbeer_frida_stop.sh"

        private val STOP_SCRIPT_BODY = """
            #!/system/bin/sh
            NAME=frida-server
            for pid in @@(pidof @@NAME 2>/dev/null); do kill "@@pid" 2>/dev/null; done
            sleep 0.5
            for pid in @@(pidof @@NAME 2>/dev/null); do kill -9 "@@pid" 2>/dev/null; done
            sleep 0.2
            pid=@@(pidof @@NAME 2>/dev/null)
            if [ -z "@@pid" ]; then echo stopped; else echo "still=@@pid"; fi
        """
    }
}
