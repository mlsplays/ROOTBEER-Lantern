package com.rootbeergroup.rootbeer.frida

import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.core.ActivityLog
import com.rootbeergroup.rootbeer.root.CheckState
import com.rootbeergroup.rootbeer.root.HealthCheck
import com.rootbeergroup.rootbeer.root.MagiskDoctor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class FridaHealthReport(
    val checks: List<HealthCheck>,
    val running: Boolean,
    val portListening: Boolean,
    val backend: String,
    val pid: String,
    val version: String,
    val checkedAt: Long = System.currentTimeMillis(),
) {
    val healthyCount: Int get() = checks.count { it.state == CheckState.OK }
    val allHealthy: Boolean get() = checks.isNotEmpty() && checks.all { it.state == CheckState.OK }
}

data class RunningAppProc(
    val pid: String,
    val name: String,
    val rssKb: Long,
)

data class SystemMonitorSnapshot(
    val batteryPercent: Int?,
    val batteryStatus: String,
    val tempCelsius: Float?,
    val ramUsedMb: Long,
    val ramTotalMb: Long,
    val uptimeLabel: String,
    val topProcs: List<RunningAppProc>,
    val checkedAt: Long = System.currentTimeMillis(),
)

data class FridaRepairResult(
    val ok: Boolean,
    val steps: List<String>,
    val summary: String,
)

/**
 * Live 8-point Frida Server health audit, port 27042 listener probe, 1-tap
 * repair & restart, running target app list, and live headset system monitor.
 */
