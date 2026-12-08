package com.rootbeergroup.rootbeer.frida

import android.content.Context
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.ShellResult
import com.rootbeergroup.rootbeer.core.ActivityLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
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

/** One asset from Frida's official GitHub release, picked for this ABI. */
data class FridaRelease(
    val version: String,
    val assetName: String,
    val downloadUrl: String,
    val arch: String,
    /** `sha256:<hex>` reported by GitHub for the archive, when available. */
    val sha256: String = "",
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
 * Frida support is a thin, explicit wrapper around ADB.
 *
 * ROOTBEER fetches frida-server only from Frida's official GitHub releases and
 * never injects into a process. The downloaded archive is checked against
 * GitHub's SHA-256 digest when present, the decompressed ELF must match this
 * device's ABI, and the pushed copy is verified again before it is used. The
 * server can always be stopped and removed.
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

    /**
     * Looks up Frida's newest official release and selects the Android
     * frida-server asset that matches this headset's ABI. Assets are `.xz`, so
     * the caller decompresses before installing.
     */
    suspend fun latestRelease(): Result<FridaRelease> = withContext(Dispatchers.IO) {
        runCatching {
            val abi = runCatching { adb.shell("getprop ro.product.cpu.abi").output.trim() }
                .getOrDefault("")
                .ifBlank { android.os.Build.SUPPORTED_ABIS?.firstOrNull().orEmpty() }
            val arch = when {
                abi.contains("arm64") -> "arm64"
                abi.startsWith("arm") -> "arm"
                abi.contains("x86_64") -> "x86_64"
                abi.startsWith("x86") -> "x86"
                else -> error("Unsupported device ABI: ${abi.ifBlank { "unknown" }}")
            }
            val conn = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Rootbeer-Android")
            }
            val text = try {
                if (conn.responseCode !in 200..299) {
                    error("GitHub returned HTTP ${conn.responseCode}")
                }
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            val json = JSONObject(text)
            val version = json.optString("tag_name").trim()
            if (version.isBlank()) error("Frida's latest release has no tag")
            val wanted = "frida-server-$version-android-$arch.xz"
            val assets = json.optJSONArray("assets")
            var url: String? = null
            var digest = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name") == wanted) {
                        url = asset.optString("browser_download_url")
                        digest = asset.optString("digest")
                        break
                    }
                }
            }
            FridaRelease(
                version = version,
                assetName = wanted,
                downloadUrl = requireNotNull(url) {
                    "Frida $version does not publish $wanted"
                },
                arch = arch,
                sha256 = digest.removePrefix("sha256:").trim(),
            )
        }
    }

    /**
     * Downloads the newest frida-server, decompresses it, verifies the ELF
     * architecture, and installs it to `/data/local/tmp/frida-server` through
     * the same checked path as a manual import.
     */
    suspend fun installLatest(onStage: (String) -> Unit): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val release = latestRelease().getOrThrow()
                onStage("Downloading Frida ${release.version} (${release.arch})")
                val archive = File(context.cacheDir, release.assetName)
                download(release.downloadUrl, archive)
                if (release.sha256.isNotBlank()) {
                    val actual = digestOf(archive)
                    if (!actual.equals(release.sha256, ignoreCase = true)) {
                        archive.delete()
                        error("Frida archive SHA-256 does not match GitHub's digest.")
                    }
                }
                onStage("Extracting frida-server")
                val binary = File(context.cacheDir, "frida-server-${release.version}")
                XZInputStream(archive.inputStream().buffered()).use { input ->
                    binary.outputStream().use { output -> input.copyTo(output) }
                }
                runCatching { archive.delete() }
                val result = try {
                    install(binary, expectedDigest = null, onStage = onStage)
                } finally {
                    runCatching { binary.delete() }
                }
                result.getOrThrow()
            }
        }

    private fun download(url: String, target: File) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Rootbeer-Android")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("Download failed with HTTP ${conn.responseCode}")
            }
            val expected = conn.contentLengthLong
            conn.inputStream.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            if (expected > 0 && target.length() != expected) {
                target.delete()
                error("Download stopped at ${target.length()} of $expected bytes")
            }
        } finally {
            conn.disconnect()
        }
    }

    /** SHA-256 of the exact bytes that will be pushed, streamed to bound memory. */
    fun digestOf(file: File): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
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
        // Replacing a mapped executable in place fails with ETXTBSY, so an
        // upgrade/reinstall stops the old server first instead of reporting a
        // confusing push error.
        if (status.running) {
            onStage("Stopping the running server")
            stop()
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
        Result.success("$remote (${arch.label}) sha256 ${digest.take(16)}…")
    }

    /**
     * The payload can land uid 0 without CAP_DAC_OVERRIDE, and
     * `/data/local/tmp` is 0771 shell:shell. Make the shell user open up the
     * directory and pre-create the log/backend files, otherwise the root child
     * cannot create its own log and the server never starts.
     */
    private suspend fun prepareWritableTemp() {
        val logPath = "/data/local/tmp/$remoteName.log"
        val backend = "/data/local/tmp/$remoteName.backend"
        // The shell user owns /data/local/tmp, so it can create these. 0666
        // lets the root child truncate them even without CAP_DAC_OVERRIDE.
        adb.shell(
            ": > $logPath 2>/dev/null; chmod 666 $logPath 2>/dev/null; " +
                ": > $backend 2>/dev/null; chmod 666 $backend 2>/dev/null; true"
        )
    }

    /**
     * Frida initialises ART to spawn app processes, and ART aborts when
     * BOOTCLASSPATH/DEX2OATBOOTCLASSPATH are missing. The Rootbeer daemon
     * starts with a sanitised environment, so capture the adb shell's values
     * and bake them into the root-launched script.
     */
    private suspend fun androidRuntimeEnv(): String {
        val keys = listOf(
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_ART_ROOT",
            "ANDROID_TZDATA_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_STORAGE",
            "SYSTEMSERVERCLASSPATH",
        )
        return keys.mapNotNull { key ->
            val value = runCatching { adb.shell("printenv $key").output.trim() }
                .getOrDefault("")
            if (value.isBlank()) null else "export $key='${value.replace("'", "'\\''")}'"
        }.joinToString("\n")
    }

    /**
     * Starts (or restarts) frida-server as root. The backend is chosen by
     * capability, not by name: the daemon is used whenever a shell launched
     * through it keeps CAP_SYS_PTRACE, otherwise Magisk's su is tried.
     */
    suspend fun start(): FridaLaunch = withContext(Dispatchers.IO) {
        val binary = "/data/local/tmp/$remoteName"
        val present = adb.shell("test -x $binary && echo yes").output.trim() == "yes"
        if (!present) {
            return@withContext FridaLaunch(
                ok = false,
                detail = "Install a frida-server binary first.",
            )
        }
        val backend = bestBackend()
        if (backend == null) {
            log.record("FRIDA", "Could not start frida-server", "no root backend", ok = false)
            return@withContext FridaLaunch(
                ok = false,
                detail = "Neither Magisk su nor the Rootbeer daemon answers. Root the " +
                    "headset first; a server started as the adb shell cannot attach to apps.",
            )
        }
        // On this headset the exploit can land uid 0 without CAP_DAC_OVERRIDE.
        // /data/local/tmp is shell-owned, so the root child cannot create its
        // log or backend marker unless the shell user pre-creates them.
        prepareWritableTemp()
        val env = androidRuntimeEnv()
        val startBody = shell(buildStartScript()).replace("#ENVLINES#", env)
        val script = stageScript(START_SCRIPT, startBody)
        // Run the launcher detached. The daemon backend keeps the adb client
        // attached for as long as the server lives, so a foreground script
        // would block until the timeout even though frida is already up.
        val out = adb.shell(
            "timeout 10 ${backend.command} 'setsid sh $script ${backend.name} " +
                ">/dev/null 2>&1 &' 2>&1"
        ).output.trim()
        val pid = value(out, "pid")
        val uid = value(out, "uid")
        val caps = value(out, "capeff")
        val privileged = FridaCaps.privileged(uid, caps)
        if (pid.isBlank()) {
            // The daemon backend holds the adb client open while the detached
            // server runs, so `timeout 25` can expire after frida is already
            // listening and swallow the script's `pid=` line.  Poll for the
            // process before calling that a failure.
            val live = awaitRunning()
            if (live != null) {
                log.record(
                    "FRIDA",
                    if (live.privileged) "Started frida-server as root"
                    else "Started limited frida-server",
                    "pid ${live.pid} · uid ${live.serverUid.ifBlank { "?" }} · " +
                        "backend ${live.backend}",
                    ok = live.privileged,
                )
                return@withContext FridaLaunch(
                    ok = true,
                    pid = live.pid,
                    backend = live.backend,
                    uid = live.serverUid,
                    privileged = live.privileged,
                    detail = if (live.privileged) {
                        "frida-server started as root with CAP_SYS_PTRACE " +
                            "(pid ${live.pid}, via ${live.backend})."
                    } else {
                        "frida-server started as uid ${live.serverUid.ifBlank { "?" }} " +
                            "(pid ${live.pid}) but without CAP_SYS_PTRACE; attaches " +
                            "will fail."
                    },
                )
            }
            val tail = adb.shell("tail -n 20 /data/local/tmp/$remoteName.log 2>/dev/null")
                .output.trim()
            log.record(
                "FRIDA",
                "frida-server did not start",
                "backend ${backend.name}: ${out.take(160).ifBlank { tail.take(160) }}",
                ok = false,
            )
            return@withContext FridaLaunch(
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
        FridaLaunch(
            ok = true,
            pid = pid,
            backend = backend.name,
            uid = uid,
            privileged = privileged,
            detail = detail,
        )
    }

    /**
     * Polls the device after a start command whose reply may have been cut
     * short.  Returns the first status that reports a live server, or null.
     */
    private suspend fun awaitRunning(attempts: Int = 24): FridaStatus? {
        repeat(attempts) {
            delay(300)
            val live = runCatching { readStatus() }.getOrNull()
            if (live?.running == true) return live
        }
        return null
    }

    suspend fun stop(): ShellResult = withContext(Dispatchers.IO) {
        val backend = bestBackend()
        val script = stageScript(STOP_SCRIPT, shell(STOP_SCRIPT_BODY))
        val result = if (backend != null) {
            adb.shell("timeout 12 ${backend.command} 'sh $script' 2>&1")
        } else {
            adb.shell("timeout 12 sh $script 2>&1")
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
    }

    suspend fun uninstall(): Boolean = withContext(Dispatchers.IO) {
        val stopped = stop()
        val stillRunning = stopped.output.contains("still=")
        // The shell user owns /data/local/tmp, so it can unlink these files
        // even when the root child lacks CAP_DAC_OVERRIDE.
        val command = "rm -f /data/local/tmp/$remoteName /data/local/tmp/$remoteName.log " +
            "/data/local/tmp/$remoteName.backend; " +
            "test -e /data/local/tmp/$remoteName && echo present || echo gone"
        val out = adb.shell("timeout 8 sh -c '$command' 2>&1").output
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
            adb.shell("timeout 6 $command 'id -u; grep ^CapEff: /proc/self/status' 2>/dev/null")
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
        val daemon = probeBackend("daemon", "$DAEMON -c")
        if (daemon?.privileged == true) return daemon
        // Only try Magisk while its su path exists. Probing a missing or dead
        // su can spawn the approval path that never renders on this headset;
        // a negative result is also cached briefly so a screen refresh does
        // not repeat it.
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
        return daemon ?: magisk
    }

    private suspend fun visiblePid(backend: Backend?): String {
        val output = if (backend == null) {
            adb.shell("pidof $remoteName 2>/dev/null").output
        } else {
            adb.shell("timeout 6 ${backend.command} 'pidof $remoteName 2>/dev/null' 2>/dev/null")
                .output
        }
        return output.lineSequence().flatMap { it.trim().split(' ').asSequence() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }.orEmpty()
    }

    private suspend fun readProcStatus(backend: Backend?, pid: String): String = runCatching {
        if (backend != null) {
            adb.shell(
                "timeout 6 ${backend.command} 'grep -E \"^(Uid|CapEff):\" /proc/$pid/status' 2>/dev/null"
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
        #ENVLINES#
        NAME=frida-server
        BIN=/data/local/tmp/@@NAME
        LOG=/data/local/tmp/@@NAME.log
        BACKEND=@@{1:-unknown}
        for pid in @@(pidof @@NAME 2>/dev/null); do kill "@@pid" 2>/dev/null; done
        sleep 0.3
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
        private const val RELEASE_API = "https://api.github.com/repos/frida/frida/releases/latest"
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