class FridaDoctor(
    private val adb: AdbController,
    private val frida: FridaManager,
    private val log: ActivityLog? = null,
) {
    suspend fun inspect(): FridaHealthReport = withContext(Dispatchers.IO) {
        if (adb.state.value !is AdbState.Connected) {
            return@withContext FridaHealthReport(
                checks = listOf(
                    HealthCheck(
                        id = "adb",
                        title = "Wireless ADB",
                        value = "disconnected",
                        detail = "Connect wireless ADB first to inspect Frida Server.",
                        state = CheckState.FAIL,
                    )
                ),
                running = false,
                portListening = false,
                backend = "",
                pid = "",
                version = "",
            )
        }

        val status = frida.status()
        val probeScript = """
            BIN=/data/local/tmp/frida-server
            BIN_PERM=${'$'}(stat -c '%a' "${'$'}BIN" 2>/dev/null || echo "")
            BIN_SIZE=${'$'}(stat -c '%s' "${'$'}BIN" 2>/dev/null || echo "0")
            echo "BIN_PERM=${'$'}BIN_PERM"
            echo "BIN_SIZE=${'$'}BIN_SIZE"
            ENF=${'$'}(cat /sys/fs/selinux/enforce 2>/dev/null || echo "?")
            echo "ENF=${'$'}ENF"
            TEMP_DIR=${'$'}(stat -c '%u:%a' /data/local/tmp/re.frida.server 2>/dev/null || echo "absent")
            echo "TEMP_DIR=${'$'}TEMP_DIR"
            TCP4=${'$'}(cat /proc/net/tcp 2>/dev/null | grep -i ':69A2 ' | head -n 5)
            TCP6=${'$'}(cat /proc/net/tcp6 2>/dev/null | grep -i ':69A2 ' | head -n 5)
            echo "TCP4=${'$'}TCP4"
            echo "TCP6=${'$'}TCP6"
            P=${'$'}(pidof frida-server 2>/dev/null | awk '{print ${'$'}1}')
            CTX=""
            if [ -n "${'$'}P" ]; then
              CTX=${'$'}(timeout -k 2 5 /system/bin/su -c "cat /proc/${'$'}P/attr/current 2>/dev/null" 2>/dev/null | tr -d '\0\r\n')
              if [ -z "${'$'}CTX" ]; then
                CTX=${'$'}(timeout -k 2 5 /data/local/tmp/rb_su -c "cat /proc/${'$'}P/attr/current 2>/dev/null" 2>/dev/null | tr -d '\0\r\n')
              fi
              if [ -z "${'$'}CTX" ]; then
                CTX=${'$'}(cat "/proc/${'$'}P/attr/current" 2>/dev/null | tr -d '\0\r\n')
              fi
            fi
            echo "CTX=${'$'}CTX"
        """.trimIndent()

        val raw = runCatching { adb.shell(probeScript, timeoutMs = 15_000).output }.getOrDefault("")
        val map = MagiskDoctor.parseKeyValues(raw)

        val binPerm = map["BIN_PERM"].orEmpty()
        val binSize = map["BIN_SIZE"]?.toLongOrNull() ?: 0L
        val enf = map["ENF"].orEmpty()
        val tempDir = map["TEMP_DIR"].orEmpty()
        val ctx = map["CTX"].orEmpty()
        val portListening = isPortListening(map["TCP4"].orEmpty() + "\n" + map["TCP6"].orEmpty())
        val executable = binPerm.isNotEmpty() && (binPerm.lastOrNull() in listOf('1', '3', '5', '7'))

        val checks = listOf(
            HealthCheck(
                id = "binary",
                title = "frida-server binary",
                value = if (status.installed) {
                    "${status.version.ifBlank { "installed" }} (${binSize / (1024 * 1024)} MB)"
                } else {
                    "not installed"
                },
                detail = when {
                    !status.installed -> "Install an arm64 frida-server binary in Tools → Frida server."
                    !executable -> "Binary exists at ${status.binaryPath} but is not executable (mode $binPerm). Tap Repair."
                    else -> "${status.binaryPath} · ABI ${status.deviceAbi} · mode $binPerm."
                },
                state = when {
                    !status.installed -> CheckState.FAIL
                    !executable -> CheckState.WARN
                    else -> CheckState.OK
                },
            ),
            HealthCheck(
                id = "process",
                title = "Server process",
                value = if (status.running) "PID ${status.pid}" else "stopped",
                detail = if (status.running) "frida-server is running via ${status.backend.ifBlank { "unknown" }}."
                else "frida-server is not running. Tap Repair & Restart Frida to start it as root.",
                state = if (status.running) CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "uid",
                title = "Root privilege (uid)",
                value = if (status.running) "uid ${status.serverUid.ifBlank { "?" }}" else "—",
                detail = when {
                    !status.running -> "Start frida-server to verify uid 0."
                    status.serverUid == "0" -> "Running as uid 0 (root)."
                    else -> "Running as uid ${status.serverUid.ifBlank { "?" }} (non-root) — cannot attach to release apps. Tap Repair."
                },
                state = when {
                    !status.running -> CheckState.WARN
                    status.serverUid == "0" -> CheckState.OK
                    else -> CheckState.FAIL
                },
            ),
            HealthCheck(
                id = "ptrace",
                title = "CAP_SYS_PTRACE capability",
                value = when {
                    !status.running -> "—"
                    status.privileged -> "granted"
                    else -> "missing"
                },
                detail = when {
                    !status.running -> "Start frida-server to probe CapEff."
                    status.privileged -> "Server holds CAP_SYS_PTRACE and can attach to installed Quest apps."
                    else -> "CAP_SYS_PTRACE is absent — attaches will fail. Tap Repair to relaunch on the best backend."
                },
                state = when {
                    !status.running -> CheckState.WARN
                    status.privileged -> CheckState.OK
                    else -> CheckState.FAIL
                },
            ),
            HealthCheck(
                id = "selinux",
                title = "SELinux domain & mode",
                value = buildString {
                    append(if (enf == "0") "Permissive" else if (enf == "1") "Enforcing" else "?")
                    if (ctx.isNotBlank()) append(" · $ctx")
                },
                detail = when {
                    enf == "0" && ctx.contains("magisk") -> "Running in unrestricted u:r:magisk:s0 domain (Permissive)."
                    enf == "0" && status.running -> "Permissive mode active (${ctx.ifBlank { "domain unreadable" }}). Magisk backend is preferred when available."
                    enf == "1" -> "SELinux is Enforcing — attaches may be blocked by SELinux policy."
                    else -> "Could not read SELinux mode."
                },
                state = when {
                    enf == "0" && (ctx.contains("magisk") || !status.running) -> CheckState.OK
                    enf == "0" -> CheckState.WARN
                    else -> CheckState.FAIL
                },
            ),
            HealthCheck(
                id = "port",
                title = "Port 127.0.0.1:27042",
                value = if (portListening) "listening (0x69A2)" else "not listening",
                detail = if (portListening) "TCP port 27042 is open and accepting Frida client connections."
                else "Nothing is listening on port 27042. Start or repair frida-server.",
                state = if (portListening) CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "tempdir",
                title = "re.frida.server temp dir",
                value = when {
                    tempDir == "absent" -> "clean (absent)"
                    tempDir.startsWith("0:") -> "root-owned ($tempDir)"
                    else -> "non-root ($tempDir)"
                },
                detail = when {
                    tempDir == "absent" || tempDir.startsWith("0:") ->
                        "No conflicting shell-owned temp directory."
                    else ->
                        "Owned by uid ${tempDir.substringBefore(':')} — can cause EACCES without CAP_DAC_OVERRIDE. Tap Repair to clear it."
                },
                state = if (tempDir == "absent" || tempDir.startsWith("0:")) CheckState.OK else CheckState.WARN,
            ),
        )

        FridaHealthReport(
            checks = checks,
            running = status.running,
            portListening = portListening,
            backend = status.backend,
            pid = status.pid,
            version = status.version,
        )
    }

    suspend fun repairAndRestart(onStep: (String) -> Unit = {}): FridaRepairResult =
        withContext(Dispatchers.IO) {
            val steps = mutableListOf<String>()
            fun record(msg: String) {
                steps += msg
                onStep(msg)
            }
            if (adb.state.value !is AdbState.Connected) {
                return@withContext FridaRepairResult(
                    false,
                    listOf("Wireless ADB is not connected."),
                    "Connect wireless ADB first.",
                )
            }

            record("Stopping any running frida-server instances…")
            frida.stop()

            record("Clearing stale /data/local/tmp/re.frida.server & fixing binary permissions…")
            runCatching {
                adb.shell(
                    "rm -rf /data/local/tmp/re.frida.server 2>/dev/null; " +
                        "chmod 755 /data/local/tmp/frida-server 2>/dev/null; " +
                        ": > /data/local/tmp/frida-server.log 2>/dev/null; " +
                        "chmod 666 /data/local/tmp/frida-server.log 2>/dev/null"
                )
            }

            record("Starting frida-server on the best root backend (preferring Magisk u:r:magisk:s0)…")
            val launch = frida.start()
            record(launch.detail)

            val post = inspect()
            if (post.portListening) {
                record("Confirmed TCP listener active on 127.0.0.1:27042 (PID ${post.pid}).")
            } else if (launch.ok) {
                record("Warning: frida-server started (PID ${launch.pid}) but port 27042 was not detected yet.")
            }

            val ok = launch.ok && launch.privileged && post.portListening
            val summary = if (ok) {
                "Frida Server healthy on ${launch.backend} (PID ${launch.pid}, port 27042)."
            } else {
                launch.detail
            }
            log?.record("FRIDA", "Frida Doctor repair", summary, ok = ok)
            FridaRepairResult(ok, steps, summary)
        }

    suspend fun listRunningApps(): List<RunningAppProc> = withContext(Dispatchers.IO) {
        if (adb.state.value !is AdbState.Connected) return@withContext emptyList()
        val raw = runCatching {
            adb.shell(
                "ps -A -o PID,RSS,NAME 2>/dev/null | grep -E ' [a-zA-Z0-9_]+\\.[a-zA-Z0-9_.]+' | head -n 40"
            ).output
        }.getOrDefault("")
        parseProcList(raw).filterNot { proc ->
            proc.name.startsWith("com.android.") ||
                proc.name.startsWith("android.") ||
                proc.name.startsWith("com.oculus.system")
        }.take(20)
    }

    suspend fun readSystemMonitor(): SystemMonitorSnapshot? = withContext(Dispatchers.IO) {
        if (adb.state.value !is AdbState.Connected) return@withContext null
        val script = """
            BATT=${'$'}(cat /sys/class/power_supply/battery/capacity 2>/dev/null | tr -d '\r')
            BSTAT=${'$'}(cat /sys/class/power_supply/battery/status 2>/dev/null | tr -d '\r')
            TEMP=${'$'}(cat /sys/class/thermal/thermal_zone0/temp 2>/dev/null | tr -d '\r')
            MEM_TOT=${'$'}(awk '/^MemTotal:/{print ${'$'}2}' /proc/meminfo 2>/dev/null)
            MEM_AV=${'$'}(awk '/^MemAvailable:/{print ${'$'}2}' /proc/meminfo 2>/dev/null)
            UP=${'$'}(awk '{print int(${'$'}1)}' /proc/uptime 2>/dev/null)
            echo "BATT=${'$'}BATT"
            echo "BSTAT=${'$'}BSTAT"
            echo "TEMP=${'$'}TEMP"
            echo "MEM_TOT=${'$'}MEM_TOT"
            echo "MEM_AV=${'$'}MEM_AV"
            echo "UP=${'$'}UP"
            echo "__PROCS__"
            ps -A -o PID,RSS,NAME 2>/dev/null | sort -k2 -rn | head -n 8
        """.trimIndent()
        val raw = runCatching { adb.shell(script, timeoutMs = 10_000).output }.getOrDefault("")
        if (raw.isBlank()) return@withContext null
        parseMonitor(raw)
    }

    companion object {
        /** Hex port 27042 = 0x69A2, TCP_LISTEN state = 0A in /proc/net/tcp(6). */
        internal fun isPortListening(procNetTcp: String): Boolean =
            procNetTcp.lineSequence().any { line ->
                val parts = line.trim().split(Regex("\\s+"))
                parts.size >= 4 &&
                    parts[1].endsWith(":69A2", ignoreCase = true) &&
                    parts[3].equals("0A", ignoreCase = true)
            }

        internal fun parseProcList(raw: String): List<RunningAppProc> =
            raw.lineSequence().mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size < 3) return@mapNotNull null
                val pid = parts[0]
                if (!pid.all(Char::isDigit)) return@mapNotNull null
                val rss = parts[1].toLongOrNull() ?: 0L
                val name = parts[2]
                RunningAppProc(pid, name, rss)
            }.sortedByDescending { it.rssKb }.toList()

        internal fun parseMonitor(raw: String): SystemMonitorSnapshot {
            val header = raw.substringBefore("__PROCS__")
            val procsPart = raw.substringAfter("__PROCS__", "")
            val map = MagiskDoctor.parseKeyValues(header)
            val batt = map["BATT"]?.toIntOrNull()
            val bstat = map["BSTAT"].orEmpty().ifBlank { "Unknown" }
            val rawTemp = map["TEMP"]?.toFloatOrNull()
            val tempC = when {
                rawTemp == null -> null
                rawTemp > 200f -> rawTemp / 1000f
                else -> rawTemp
            }
            val totalKb = map["MEM_TOT"]?.toLongOrNull() ?: 0L
            val availKb = map["MEM_AV"]?.toLongOrNull() ?: 0L
            val usedMb = ((totalKb - availKb).coerceAtLeast(0L)) / 1024L
            val totalMb = totalKb / 1024L
            val upSec = map["UP"]?.toLongOrNull() ?: 0L
            val hours = upSec / 3600
            val mins = (upSec % 3600) / 60
            val uptimeLabel = if (hours > 0) "${hours}h ${mins}m" else "${mins}m ${upSec % 60}s"
            return SystemMonitorSnapshot(
                batteryPercent = batt,
                batteryStatus = bstat,
                tempCelsius = tempC,
                ramUsedMb = usedMb,
                ramTotalMb = totalMb,
                uptimeLabel = uptimeLabel,
                topProcs = parseProcList(procsPart).take(6),
            )
        }
    }
}
