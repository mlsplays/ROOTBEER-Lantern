package com.rootbeergroup.rootbeer.root

import android.content.Context
import android.os.Build
import android.util.Log
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.adb.ShellResult
import com.rootbeergroup.rootbeer.core.ActivityLog
import com.rootbeergroup.rootbeer.data.DefaultSuPolicy
import com.rootbeergroup.rootbeer.data.RootPayload
import com.rootbeergroup.rootbeer.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RootSession(
    private val context: Context,
    private val adb: AdbController,
    private val settings: SettingsStore,
    private val activity: ActivityLog? = null,
) {
    enum class Phase { IDLE, ROOTING, DONE, FAILED }

    data class LogLine(val time: String, val tag: String, val message: String)

    data class UiState(
        val phase: Phase = Phase.IDLE,
        val logs: List<LogLine> = emptyList(),
        val progress: String = "",
        val rooted: Boolean = false,
        val detail: String = "",
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            val finished = withTimeoutOrNull(FLOW_TIMEOUT_MS) { execute() }
            if (finished == null) {
                // The blocking ADB calls may still be finishing, but the UI
                // must not stay on "Rooting" forever. The detached exploit is
                // deliberately left running (never kill a parked timer).
                log("ERR", "Root session timed out after ${FLOW_TIMEOUT_MS / 60_000} minutes.")
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        progress = "Timed out",
                        error = "The root session timed out. Reconnect and tap Retry; " +
                            "the exploit process (if any) was left running on purpose.",
                    )
                }
            }
        }
    }

    /** Clears a ROOTING badge left behind by a process that was killed. */
    fun recoverOrphaned() {
        if (job?.isActive == true) return
        _state.update { current ->
            if (current.phase == Phase.ROOTING) {
                current.copy(
                    phase = Phase.FAILED,
                    progress = "Idle",
                    error = "The previous root session ended unexpectedly. Tap Retry.",
                )
            } else {
                current
            }
        }
    }

    /** Cancels monitoring and clears the card. The detached exploit is untouched. */
    fun reset() {
        job?.cancel(CancellationException("reset by user"))
        job = null
        _state.value = UiState()
    }

    /**
     * Stops watching the session without killing anything. The exploit parks on
     * purpose after a plant, so killing it would leave the device worse than
     * letting it finish; this only ends the UI session.
     */
    fun cancel() {
        val active = job
        job = null
        active?.cancel(CancellationException("cancelled by user"))
        if (_state.value.phase == Phase.ROOTING) {
            log("WARN", "Root session cancelled by the user. A detached exploit, if one " +
                "started, is still running on purpose.")
            _state.update {
                it.copy(
                    phase = Phase.FAILED,
                    progress = "Cancelled",
                    error = "Cancelled. If the exploit had already started, reboot the " +
                        "headset before trying again.",
                )
            }
        }
    }

    /** Cheap read-only check so a still-rooted boot shows up without rerunning the exploit. */
    suspend fun checkRootStatus() {
        if (job?.isActive == true) return
        if (adb.state.value !is AdbState.Connected) return
        val probe = probeRoot()
        if (!probe.rooted) {
            if (probeKugelShell().contains("uid=0")) {
                log("OK", "Kugel root shell is active for this boot Â· 127.0.0.1:4444")
                _state.update {
                    it.copy(
                        phase = Phase.DONE,
                        rooted = true,
                        progress = "Root active (Kugel)",
                        detail = "uid 0 Â· Kugel Â· root shell 127.0.0.1:4444",
                        error = null,
                    )
                }
            }
            return
        }
        if (probe.viaDaemon) {
            log("OK", "Root is already active for this boot Â· uid-0 daemon Â· ${probe.mode}")
            _state.update {
                it.copy(
                    phase = Phase.DONE,
                    rooted = true,
                    progress = "Root active (daemon)",
                    detail = "uid 0 Â· Rootbeer daemon (Magisk unavailable)",
                    error = null,
                )
            }
            return
        }
        log("OK", "Root is already active for this boot Â· magiskd ${probe.magiskd.ifBlank { "?" }} Â· ${probe.mode}")
        _state.update {
            it.copy(
                phase = Phase.DONE,
                rooted = true,
                progress = "Root active",
                detail = "uid 0 Â· magiskd ${probe.magiskd.ifBlank { "?" }} Â· ${probe.mode}",
                error = null,
            )
        }
    }

    /**
     * Reads the Magisk su policy table. Values follow Magisk's SuPolicy enum:
     * 0 = ask, 1 = deny, 2 = allow, 3 = restricted. Missing rows mean "ask".
     *
     * The command runs as the adb shell user (uid 2000), which the payload
     * seeds as an allowed su client, so this never blocks on a VR prompt.
     */
    suspend fun listRootPolicies(): Result<Map<Int, Int>> = runCatching {
        requireAdb()
        val raw = adb.shell(
            "timeout -k 2 15 su -c 'magisk --sqlite \"SELECT uid,policy FROM policies\"' 2>&1 " +
                "&& echo __POLICY_OK__ || echo __POLICY_FAIL__"
        ).output
        policyFailure(raw)?.let { error(it) }
        parsePolicies(raw)
    }

    /** Writes one su policy row. [policy] is one of the POLICY_* constants. */
    suspend fun setRootPolicy(uid: Int, policy: Int): Result<Unit> = runCatching {
        requireAdb()
        val sql = if (policy == POLICY_ASK) {
            "DELETE FROM policies WHERE uid=$uid"
        } else {
            "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) " +
                "VALUES($uid,$policy,0,1,0)"
        }
        val raw = adb.shell(
            "timeout -k 2 15 su -c 'magisk --sqlite \"$sql\"' 2>&1 " +
                "&& echo __POLICY_OK__ || echo __POLICY_FAIL__"
        ).output
        policyFailure(raw)?.let { error(it) }
    }

    private fun requireAdb() {
        if (adb.state.value !is AdbState.Connected) {
            error("Wireless ADB is not connected")
        }
    }

    private fun policyFailure(raw: String): String? {
        val text = raw.trim()
        val lower = text.lowercase(Locale.US)
        val ok = lower.contains("__policy_ok__")
        val failed = lower.contains("__policy_fail__")
        if (text.isEmpty() || (!ok && !failed)) {
            return "Magisk did not respond in time; check that Magisk is running"
        }
        return when {
            lower.contains("inaccessible or not found") ->
                "Magisk is not running on this boot â€” root with Magisk first"
            lower.contains("root is required") ->
                "Magisk refused the request; the root session may have ended"
            lower.contains("permission denied") ->
                "Magisk denied the policy update"
            lower.contains("no such table") ->
                "Magisk's su database is not initialized yet"
            lower.contains("syntax error") ->
                "Magisk rejected the policy query"
            failed && lower.contains("usage: magisk") ->
                "Magisk did not accept the policy command"
            failed ->
                "Magisk is not running on this boot â€” root with Magisk first"
            else -> null
        }
    }

    private fun parsePolicies(raw: String): Map<Int, Int> {
        val uidRe = Regex("""uid=(\d+)""")
        val policyRe = Regex("""policy=(\d+)""")
        val result = LinkedHashMap<Int, Int>()
        raw.lineSequence().forEach { line ->
            val uid = uidRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            val policy = policyRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            result[uid] = policy
        }
        return result
    }

    private data class RootProbe(
        val rooted: Boolean,
        val magiskd: String,
        val enforce: String,
        val suPath: String,
        val suUid: String,
        val daemonUid: String = "",
    ) {
        val viaDaemon: Boolean get() = daemonUid == "0" && suUid != "0"
        val mode: String get() = if (enforce == "0") "Permissive" else "Enforcing"
    }

    /**
     * Root is considered live only when su actually returns uid 0, or when the
     * uid-0 fallback daemon answers. A running magiskd plus a /system/bin/su
     * path is not enough: after a zygote restart or a Magisk upgrade that pair
     * can exist while every request fails, and reporting that as rooted made
     * the UI claim success and then break on the first su call.
     */
    private suspend fun probeRoot(): RootProbe {
        val magiskd = runCatching {
            adb.shell("pidof magiskd 2>/dev/null").output.trim()
        }.getOrDefault("")
        val enforce = runCatching {
            adb.shell("cat /sys/fs/selinux/enforce 2>/dev/null").output.trim()
        }.getOrDefault("")
        val suPath = runCatching {
            adb.shell("ls -l /system/bin/su 2>/dev/null").output.trim()
        }.getOrDefault("")
        val suUid = runCatching {
            adb.shell("timeout -k 2 8 su -c 'id -u' 2>/dev/null").output.trim()
        }.getOrDefault("")
        val magiskRooted = suUid == "0"
        // The fallback daemon is started near the end of session.sh; give it a
        // few seconds to finish binding before calling the run a failure. rb_su
        // walks every candidate socket path, so this covers the 0777 subdir and
        // the /dev fallback used when CAP_DAC_OVERRIDE is missing.
        val daemonUid = if (magiskRooted) {
            ""
        } else {
            var uid = ""
            for (attempt in 1..DAEMON_PROBE_ATTEMPTS) {
                uid = runCatching {
                    adb.shell(
                        "timeout -k 2 8 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null"
                    ).output.trim()
                }.getOrDefault("")
                if (uid == "0") break
                if (attempt < DAEMON_PROBE_ATTEMPTS) delay(1_500)
            }
            uid
        }
        val rooted = magiskRooted || daemonUid == "0"
        return RootProbe(rooted, magiskd, enforce, suPath, suUid, daemonUid)
    }

    /**
     * Kugel does not patch adbd or install su; its only root surface is the
     * loopback shell server. A live answer there means the exploit already
     * landed this boot and must not run again: its fake cred is pinned inside
     * a blocked sendmsg and a second race can corrupt live slab.
     */
    private suspend fun probeKugelShell(): String = runCatching {
        adb.shell("printf 'id\\n' | nc -w 3 127.0.0.1 4444 2>/dev/null").output.trim()
    }.getOrDefault("")

    /**
     * An app upgrade does not re-run the exploit, so an already-rooted boot
     * would never start the shipped supervisor. Push and arm it through the
     * daemon (or Magisk) when the user enters the root flow on such a boot.
     * The guard's own lock makes this idempotent.
     */
    private suspend fun ensureSupervisor() {
        val live = settings.state.value
        if (!live.enableSupervisor) {
            log("INFO", "Root supervisor disabled in Root settings")
            return
        }
        val guard = runCatching {
            stagePayload().firstOrNull { it.name == "guard.sh" }
        }.getOrNull()
        if (guard == null) {
            log("WARN", "guard.sh is missing from the APK payload")
            return
        }
        val durationSec = live.supervisorHours.coerceIn(1, 48) * 3600
        // A supervisor problem must never turn an already-working root into a
        // failed session, so the whole arm path is best-effort.
        val running = runCatching {
            adb.push(guard, "/data/local/tmp/guard.sh")
            adb.shell("chmod 755 /data/local/tmp/guard.sh")
            val start = "setsid /data/local/tmp/guard.sh $durationSec >/dev/null 2>&1 </dev/null &"
            runCatching {
                adb.shell("timeout -k 2 10 /data/local/tmp/rb_su -c '$start' 2>&1")
            }
            var up = guardRunning()
            if (!up) {
                runCatching { adb.shell("timeout -k 2 10 su -c '$start' 2>&1") }
                delay(1_000)
                up = guardRunning()
            }
            up
        }.getOrElse { error ->
            log("WARN", "Supervisor re-arm failed: ${error.message ?: error.javaClass.simpleName}")
            false
        }
        if (running) {
            log("OK", "Root supervisor armed for ${live.supervisorHours} hours")
        } else {
            log(
                "WARN",
                "Could not start the root supervisor; see " +
                    "/data/local/tmp/rootbeer_guard.log"
            )
        }
    }

    private suspend fun guardRunning(): Boolean = runCatching {
        val listing = adb.shell(
            "ps -A -o pid,args 2>/dev/null | grep '[g]uard.sh' | " +
                "grep -v rootbeer_daemon_guard"
        ).output
        if (listing.isNotBlank()) return@runCatching true
        // ps can hide another UID's arguments on some builds; the guard
        // refreshes its lock every tick, so a fresh mtime is also proof.
        val stamp = adb.shell("stat -c %Y /data/local/tmp/rootbeer_guard.pid 2>/dev/null")
            .output.trim().toLongOrNull()
        stamp != null && System.currentTimeMillis() / 1000 - stamp < 300
    }.getOrDefault(false)

    private suspend fun waitForRootAfterReboot(): RootProbe {
        var last = RootProbe(false, "", "", "", "")
        repeat(AFTER_REBOOT_POLLS) { attempt ->
            if (adb.state.value !is AdbState.Connected) {
                runCatching { adb.connect() }
            }
            val ready = runCatching {
                adb.shell("echo __RB_READY__").output.contains("__RB_READY__")
            }.getOrDefault(false)
            if (ready) {
                last = probeRoot()
                if (last.rooted) return last
            } else if (attempt % 5 == 4) {
                // adbd can stay enumerated but stop answering while zygote and
                // system_server restart. libadb's cached "connected" flag does
                // not notice, so force a fresh transport every few polls.
                runCatching { adb.connect(force = true) }
            }
            if (attempt % 10 == 0) {
                _state.update {
                    it.copy(
                        progress = "Waiting for ADB after the soft reboot " +
                            "(${attempt * (AFTER_REBOOT_DELAY_MS / 1000L).toInt()}s)â€¦"
                    )
                }
            }
            delay(AFTER_REBOOT_DELAY_MS)
        }
        return last
    }

    private suspend fun execute() {
        _state.value = UiState(phase = Phase.ROOTING)
        try {
            val s = settings.state.value
            log("INFO", "Rootbeer engine ${appVersion()} â€” CVE-2026-98260")
            log("INFO", "Target: ${Build.MODEL} (${Build.DEVICE}) Â· API ${Build.VERSION.SDK_INT}")

            var adbState = adb.state.value
            if (adbState !is AdbState.Connected) {
                log("EXEC", "Connecting wireless ADBâ€¦")
                adbState = adb.connect()
                if (adbState !is AdbState.Connected) {
                    throw RootFailure(connectHint(adbState))
                }
            }
            val connected = adbState as AdbState.Connected
            log("OK", "ADB connected Â· ${connected.via} Â· shell uid ${connected.shellUid}")

            val shellId = adb.shell("id").output.trim()
            if (!shellId.contains("uid=2000")) {
                throw RootFailure("ADB shell is not the shell user. Got: $shellId")
            }

            _state.update { it.copy(progress = "Checking root stateâ€¦") }
            val preProbe = probeRoot()
            val kugelAlive = probeKugelShell().contains("uid=0")
            val alreadyRooted = preProbe.rooted || kugelAlive

            if (alreadyRooted) {
                if (kugelAlive && !preProbe.rooted) {
                    log("OK", "Kugel root shell is already active for this boot â€” skipping the exploit")
                } else {
                    log("OK", "Root is already active for this boot â€” skipping the exploit")
                }
                if (!kugelAlive || preProbe.rooted) ensureSupervisor()
            } else {
                // The selection comes from Settings, defaulting to the codename
                // adbd is actually running on. The binary re-checks both the
                // device and the build and refuses a mismatch before tracefs.
                val deviceCodename = adb.shell("getprop ro.product.device 2>/dev/null")
                    .output.trim()
                val requested = s.rootPayload
                val target = if (requested != RootPayload.AUTO) {
                    if (deviceCodename.isNotBlank() && deviceCodename != requested.codename) {
                        throw RootFailure(
                            "Selected ${requested.label} is for the ${requested.device} " +
                                "(${requested.codename}), but this headset reports " +
                                "'$deviceCodename'. Choose " +
                                "${if (deviceCodename == "panther") "Lantern-3s" else "Lantern-3"} " +
                                "or Auto in Root â†’ Supported root settings."
                        )
                    }
                    requested
                } else {
                    when (deviceCodename) {
                        "eureka" -> RootPayload.LANTERN_3
                        "panther" -> RootPayload.LANTERN_3S
                        "hollywood" -> {
                            // Quest 2 moved from FuguQuest's DirtyFrag targets to
                            // the KGSL drawobj chain at build 52242990024200150.
                            // HorizonOS 2.10 builds from 52371960021400150 ship the
                            // 4.19.325-cip132 kernel that Mochi targets.
                            val build = adb.shell(
                                "getprop ro.build.version.incremental 2>/dev/null"
                            ).output.trim()
                            val buildNum = build.toLongOrNull() ?: 0L
                            when {
                                buildNum >= MOCHI_Q2_MIN_BUILD -> RootPayload.MOCHI_Q2
                                buildNum > KUGEL_Q2_SWITCH_BUILD -> RootPayload.KUGEL_Q2
                                else -> RootPayload.DIRTYFRAG_Q2
                            }
                        }
                        else -> throw RootFailure(
                            "No root payload for device '$deviceCodename'. Supported: " +
                                "Quest 3 (eureka), Quest 3S (panther) and Quest 2 (hollywood). " +
                                "If this headset's codename is unreadable, pick a payload " +
                                "manually in Root â†’ Supported root settings."
                        )
                    }
                }
                log(
                    "INFO",
                    "Payload: ${target.label} Â· ${target.device} (${target.codename}) Â· " +
                        if (requested == RootPayload.AUTO) "auto" else "selected"
                )
                if (target.isQuest2) {
                    // Every Quest 2 chain verifies its own root and does not
                    // produce a Lantern session.log, so they finish the flow
                    // here instead of falling through to the su probe below.
                    when {
                        target.isMochi -> runMochiQuest2()
                        target.isKugel -> runKugelQuest2()
                        else -> runDirtyFragQuest2()
                    }
                    activity?.record(
                        "ROOT",
                        when {
                            target.isMochi -> "Root active (Mochi)"
                            target.isKugel -> "Root active (Kugel)"
                            else -> "Root active (FuguQuest)"
                        },
                        when {
                            target.isMochi ->
                                "Quest 2 Â· CVE-2026-98276 UDP race Â· uid-0 shell 127.0.0.1:4444"
                            target.isKugel ->
                                "Quest 2 Â· KGSL drawobj UAF Â· uid-0 shell 127.0.0.1:4444"
                            else ->
                                "Quest 2 Â· CVE-2026-43284 DirtyFrag Â· adbd cred-patched"
                        },
                        ok = true,
                    )
                    return
                }
                runLanternFlow(target)
            }

            _state.update { it.copy(progress = "Verifying root and suâ€¦") }
            val probe = probeRoot()
            val result = runCatching {
                adb.shell("cat /data/local/tmp/rootbeer_result 2>/dev/null").output.trim()
            }.getOrDefault("")
            val verified = runCatching {
                adb.shell(
                    "grep -hE '^(uid=0|init_su_rc=|SESSION_DONE|payload_rc=|CAPS_LIMITED|" +
                        "daemon_sock=|daemon_spare=|daemon_guard=|root_backend=|tmp_su=)' " +
                        "/data/local/tmp/session.log /debug_ramdisk/rootbeer_session.log 2>/dev/null"
                ).output.trim()
            }.getOrDefault("")

            if (!probe.rooted) {
                // Put the fallback selection in the visible error too. On a
                // CAPS_LIMITED headset the whole point is whether the daemon
                // chose a writable socket and started; without these values
                // the UI message is indistinguishable from the old failure.
                if (verified.isNotBlank()) {
                    verified.lineSequence().forEach { log("WARN", it) }
                }
                val daemonDiag = verified.lineSequence()
                    .filter {
                        it.startsWith("daemon_sock=") ||
                            it.startsWith("daemon_spare=") ||
                            it.startsWith("root_backend=")
                    }
                    .distinct()
                    .joinToString(" ")
                val capsHint = if (verified.contains("CAPS_LIMITED")) {
                    " The exploit landed uid 0 without CAP_DAC_OVERRIDE, so Magisk could not " +
                        "bootstrap and the uid-0 fallback daemon had to take over. The daemon " +
                        "did not answer its socket on this run; check the bind errors in the " +
                        "daemon log below."
                } else {
                    ""
                }
                throw RootFailure(
                    "Root did not come up: magiskd='${probe.magiskd.ifBlank { "none" }}', " +
                        "SELinux='${probe.enforce.ifBlank { "?" }}', " +
                        "/system/bin/su=${if (probe.suPath.isNotBlank()) "present" else "missing"}, " +
                        "su uid='${probe.suUid.ifBlank { "none" }}'." +
                        (if (daemonDiag.isNotBlank()) " $daemonDiag." else "") +
                        capsHint +
                        " See /data/local/tmp/session.log and /data/local/tmp/rootbeer_daemon.log."
                )
            }
            if (verified.isNotBlank()) verified.lineSequence().forEach { log("INFO", it) }
            if (verified.contains("daemon_guard=missing")) {
                log(
                    "WARN",
                    "The root supervisor was not staged; root will not repair itself " +
                        "until the next session."
                )
            }
            if (result.isNotBlank()) result.lineSequence().forEach { log("INFO", it) }

            var softRebooted = false
            if (probe.viaDaemon) {
                log(
                    "WARN",
                    "Magisk is unavailable on this device; root commands run through the " +
                        "Rootbeer uid-0 daemon (/data/local/tmp/rb_su)."
                )
                log("OK", "uid-0 daemon answered Â· SELinux ${probe.mode}")
                _state.update {
                    it.copy(
                        rooted = true,
                        progress = "Root active (daemon)",
                        detail = "uid 0 Â· Rootbeer daemon (Magisk unavailable)",
                    )
                }
            } else {
                log("OK", "su ready Â· magiskd ${probe.magiskd.ifBlank { "?" }} Â· SELinux ${probe.mode}")
                if (probe.suUid == "0") log("INFO", "su -c id -u -> 0")
                if (probe.suPath.isNotBlank()) log("INFO", probe.suPath)
                _state.update {
                    it.copy(
                        rooted = true,
                        detail = "uid 0 Â· magiskd ${probe.magiskd.ifBlank { "?" }} Â· ${probe.mode}",
                    )
                }

                val liveSettings = settings.state.value
                val sessionRestartedZygote = result.contains("zygote_restarted=1")
                val wantSoftReboot = liveSettings.softReboot && !alreadyRooted && !sessionRestartedZygote
                val magiskPkg = detectMagiskPackage()
                if (wantSoftReboot || liveSettings.openMagisk) {
                    runCatching {
                        stageMagiskLauncher(magiskPkg, if (wantSoftReboot) 12 else 1)
                    }.onFailure { err ->
                        log("WARN", "Could not stage Magisk launcher: ${err.message ?: err.javaClass.simpleName}")
                    }
                }

                if (wantSoftReboot) {
                    // A zygote restart is the point where a fragile magiskd
                    // dies. Make sure the uid-0 daemon is answering first, so
                    // root survives even if Magisk does not come back.
                    val spare = runCatching {
                        adb.shell(
                            "timeout -k 2 8 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null"
                        ).output.trim()
                    }.getOrDefault("")
                    if (spare == "0") {
                        log("OK", "uid-0 spare daemon is up before the soft reboot")
                    } else {
                        log(
                            "WARN",
                            "uid-0 spare daemon did not answer before the soft reboot; " +
                                "root may not survive the zygote reload"
                        )
                    }
                    _state.update { it.copy(progress = "Soft rebooting (zygote)â€¦") }
                    if (magiskPkg != null) {
                        log("EXEC", "Arming the Magisk launcher for after the reload")
                        runCatching {
                            adb.shell(
                                "timeout -k 2 10 su -c 'setsid /data/local/tmp/rootbeer_open_magisk.sh " +
                                    ">/data/local/tmp/rootbeer_open_magisk.log 2>&1 < /dev/null &'"
                            )
                        }
                    }
                    log("WARN", "Soft reboot: restarting zygote â€” the headset UI will reload")
                    delay(2000)
                    val restart = runCatching {
                        adb.shell(
                            "timeout -k 2 15 su -c 'setprop ctl.restart zygote' 2>&1"
                        ).output.trim()
                    }.getOrDefault("")
                    if (restart.isNotBlank()) log("INFO", restart)
                    log("INFO", "Zygote restart requested. Magisk opens when the UI is back.")
                    softRebooted = true
                } else if (sessionRestartedZygote) {
                    log("INFO", "Session already restarted zygote to recover system_server")
                    softRebooted = true
                } else if (liveSettings.openMagisk && magiskPkg != null) {
                    log("EXEC", "Opening Magisk")
                    runCatching {
                        adb.shell(
                            "timeout -k 2 10 su -c 'setsid /data/local/tmp/rootbeer_open_magisk.sh " +
                                ">/data/local/tmp/rootbeer_open_magisk.log 2>&1 < /dev/null &'"
                        )
                    }.onFailure { err ->
                        log("WARN", "Could not open Magisk automatically: ${err.message ?: err.javaClass.simpleName}")
                    }
                }
            }

            val finalProbe = if (softRebooted) {
                log("INFO", "Waiting for ADB and root after the soft rebootâ€¦")
                val after = waitForRootAfterReboot()
                if (!after.rooted) {
                    throw RootFailure(
                        "Soft reboot finished but root did not come back: " +
                            "magiskd='${after.magiskd.ifBlank { "none" }}', " +
                            "su uid='${after.suUid.ifBlank { "none" }}', " +
                            "daemon='${after.daemonUid.ifBlank { "none" }}'. " +
                            "Reopen Rootbeer; if the daemon is gone, reconnect ADB and tap Retry."
                    )
                }
                if (after.viaDaemon) {
                    log(
                        "WARN",
                        "Magisk did not survive the soft reboot; root is active through " +
                            "the uid-0 daemon."
                    )
                    _state.update {
                        it.copy(
                            rooted = true,
                            detail = "uid 0 Â· Rootbeer daemon (after soft reboot)",
                        )
                    }
                } else {
                    log("OK", "Root active after soft reboot Â· magiskd ${after.magiskd.ifBlank { "?" }}")
                    _state.update {
                        it.copy(
                            rooted = true,
                            detail = "uid 0 Â· magiskd ${after.magiskd.ifBlank { "?" }} Â· ${after.mode}",
                        )
                    }
                }
                after
            } else {
                probe
            }

            _state.update {
                it.copy(
                    phase = Phase.DONE,
                    progress = when {
                        finalProbe.viaDaemon -> "Root active (daemon)"
                        else -> "Root active"
                    },
                )
            }
            activity?.record(
                "ROOT",
                if (finalProbe.viaDaemon) "Root active (daemon)" else "Root active (Magisk)",
                if (softRebooted) "Verified after soft reboot" else "SELinux ${finalProbe.mode}",
                ok = true,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.e(TAG, "root flow failed", t)
            log("ERR", t.message ?: t.javaClass.simpleName)
            activity?.record(
                "ROOT",
                "Root session failed",
                (t.message ?: t.javaClass.simpleName).take(140),
                ok = false,
            )
            _state.update {
                it.copy(
                    phase = Phase.FAILED,
                    progress = "Failed",
                    error = t.message ?: t.javaClass.simpleName,
                )
            }
        }
    }

    /**
     * The exploit clears `selinux_state.initialized` for ~1-2 seconds while it
     * writes the enforcing flag. If the framework is still bringing services
     * up, a SELinux context lookup during that window fails and kills
     * system_server (`called before initial load_policy`). Wait out the first
     * minute of a cold boot so the exploit runs against a quiet framework.
     */
    private suspend fun waitForSystemSettled() {
        repeat(MAX_SETTLE_POLLS) {
            val uptime = runCatching {
                adb.shell("cat /proc/uptime 2>/dev/null").output
                    .trim().substringBefore(' ').toDoubleOrNull()
            }.getOrNull()
            if (uptime == null) {
                // Never fail open: a transient ADB read error must not let the
                // exploit run against a framework that is still starting.
                delay(3_000)
                return@repeat
            }
            if (uptime >= BOOT_SETTLE_SECONDS) return
            val wait = (BOOT_SETTLE_SECONDS - uptime).toInt().coerceIn(5, 30)
            log(
                "INFO",
                "Android is still starting (${uptime.toInt()}s uptime); " +
                    "waiting ${wait}s before the exploitâ€¦"
            )
            _state.update { it.copy(progress = "Waiting for Android to settleâ€¦") }
            delay(wait * 1_000L)
        }
        throw RootFailure(
            "Could not confirm that Android finished starting (no uptime from ADB). " +
                "Reconnect wireless ADB and tap Retry."
        )
    }

    /**
     * The Lantern (CVE-2026-98260) path for Quest 3 (eureka) and Quest 3S
     * (panther). Pre-flights the kernel/build, stages the single timer payload
     * and runs the exploit.
     */
    private suspend fun runLanternFlow(target: RootPayload) {
        // Pre-flight kernel & firmware compatibility check before staging
        // payload assets so Quest 3 / Quest 3S users on patched or
        // unverified kernels get an immediate, clear diagnosis instead of
        // waiting for a raw KERNEL_MISMATCH failure.
        val kernelRelease = runCatching {
            adb.shell("uname -r 2>/dev/null").output.trim()
        }.getOrDefault("")
        val osBuild = runCatching {
            adb.shell("getprop ro.build.version.incremental 2>/dev/null").output.trim()
        }.getOrDefault("")
        log("INFO", "Device kernel: ${kernelRelease.ifBlank { "?" }} Â· OS build: ${osBuild.ifBlank { "?" }}")
        if (osBuild in PATCHED_OS_BUILDS) {
            throw RootFailure(
                "Unsupported patched firmware on ${target.device} (OS build $osBuild, " +
                    "kernel ${kernelRelease.ifBlank { "?" }}). Meta patched this HorizonOS build, " +
                    "so Lantern cannot root it. See the Compatibility card above for details."
            )
        }
        if (kernelRelease.isNotBlank() && kernelRelease !in SUPPORTED_KERNELS) {
            throw RootFailure(
                "Kernel not supported on ${target.device} (${target.codename}): detected " +
                    "'$kernelRelease' (OS build ${osBuild.ifBlank { "?" }}). Supported kernels: " +
                    "${SUPPORTED_KERNELS.joinToString(" or ")}. Stopped safely to avoid a crash " +
                    "or reboot â€” check the Compatibility card above for guidance."
            )
        }
        _state.update { it.copy(progress = "Staging ${target.label}â€¦") }
        val payload = stagePayload()
        val chosen = payload.firstOrNull { it.name == target.asset }
            ?: throw RootFailure(
                "The APK payload is missing ${target.asset}. Reinstall ROOTBEER " +
                    "1.25 or newer."
            )
        // Push exactly one timer, always as /data/local/tmp/timer, so a
        // stale binary from an older install can never be executed. The Quest 2
        // chain assets (fuguquest/dfpoison/e2e.dex/targets/kugel_q2) are excluded.
        val selected = payload.filter {
            it.name != "timer" &&
                it.name != RootPayload.LANTERN_3.asset &&
                it.name != RootPayload.LANTERN_3S.asset &&
                it.name != RootPayload.DIRTYFRAG_Q2.asset &&
                it.name != RootPayload.KUGEL_Q2.asset &&
                it.name != RootPayload.MOCHI_Q2.asset &&
                it.name != "mochi_magisk" &&
                it.name != "dfpoison" &&
                it.name != "e2e.dex" &&
                !it.name.endsWith(".json")
        } + chosen
        for ((index, file) in selected.withIndex()) {
            val remoteName = if (file.name == target.asset) "timer" else file.name
            log("EXEC", "Push $remoteName (${size(file.length())}) [${index + 1}/${selected.size}]")
            adb.push(file, "/data/local/tmp/$remoteName")
        }

        log("EXEC", "chmod payload")
        adb.shell(
            "chmod 0777 /data/local/tmp 2>/dev/null; " +
                "chmod 755 /data/local/tmp/timer /data/local/tmp/submount /data/local/tmp/asuid " +
                "/data/local/tmp/fixdir /data/local/tmp/session.sh " +
                "/data/local/tmp/singularity_magisk.sh /data/local/tmp/rb_daemon " +
                "/data/local/tmp/rb_su /data/local/tmp/guard.sh"
        )
        adb.shell(
            "chmod 644 /data/local/tmp/librootbeer_su.so " +
                "/data/local/tmp/singularity-Magisk.apk"
        )

        // A failed plant parks the exploit parent on purpose: it holds a
        // zombie whose stale timer is only erased when that zombie is
        // released. Launching a second timer in the same boot can drive
        // that erase into live memory and panic the kernel, so refuse
        // instead of silently starting another copy.
        val parked = runCatching {
            adb.shell("pidof timer 2>/dev/null").output.trim()
        }.getOrDefault("")
        if (parked.isNotBlank()) {
            throw RootFailure(
                "A timer process from an earlier attempt is still alive " +
                    "(pid ${parked.take(32)}). It is parked deliberately after a " +
                    "failed plant and must not be run again in this boot. " +
                    "Reboot the headset, reconnect ADB, then tap Retry."
            )
        }

        _state.update { it.copy(progress = "Running the exploitâ€¦") }
        if (settings.state.value.waitForBootSettle) {
            waitForSystemSettled()
        } else {
            log("WARN", "Boot settle wait skipped (disabled in Root settings)")
        }
        runExploit()
    }

    /**
     * The Quest 2 (hollywood) path. It runs the FuguQuest orchestrator
     * (CVE-2026-43284 DirtyFrag) on-device in `--local` mode, which selects its
     * own target JSON by the headset's build number and cred-patches adbd to
     * uid 0. The orchestrator is a self-contained binary plus its target list,
     * so it is staged to a private directory and driven over the ADB shell.
     */
    private suspend fun runDirtyFragQuest2() {
        val kernelRelease = runCatching {
            adb.shell("uname -r 2>/dev/null").output.trim()
        }.getOrDefault("")
        val osBuild = runCatching {
            adb.shell("getprop ro.build.version.incremental 2>/dev/null").output.trim()
        }.getOrDefault("")
        log("INFO", "Device kernel: ${kernelRelease.ifBlank { "?" }} Â· OS build: ${osBuild.ifBlank { "?" }}")
        if (kernelRelease.isNotBlank() && !kernelRelease.startsWith("4.19.")) {
            throw RootFailure(
                "Kernel not supported on Quest 2 (hollywood): detected '$kernelRelease' " +
                    "(OS build ${osBuild.ifBlank { "?" }}). The DirtyFrag chain is verified " +
                    "only for the 4.19 kernel family. Stopped safely to avoid a crash or reboot."
            )
        }

        _state.update { it.copy(progress = "Staging FuguQuestâ€¦") }
        val payload = stagePayload()
        val required = listOf("fuguquest", "dfpoison", "e2e.dex")
        required.forEach { name ->
            if (payload.none { it.name == name }) {
                throw RootFailure(
                    "The APK payload is missing $name. Reinstall a ROOTBEER build that " +
                        "bundles the Quest 2 DirtyFrag payload."
                )
            }
        }
        val targets = payload.filter { it.parentFile?.name == "targets" && it.name.endsWith(".json") }
        if (targets.isEmpty()) {
            throw RootFailure("The APK payload has no FuguQuest target list (assets/payload/targets).")
        }

        val work = "/data/local/tmp/fuguquest"
        log("EXEC", "Preparing $work (${targets.size} build targets)")
        adb.shell("rm -rf $work; mkdir -p $work/targets; chmod 0777 $work $work/targets")

        val toPush = payload.filter {
            it.name == "fuguquest" || it.name == "dfpoison" || it.name == "e2e.dex" ||
                it.parentFile?.name == "targets"
        }
        for ((index, file) in toPush.withIndex()) {
            val remoteName = if (file.parentFile?.name == "targets") {
                "$work/targets/${file.name}"
            } else {
                "$work/${file.name}"
            }
            log("EXEC", "Push ${file.name} (${size(file.length())}) [${index + 1}/${toPush.size}]")
            adb.push(file, remoteName)
        }
        adb.shell(
            "chmod 755 $work/fuguquest $work/dfpoison; " +
                "chmod 644 $work/e2e.dex; chmod 644 $work/targets/*.json"
        )

        // The orchestrator drives the whole chain itself in --local mode; it
        // reads ro.build.version.incremental to pick the target and cred-patches
        // adbd, so a NEW adb shell is uid 0. Run it detached and stream the log.
        val logPath = "/data/local/tmp/fuguquest.log"
        adb.shell(
            "rm -f $logPath; " +
                "cd $work && setsid sh -c './fuguquest --local -t auto --adb-root' " +
                ">$logPath 2>&1 < /dev/null & sleep 2; echo started:\$!"
        )
        log("INFO", "FuguQuest running (--local --adb-root); watching $logPath")

        var seen = 0
        var lastChangeAt = System.currentTimeMillis()
        val launchAt = System.currentTimeMillis()
        val deadline = launchAt + DIRTYFRAG_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            delay(2_500)
            val now = System.currentTimeMillis()
            val text = runCatching {
                adb.shell("cat $logPath 2>/dev/null").output
            }.getOrDefault("")
            if (text.isNotBlank()) {
                // Count only complete, non-blank lines.  The payload appends
                // while `cat` reads, so the tail can be cut mid-line; counting
                // that fragment desyncs `seen` and silently swallows the next
                // real line (the 1.2.9 run lost attempt 2 and `train=`).
                val complete = if (text.endsWith("\n")) text
                    else text.substringBeforeLast('\n', "")
                val lines = complete.lineSequence().filter { it.isNotBlank() }.toList()
                if (lines.size > seen) {
                    lines.drop(seen).forEach { line -> log(dirtyFragTagFor(line), line) }
                    seen = lines.size
                    lastChangeAt = now
                }
            }
            if (text.contains("DONE") || text.contains("uid=0")) {
                log("OK", "FuguQuest reported completion")
                break
            }
            if (now - lastChangeAt > DIRTYFRAG_IDLE_MS && now - launchAt > 30_000L) {
                log("WARN", "FuguQuest produced no output for ${DIRTYFRAG_IDLE_MS / 1000}s; stopping the watch")
                break
            }
            if (!currentCoroutineContext().isActive) return
        }

        // A cred-patched adbd only takes effect for NEW shells, so the probe
        // below opens a fresh transport and asks the (now root) shell for its uid.
        _state.update { it.copy(progress = "Verifying rootâ€¦") }
        runCatching { adb.connect(force = true) }
        val verify = runCatching {
            adb.shell("id 2>/dev/null").output.trim()
        }.getOrDefault("")
        if (!verify.contains("uid=0")) {
            val tail = runCatching {
                adb.shell("tail -n 20 $logPath 2>/dev/null").output.trim()
            }.getOrDefault("")
            throw RootFailure(
                "FuguQuest finished but a new adb shell is not root yet (id: " +
                    "${verify.ifBlank { "no answer" }}). " +
                    (if (tail.isNotBlank()) "Last output: ${tail.lineSequence().last()}" else "") +
                    " The chain may have left the device Permissive with a loaded module; " +
                    "reboot before retrying."
            )
        }
        log("OK", "Root active (FuguQuest / DirtyFrag)")
        log("INFO", verify)
        _state.update {
            it.copy(
                rooted = true,
                progress = "Root active",
                detail = "uid 0 Â· FuguQuest (DirtyFrag) Â· adbd cred-patched",
            )
        }
    }

    /**
     * Quest 2 on HorizonOS 2.10 (kernel 4.19.325-cip132). Kugel races a KGSL
     * drawobj free against a blocked sendmsg carrying a forged cred, flips
     * SELinux permissive and starts a uid-0 shell server on loopback. The
     * exploit parent must never exit: its cred lives in a socket control
     * buffer, so it is started detached and left running.
     */
    private suspend fun runKugelQuest2() {
        val kernelRelease = runCatching {
            adb.shell("uname -r 2>/dev/null").output.trim()
        }.getOrDefault("")
        val osBuild = runCatching {
            adb.shell("getprop ro.build.version.incremental 2>/dev/null").output.trim()
        }.getOrDefault("")
        log("INFO", "Device kernel: ${kernelRelease.ifBlank { "?" }} Â· OS build: ${osBuild.ifBlank { "?" }}")
        if (kernelRelease.isNotBlank() && !kernelRelease.startsWith("4.19.")) {
            throw RootFailure(
                "Kernel not supported on Quest 2 (hollywood): detected '$kernelRelease' " +
                    "(OS build ${osBuild.ifBlank { "?" }}). Kugel is calibrated for the 4.19 " +
                    "kernel family. Stopped safely to avoid a crash or reboot."
            )
        }
        val buildNum = osBuild.toLongOrNull()
        if (buildNum != null && buildNum < KUGEL_Q2_MIN_BUILD) {
            throw RootFailure(
                "Build $osBuild predates the Kugel target list. Use the FuguQuest payload " +
                    "for this Quest 2 firmware."
            )
        }
        if (buildNum != null && buildNum > KUGEL_Q2_MAX_BUILD) {
            throw RootFailure(
                "Build $osBuild is above the last Kugel target ($KUGEL_Q2_MAX_BUILD). " +
                    "Kugel is patched on this firmware; no Quest 2 chain covers it."
            )
        }

        // Running the race twice in one boot would free a second drawobj while
        // the first fake cred is still pinned by the parked parent.
        val existing = probeKugelShell()
        if (existing.contains("uid=0")) {
            log("OK", "Kugel root shell already answers; not running the race again")
            _state.update {
                it.copy(
                    rooted = true,
                    progress = "Root active",
                    detail = "uid 0 Â· Kugel Â· root shell 127.0.0.1:4444",
                )
            }
            return
        }

        _state.update { it.copy(progress = "Staging Kugelâ€¦") }
        val payload = stagePayload()
        val kugel = payload.firstOrNull { it.name == "kugel_q2" }
            ?: throw RootFailure(
                "The APK payload is missing kugel_q2. Reinstall a ROOTBEER build that " +
                    "bundles the Quest 2 Kugel payload."
            )

        val work = "/data/local/tmp/kugel"
        log("EXEC", "Preparing $work")
        adb.shell("rm -rf $work; mkdir -p $work; chmod 0777 $work")
        log("EXEC", "Push kugel_q2 (${size(kugel.length())})")
        adb.push(kugel, "$work/kugel_q2")
        adb.shell("chmod 755 $work/kugel_q2")

        // -b pins the build explicitly so the binary cannot pick a different
        // target if the property changes mid-run. The exploit parent parks
        // forever after the race; killing it would free a live fake cred.
        val logPath = "/data/local/tmp/kugel.log"
        adb.shell(
            "rm -f $logPath; " +
                "cd $work && setsid sh -c './kugel_q2 -b $osBuild' " +
                ">$logPath 2>&1 < /dev/null & sleep 2; echo started:\$!"
        )
        log("INFO", "Kugel running; watching $logPath")

        var seen = 0
        var lastChangeAt = System.currentTimeMillis()
        val launchAt = System.currentTimeMillis()
        val deadline = launchAt + KUGEL_WINDOW_MS
        var ready = false
        while (System.currentTimeMillis() < deadline) {
            delay(2_500)
            val now = System.currentTimeMillis()
            val text = runCatching {
                adb.shell("cat $logPath 2>/dev/null").output
            }.getOrDefault("")
            if (text.isNotBlank()) {
                // Count only complete, non-blank lines.  The payload appends
                // while `cat` reads, so the tail can be cut mid-line; counting
                // that fragment desyncs `seen` and silently swallows the next
                // real line (the 1.2.9 run lost attempt 2 and `train=`).
                val complete = if (text.endsWith("\n")) text
                    else text.substringBeforeLast('\n', "")
                val lines = complete.lineSequence().filter { it.isNotBlank() }.toList()
                if (lines.size > seen) {
                    lines.drop(seen).forEach { line -> log(dirtyFragTagFor(line), line) }
                    seen = lines.size
                    lastChangeAt = now
                }
                if (text.contains("root shell ready") || text.contains("uid=0(root)")) {
                    ready = true
                    break
                }
            }
            if (now - lastChangeAt > KUGEL_IDLE_MS && now - launchAt > 30_000L) {
                log("WARN", "Kugel produced no output for ${KUGEL_IDLE_MS / 1000}s; stopping the watch")
                break
            }
            if (!currentCoroutineContext().isActive) return
        }
        if (!ready) {
            log("WARN", "Kugel did not report its root shell inside the watch window")
        }

        // The 4444 server is the only stable root surface: kugel does not patch
        // adbd. Connect over loopback and ask it for id.
        _state.update { it.copy(progress = "Verifying rootâ€¦") }
        var verify = ""
        for (attempt in 1..3) {
            verify = runCatching {
                adb.shell("printf 'id\\n' | nc -w 5 127.0.0.1 4444 2>/dev/null").output.trim()
            }.getOrDefault("")
            if (verify.contains("uid=0")) break
            if (attempt < 3) delay(2_000)
        }
        if (!verify.contains("uid=0")) {
            val tail = runCatching {
                adb.shell("tail -n 20 $logPath 2>/dev/null").output.trim()
            }.getOrDefault("")
            throw RootFailure(
                "Kugel finished but the root shell did not answer with uid=0 " +
                    "(got: ${verify.ifBlank { "no answer" }}). " +
                    (if (tail.isNotBlank()) "Last output: ${tail.lineSequence().last()}" else "") +
                    " The exploit parent is left running on purpose; reboot before retrying."
            )
        }
        log("OK", "Root active (Kugel / KGSL drawobj UAF)")
        log("INFO", verify.lineSequence().take(3).joinToString(" | "))
        _state.update {
            it.copy(
                rooted = true,
                progress = "Root active",
                detail = "uid 0 Â· Kugel Â· root shell 127.0.0.1:4444",
            )
        }
    }

    /**
     * Quest 2 on HorizonOS 2.10 builds from 52371960021400150. Both
     * 52371960021400150 and 52371960023100150 ship the same 4.19.325-cip132
     * kernel image, so the gate is the kernel release, not the build number.
     * Mochi races a UDP cork free against a parked sendmsg, plants a forged
     * cred in the freed order-3 slab, then starts a uid-0 shell on loopback
     * and runs the Mochi su/module layer in the init mount namespace.
     */
    private suspend fun runMochiQuest2() {
        log("EXEC", "Mochi! Quest 2 root race startingâ€¦")
        val kernelRelease = runCatching {
            adb.shell("uname -r 2>/dev/null").output.trim()
        }.getOrDefault("")
        val osBuild = runCatching {
            adb.shell("getprop ro.build.version.incremental 2>/dev/null").output.trim()
        }.getOrDefault("")
        log("INFO", "Device kernel: ${kernelRelease.ifBlank { "?" }} Â· OS build: ${osBuild.ifBlank { "?" }}")
        if (!kernelRelease.contains(MOCHI_Q2_KERNEL)) {
            throw RootFailure(
                "Kernel not supported on Quest 2 (hollywood): detected " +
                    "'${kernelRelease.ifBlank { "?" }}' (OS build ${osBuild.ifBlank { "?" }}). " +
                    "Mochi is calibrated for $MOCHI_Q2_KERNEL only. Stopped safely to " +
                    "avoid a crash or reboot."
            )
        }
        val buildNum = osBuild.toLongOrNull()
        if (buildNum != null && buildNum < MOCHI_Q2_MIN_BUILD) {
            throw RootFailure(
                "Build $osBuild predates the Mochi targets. Use the Kugel payload for " +
                    "this Quest 2 firmware."
            )
        }

        // A second race in the same boot would free another ctl buffer while
        // the first forged cred is still pinned by the parked parent.
        val existing = probeKugelShell()
        if (existing.contains("uid=0")) {
            log("OK", "Mochi root shell already answers; not running the race again")
            _state.update {
                it.copy(
                    rooted = true,
                    progress = "Root active",
                    detail = "uid 0 Â· Mochi Â· root shell 127.0.0.1:4444",
                )
            }
            return
        }
        // A failed plant parks the parent on purpose, still holding a zombie
        // whose stale timer is only erased when that zombie is released. Racing
        // again in the same boot can drive the erase into live slab, so refuse
        // instead of silently starting a second copy.
        val parked = runCatching {
            adb.shell("pidof mochi 2>/dev/null").output.trim()
        }.getOrDefault("")
        if (parked.isNotBlank()) {
            throw RootFailure(
                "A Mochi process from an earlier attempt is still alive " +
                    "(pid ${parked.take(32)}). It is parked deliberately after a failed " +
                    "plant and must not be raced again in this boot. Reboot the headset, " +
                    "reconnect ADB, then tap Retry."
            )
        }

        _state.update { it.copy(progress = "Staging Mochiâ€¦") }
        val payload = stagePayload()
        val sealedExploit = payload.firstOrNull { it.name == MochiSeal.ASSET_EXPLOIT }
            ?: throw RootFailure(
                "The APK payload is missing mochi. Reinstall a ROOTBEER build that " +
                    "bundles the Quest 2 Mochi payload."
            )
        val sealedLayer = payload.firstOrNull { it.name == MochiSeal.ASSET_LAYER }
            ?: throw RootFailure(
                "The APK payload is missing mochi_magisk. Reinstall a ROOTBEER build " +
                    "that bundles the Quest 2 su/module layer."
            )

        // Both binaries are AES-GCM blobs in the APK. Decrypt into app-private
        // storage, verify the digest, push, then remove the plaintext copy so
        // nothing executable is left on the sdcard side.
        val staging = sealedExploit.parentFile ?: context.filesDir
        val exploit = File(staging, "mochi.bin")
        val layer = File(staging, "mochi_magisk.bin")
        log("INFO", "Unsealing Mochi payload")
        try {
            MochiSeal.unseal(sealedExploit, exploit, MochiSeal.SHA_EXPLOIT)
            MochiSeal.unseal(sealedLayer, layer, MochiSeal.SHA_LAYER)
        } catch (e: Exception) {
            exploit.delete()
            layer.delete()
            throw RootFailure("Could not open the sealed Mochi payload: ${e.message}")
        }

        val work = "/data/local/tmp/mochi"
        log("EXEC", "Preparing $work")
        adb.shell("rm -rf $work; mkdir -p $work; chmod 0777 $work")
        log("EXEC", "Push mochi (${size(exploit.length())})")
        adb.push(exploit, "$work/mochi")
        log("EXEC", "Push mochi_magisk (${size(layer.length())})")
        adb.push(layer, "$work/mochi_magisk")
        adb.shell("chmod 755 $work/mochi $work/mochi_magisk")
        exploit.delete()
        layer.delete()

        // -b pins the build after the kernel gate above. The exploit parent
        // parks forever holding the fake cred; the -c child runs the su and
        // module layer in the init mount namespace as uid 0.
        val buildArg = if (buildNum != null) "-b $osBuild " else ""
        val tuning = "-a $MOCHI_ATTEMPTS -n $MOCHI_GROOM -f $MOCHI_FILTER -x $MOCHI_SPREAD "
        log("INFO", "Mochi tuning: $tuning")

        // -p runs every deterministic check (build gate, optmem_max, the
        // cBPF park filter, the fd budget) in well under a second.  A
        // failure here is a specific message instead of eight minutes of
        // watching a log that can never reach a win.  It must use the same
        // groom and filter sizes as the race: the fd budget and the park
        // filter are sized from them, so a default-size preflight would
        // validate a configuration the race never runs.
        val probe = runCatching {
            adb.shell("cd $work && ./mochi ${buildArg}${tuning}-p 2>&1", timeoutMs = 20_000L)
        }.getOrElse { ShellResult("", -1) }
        val probeLine = probe.output.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.startsWith("[+] preflight ok") || it.startsWith("[-]") }
            .orEmpty()
        if (probe.exitCode != 0 || !probeLine.startsWith("[+] preflight ok")) {
            val raw = probe.output.trim()
            val loaderHint = if (raw.contains("TLS segment is underaligned")) {
                " The payload was rejected by the loader before it could start: this APK " +
                    "carries a stale mochi binary. Install ROOTBEER 1.3.5 or newer."
            } else {
                ""
            }
            throw RootFailure(
                "Mochi preflight failed: " +
                    probeLine.ifBlank { raw.take(200).ifBlank { "no output" } } +
                    " (exit ${probe.exitCode})." + loaderHint
            )
        }
        log("INFO", probeLine)

        // The exploit parent parks forever holding the fake cred; the -c child
        // runs the su and module layer in the init mount namespace as uid 0.
        val logPath = "/data/local/tmp/mochi.log"
        val suLog = "/data/local/tmp/mochi_magisk.log"
        adb.shell(
            "rm -f $logPath $suLog; cd $work && setsid sh -c " +
                "'./mochi ${buildArg}${tuning}-c \"$work/mochi_magisk --post-root >> $suLog 2>&1\"' " +
                ">$logPath 2>&1 < /dev/null & sleep 2; echo started:\$!"
        )
        log("INFO", "Mochi running; watching $logPath")

        var seen = 0
        var lastChangeAt = System.currentTimeMillis()
        val launchAt = System.currentTimeMillis()
        val deadline = launchAt + MOCHI_WINDOW_MS
        var ready = false
        while (System.currentTimeMillis() < deadline) {
            delay(2_000)
            val now = System.currentTimeMillis()
            val text = runCatching {
                adb.shell("cat $logPath 2>/dev/null").output
            }.getOrDefault("")
            if (text.isNotBlank()) {
                // Count only complete, non-blank lines.  The payload appends
                // while `cat` reads, so the tail can be cut mid-line; counting
                // that fragment desyncs `seen` and silently swallows the next
                // real line (the 1.2.9 run lost attempt 2 and `train=`).
                val complete = if (text.endsWith("\n")) text
                    else text.substringBeforeLast('\n', "")
                val lines = complete.lineSequence().filter { it.isNotBlank() }.toList()
                if (lines.size > seen) {
                    lines.drop(seen).forEach { line -> log(dirtyFragTagFor(line), line) }
                    seen = lines.size
                    lastChangeAt = now
                }
                if (text.contains("root shell on 127.0.0.1:4444") ||
                    text.contains("uid=0(root)")
                ) {
                    ready = true
                    break
                }
            }
            if (now - lastChangeAt > MOCHI_IDLE_MS && now - launchAt > 30_000L) {
                log("WARN", "Mochi produced no output for ${MOCHI_IDLE_MS / 1000}s; stopping the watch")
                // A stalled race is not holding a forged cred, it is parked in
                // a syscall.  Leaving it costs the next run an fd budget and a
                // reboot; kill it so a retry is safe.
                if (!text.contains("Q2ROOT WIN") && !text.contains("uid=0")) {
                    val pid = runCatching {
                        adb.shell("pidof mochi 2>/dev/null").output.trim()
                    }.getOrDefault("")
                    if (pid.isNotBlank()) {
                        runCatching { adb.shell("kill -9 $pid 2>/dev/null") }
                        log("WARN", "Mochi stalled; killed pid $pid")
                    }
                }
                break
            }
            if (!currentCoroutineContext().isActive) return
        }
        if (!ready) {
            log("WARN", "Mochi did not report its root shell inside the watch window")
        }

        _state.update { it.copy(progress = "Verifying rootâ€¦") }
        var verify = ""
        for (attempt in 1..3) {
            verify = runCatching {
                adb.shell("printf 'id\\n' | nc -w 5 127.0.0.1 4444 2>/dev/null").output.trim()
            }.getOrDefault("")
            if (verify.contains("uid=0")) break
            if (attempt < 3) delay(2_000)
        }
        if (!verify.contains("uid=0")) {
            val tail = runCatching {
                adb.shell("tail -n 20 $logPath 2>/dev/null").output.trim()
            }.getOrDefault("")
            throw RootFailure(
                "Mochi finished but the root shell did not answer with uid=0 " +
                    "(got: ${verify.ifBlank { "no answer" }}). " +
                    (if (tail.isNotBlank()) "Last output: ${tail.lineSequence().last()}" else "") +
                    " The exploit parent is left running on purpose; reboot before retrying."
            )
        }
        log("OK", "Root active (Mochi / CVE-2026-98276 UDP race)")
        log("INFO", verify.lineSequence().take(3).joinToString(" | "))

        // The su daemon is started by --post-root and published at
        // /dev/mochi_su; /system/bin/su appears once the overlay is mounted.
        var suOut = ""
        var suOk = false
        for (attempt in 1..3) {
            suOut = runCatching {
                adb.shell("printf 'su -c id\\n' | nc -w 8 127.0.0.1 4444 2>/dev/null").output.trim()
            }.getOrDefault("")
            if (suOut.contains("uid=0")) {
                suOk = true
                break
            }
            if (attempt < 3) delay(2_500)
        }
        if (suOk) {
            log("OK", "/system/bin/su answers uid=0; module overlay is active")
        } else {
            val tail = runCatching {
                adb.shell("tail -n 20 $suLog 2>/dev/null").output.trim()
            }.getOrDefault("")
            log(
                "WARN",
                "Root is up but su did not answer (${suOut.ifBlank { "no answer" }}). " +
                    (if (tail.isNotBlank()) "Layer tail: ${tail.lineSequence().last()}" else "")
            )
        }

        _state.update {
            it.copy(
                rooted = true,
                progress = "Root active",
                detail = "uid 0 Â· Mochi Â· root shell 127.0.0.1:4444" +
                    if (suOk) " Â· su active" else "",
            )
        }
    }

    private fun dirtyFragTagFor(line: String): String {
        val lower = line.lowercase(Locale.US)
        return when {
            lower.contains("error") || lower.contains("failed") || lower.contains("panic") ||
                lower.contains("fatal") -> "ERR"
            lower.contains("warn") || lower.contains("residue") -> "WARN"
            lower.contains("done") || lower.contains("uid=0") || lower.contains("root") -> "OK"
            else -> "INFO"
        }
    }

    /**
     * The exploit parent parks forever on purpose (it holds a failed-plant
     * zombie). Never kill it. Start it detached, then watch the session log
     * the root child writes.
     *
     * The first tracefs session after a cold boot can leave the per-CPU ring
     * empty, so the exploit's per-boot event-id discovery exits before it
     * plants. That failure is harmless, so prime tracefs with the read-only
     * `ids` probe and retry the launch a bounded number of times.
     */
    private suspend fun runExploit() {
        val retryEnabled = settings.state.value.autoRetryTracefs
        val maxAttempts = if (retryEnabled) EXPLOIT_ATTEMPTS else 1
        if (retryEnabled) {
            warmUpTracefs()
        } else {
            log("INFO", "Tracefs warm-up skipped (auto-retry disabled in Root settings)")
        }
        var attempt = 1
        while (true) {
            val retry = launchAndWatch(attempt)
            if (retry == null) return
            if (attempt >= maxAttempts) {
                throw RootFailure(
                    "$retry Tracefs did not initialise after $maxAttempts attempt(s); " +
                        "reboot the headset and try again."
                )
            }
            attempt++
            log("WARN", "Exploit exited before planting; retrying ($attempt/$maxAttempts)â€¦")
            waitForTimerExit()
            delay(5_000)
        }
    }

    /**
     * `timer ids` runs the same tracefs discovery and base calibration as the
     * real run but returns before `prefill_timers()`/`run_plant()`, so it
     * cannot write to the kernel, plant, or leave a held zombie. It is used
     * only to warm the per-CPU tracing pipeline on a fresh boot.
     */
    private suspend fun warmUpTracefs() {
        val warmupLog = "/data/local/tmp/rootbeer_warmup.log"
        var lastText = ""
        for (attempt in 1..WARMUP_ATTEMPTS) {
            log("INFO", "Warming up tracefs ($attempt/$WARMUP_ATTEMPTS)â€¦")
            runCatching {
                adb.shell(
                    "rm -f $warmupLog; " +
                        "setsid /data/local/tmp/timer ids >$warmupLog 2>&1 < /dev/null & " +
                        "sleep 1; echo started"
                )
            }
            val deadline = System.currentTimeMillis() + WARMUP_WINDOW_MS
            while (System.currentTimeMillis() < deadline) {
                delay(1_500)
                val text = runCatching {
                    adb.shell("cat $warmupLog 2>/dev/null").output
                }.getOrDefault("")
                lastText = text
                val gateLine = text.lineSequence().firstOrNull {
                    it.contains("TARGET_MISMATCH") || it.contains("BUILD_MISMATCH") ||
                        it.contains("KERNEL_MISMATCH")
                }
                if (gateLine != null) {
                    waitForTimerExit()
                    throw RootFailure(gateLine.removePrefix("[-] ").trim())
                }
                if (text.contains("kmem_alloc=") || text.contains("[ids] done")) {
                    // Let the read-only probe exit before the real exploit
                    // starts, so two timer processes never touch tracefs at once.
                    waitForTimerExit()
                    log("OK", "tracefs ready")
                    return
                }
                if (text.contains("event id discovery failed") ||
                    text.contains("trace event id probe failed")
                ) {
                    waitForTimerExit()
                    break
                }
            }
        }
        waitForTimerExit()
        if (lastText.isNotBlank()) {
            log("WARN", "Last warm-up output:")
            lastText.lineSequence()
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(8)
                .forEach { log("WARN", it) }
        }
        log("WARN", "tracefs warm-up was inconclusive; continuing")
    }

    /** Waits for a failed pre-plant exploit process to exit before relaunching. */
    private suspend fun waitForTimerExit() {
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            val pid = runCatching {
                adb.shell("pidof timer 2>/dev/null").output.trim()
            }.getOrDefault("")
            if (pid.isBlank()) return
            delay(500)
        }
    }

    /**
     * Runs one exploit attempt and watches it. Returns null when the session
     * finishes, or a message when the process stopped during the safe
     * pre-plant phase (event-id discovery / calibration) and may be retried.
     * Any post-spawn or held-zombie failure is never retried.
     */
    private suspend fun launchAndWatch(attempt: Int): String? {
        // The root child may land with CapEff=0 (no CAP_DAC_OVERRIDE) while
        // /data/local/tmp is 0771 shell:shell. The shell user owns that
        // directory, so make it writable and pre-create the logs 0666 here.
        // Logging then never depends on the exploit's capability set, and a
        // capability failure stays visible instead of killing the session.
        //
        // Also pre-create a 0777 subdirectory for the fallback daemon's socket:
        // a uid-0 process without CAP_DAC_OVERRIDE can still create it there
        // because uid 0 falls into the directory's "other" permission class,
        // which needs no capability. This keeps the fallback usable even if
        // widening /data/local/tmp itself is refused by the filesystem.
        adb.shell(
            "chmod 0777 /data/local/tmp 2>/dev/null; " +
                "mkdir -p /data/local/tmp/rb 2>/dev/null; " +
                "chmod 0777 /data/local/tmp/rb 2>/dev/null; " +
                "rm -f /data/local/tmp/session.log /data/local/tmp/rootbeer_exploit.log " +
                "/data/local/tmp/rootbeer_result /debug_ramdisk/rootbeer_session.log; " +
                ": > /data/local/tmp/session.log; chmod 0666 /data/local/tmp/session.log; " +
                ": > /data/local/tmp/rootbeer_result; chmod 0666 /data/local/tmp/rootbeer_result; " +
                ": > /data/local/tmp/rootbeer_daemon.log; chmod 0666 /data/local/tmp/rootbeer_daemon.log"
        )
        // The fallback log lives on a tmpfs the shell user cannot truncate. Read
        // from the size it had before this attempt so a stale SESSION_DONE from
        // an earlier run can never be mistaken for this one.
        val fallbackOffset = runCatching {
            adb.shell("wc -c < /debug_ramdisk/rootbeer_session.log 2>/dev/null")
                .output.trim().toLongOrNull()
        }.getOrNull() ?: 0L
        log(
            "EXEC",
            "Launching timer caps run session.sh" + if (attempt > 1) " (attempt $attempt)" else ""
        )
        // adbd SIGKILLs the shell's whole process group when the stream closes.
        // `setsid` moves timer into its own session so it keeps running (and can
        // park while holding a failed-plant zombie). Keep the shell alive for a
        // moment so setsid() has definitely completed before adbd tears the
        // group down. Never kill the parked timer afterwards.
        // Wrap the payload so its real exit status is recorded. The wrapper is
        // only a session leader: the payload itself still parks on purpose
        // after a plant, so a logged rc means the run ended without a session.
        val live = settings.state.value
        val envExports = listOf(
            "RB_ENABLE_GUARD=${if (live.enableSupervisor) 1 else 0}",
            "RB_GUARD_HOURS=${live.supervisorHours.coerceIn(1, 48)}",
            "RB_RESET_MAGISK_UI=${if (live.autoResetMagiskUi) 1 else 0}",
            "RB_PUBLISH_TMP_SU=${if (live.publishTmpSuLink) 1 else 0}",
            "RB_RELAX_LEDS=${if (live.relaxLedPerms) 1 else 0}",
            "RB_SEED_DENY=${if (live.defaultSuPolicy == DefaultSuPolicy.DENY_SAFE) 1 else 0}",
        ).joinToString(" ")
        val started = adb.shell(
            "setsid sh -c 'export $envExports; " +
                "/data/local/tmp/timer caps run /data/local/tmp/session.sh; " +
                "echo exploit_rc=\$?' " +
                ">/data/local/tmp/rootbeer_exploit.log 2>&1 < /dev/null & " +
                "sleep 2; echo started:$!"
        ).output.trim()
        log("INFO", started.ifBlank { "exploit started" })

        var seen = 0
        var exploitSeen = 0
        var missingPolls = 0
        var lastExploitAt = 0L
        var lastChangeAt = System.currentTimeMillis()
        var lastHeartbeatAt = System.currentTimeMillis()
        val launchAt = System.currentTimeMillis()
        var checkedStart = false
        val deadline = launchAt + EXPLOIT_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            delay(2_500)
            val now = System.currentTimeMillis()
            // session.sh falls back to /debug_ramdisk when /data/local/tmp is
            // not writable, so read both logs or a finished session can look
            // like a stall.
            val text = readSessionLogs(fallbackOffset)
            if (text.isNotBlank()) {
                val lines = text.lineSequence().toList()
                if (lines.size > seen) {
                    lines.drop(seen).forEach { line ->
                        if (line.isNotBlank()) log(tagFor(line), line)
                    }
                    seen = lines.size
                    lastChangeAt = now
                }
            }
            if (text.contains("SESSION_DONE")) {
                log("OK", "Session finished")
                return null
            }

            // If the session epilogue genuinely stalls after the payload already
            // finished (e.g. a VR prompt or slow pm query), settle once root is
            // live so the UI does not stay stuck on "Rooting". Wait for 35s of
            // silence so we never cut off mirror build, policy seeding, or guard.sh.
            if (text.contains("payload_rc=0") && now - lastChangeAt > 35_000L && probeRoot().rooted) {
                log("OK", "Root is live after epilogue stall; continuing")
                return null
            }

            val early = runCatching {
                adb.shell("cat /data/local/tmp/rootbeer_exploit.log 2>/dev/null").output
            }.getOrDefault("")
            // Stream the exploit's own output as it happens. Without this the
            // UI shows nothing between launch and SESSION_DONE, which reads as
            // a stall even when the payload is working.
            if (early.isNotBlank()) {
                val exploitLines = early.lineSequence().toList()
                if (exploitLines.size > exploitSeen) {
                    exploitLines.drop(exploitSeen)
                        .filter { it.isNotBlank() }
                        .forEach { line -> log(tagFor(line), "timer: $line") }
                    exploitSeen = exploitLines.size
                    lastExploitAt = now
                    lastChangeAt = now
                }
            }

            // These are deliberate refusals, not transient tracefs failures.
            // Surface the device's own line immediately instead of waiting out
            // the exploit window and then reporting a timeout.
            val gateLine = early.lineSequence().firstOrNull {
                it.contains("TARGET_MISMATCH") || it.contains("BUILD_MISMATCH") ||
                        it.contains("KERNEL_MISMATCH")
            }
            if (gateLine != null) {
                throw RootFailure(gateLine.removePrefix("[-] ").trim())
            }

            // The payload parks for two reasons: a failed plant ("no successful
            // plant") and a finished root shell that holds a failed-plant zombie.
            // Only the first is fatal; the second means the session ran, so
            // re-read both logs before judging it.
            if (early.contains("PARKED=1")) {
                if (hasSessionDone(fallbackOffset)) {
                    log("OK", "Session finished (payload parked with held zombies)")
                    return null
                }
                if (!early.contains("root shell finished")) {
                    throw RootFailure(
                        "The payload parked without planting root. ${tailOf(early)} " +
                            "Reboot the headset before retrying."
                    )
                }
                throw RootFailure(
                    "The root shell finished but no SESSION_DONE was written. " +
                        tailOf(early) +
                        " Check /data/local/tmp/session.log and reboot before retrying."
                )
            }

            // Discovery and calibration finish before any child is spawned or
            // any slab is sprayed, so a failure there can be retried safely.
            // This must run before the exit-status check: a payload that exits
            // after "base calibration failed" is retryable, not fatal.
            val untouched = text.isBlank() &&
                !early.contains("PARKED=1") &&
                !early.contains("[+] child=") &&
                !early.contains("[+] plant")
            if (untouched) {
                val reason = PRE_PLANT_FAILURES.firstOrNull { early.contains(it) }
                if (reason != null) {
                    log("WARN", "Exploit stopped during $reason")
                    return "The exploit could not initialise tracefs on this attempt."
                }
            }

            // The wrapper logs the payload's exit status. The parent parks after
            // a successful plant, so an rc here means the run ended without a
            // session. Pre-plant failures were handled above and still retry.
            val exploitRc = Regex("exploit_rc=(-?\\d+)").find(early)?.groupValues?.get(1)
            if (exploitRc != null) {
                // rc=0 is the normal success return when no failed-plant zombie
                // had to be held; the session log still decides.
                if (hasSessionDone(fallbackOffset)) {
                    log("OK", "Session finished (exploit rc=$exploitRc)")
                    return null
                }
                throw RootFailure(
                    if (exploitRc == "0") {
                        "The exploit exited cleanly but the session log has no " +
                            "SESSION_DONE. " + tailOf(early) +
                            " Check /data/local/tmp/rootbeer_exploit.log."
                    } else {
                        "The exploit exited with rc=$exploitRc before starting the session. " +
                            tailOf(early) + " See /data/local/tmp/rootbeer_exploit.log."
                    }
                )
            }

            if (!checkedStart && now - launchAt > 20_000L) {
                checkedStart = true
                if (text.isBlank() && early.isBlank()) {
                    throw RootFailure(
                        "The exploit process did not start. Wireless ADB may have dropped the " +
                            "detached process â€” reconnect and tap Retry."
                    )
                }
                if (early.isNotBlank()) {
                    log("INFO", "Exploit is running (${early.lineSequence().count()} log lines so far)")
                }
            }

            // The parent parks on purpose, so a missing process means the whole
            // session is gone: waiting out the window would only look like a
            // hang. Give the detached start 25 s to settle first.
            val alive = runCatching {
                adb.shell("pidof timer 2>/dev/null").output.trim()
            }.getOrDefault("")
            // Require several consecutive blank probes: one slow or failed
            // shell call must not abort a healthy session.
            missingPolls = if (alive.isBlank()) missingPolls + 1 else 0
            if (text.isBlank() && missingPolls >= 3 && now - launchAt > 25_000L) {
                val tail = tailOf(early, 5)
                throw RootFailure(
                    "The exploit process exited before the session finished. " +
                        (if (tail.isBlank()) "" else "Last output: $tail. ") +
                        "Check /data/local/tmp/rootbeer_exploit.log and reboot before retrying."
                )
            }

            // A silent payload is the one case the old flow hid for four
            // minutes. Give a real run three minutes of quiet, then report the
            // exact tail so the stall point is visible.
            if (text.isBlank() && now - lastChangeAt > EXPLOIT_IDLE_MS &&
                now - launchAt > 30_000L
            ) {
                throw RootFailure(
                    "The payload produced no output for ${EXPLOIT_IDLE_MS / 1000} seconds. " +
                        "Last output: ${tailOf(early).ifBlank { "(none)" }} " +
                        "Check /data/local/tmp/rootbeer_exploit.log and reboot before retrying."
                )
            }

            if (now - lastHeartbeatAt > 45_000L) {
                lastHeartbeatAt = now
                val waited = (now - launchAt) / 1000
                val lastOutput = if (lastExploitAt == 0L) "none"
                else "${(now - lastExploitAt) / 1000}s ago"
                log(
                    "INFO",
                    "Still working Â· ${waited}s elapsed Â· last timer output $lastOutput"
                )
            }
            if (!currentCoroutineContext().isActive) return null
        }

        val tail = adb.shell("tail -n 30 /data/local/tmp/rootbeer_exploit.log 2>/dev/null").output
        if (tail.isNotBlank()) {
            log("WARN", "----- exploit stderr tail -----")
            tail.lineSequence().forEach { log("WARN", it) }
        }
        throw RootFailure(
            "Exploit did not finish in ${EXPLOIT_WINDOW_MS / 60_000} minutes. " +
                "The parked process was left running; reboot if you need to retry."
        )
    }

    private fun stagePayload(): List<File> {
        val dir = File(context.filesDir, "payload")
        dir.mkdirs()
        val names = context.assets.list("payload")?.toList().orEmpty()
        if (names.isEmpty()) throw RootFailure("APK payload missing")

        val stamp = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        }.getOrDefault("1")
        val stampFile = File(dir, ".stamp")
        val current = runCatching { stampFile.readText() }.getOrNull()

        if (current != stamp) {
            log("INFO", "Extracting ${names.size} payload files from the APKâ€¦")
            for (name in names) {
                val out = File(dir, "$name.tmp")
                if (name == "targets") {
                    // The FuguQuest target list is a directory of JSON files.
                    val targetDir = File(dir, "targets")
                    targetDir.mkdirs()
                    context.assets.list("payload/targets")?.forEach { entry ->
                        val target = File(targetDir, entry)
                        context.assets.open("payload/targets/$entry").use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    continue
                }
                context.assets.open("payload/$name").use { input ->
                    if (PayloadText.isScript(name)) {
                        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        out.writeText(PayloadText.normalizeScript(text), Charsets.UTF_8)
                    } else {
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                val target = File(dir, name)
                if (!out.renameTo(target)) {
                    target.delete()
                    if (!out.renameTo(target)) throw RootFailure("Could not stage $name")
                }
            }
            stampFile.writeText(stamp)
        }
        val files = names.map { File(dir, it) }.filter { it.isFile }.toMutableList()
        // Flatten the target directory so the caller sees assets/payload/targets/*.json
        // as logical entries, matching the APK layout.
        File(dir, "targets").listFiles()?.forEach { files += it }
        return files
    }

    private suspend fun detectMagiskPackage(): String? {
        val packages = adb.shell("pm list packages 2>/dev/null").output
            .lineSequence()
            .map { it.removePrefix("package:").trim() }
            .filter { it.contains("magisk", ignoreCase = true) }
            .toList()
        return listOf("com.singularity.magisk", "com.topjohnwu.magisk")
            .firstOrNull { it in packages }
            ?: packages.firstOrNull()
    }

    private suspend fun stageMagiskLauncher(pkg: String?, delaySeconds: Int) {
        if (pkg == null) {
            log("WARN", "No Magisk package found â€” skipping the post-root launcher")
            return
        }
        val component = adb.shell(
            "cmd package resolve-activity --brief $pkg 2>/dev/null | tail -n 1"
        ).output.trim().lineSequence().lastOrNull().orEmpty()

        val body = buildString {
            appendLine("#!/system/bin/sh")
            appendLine("# staged by Rootbeer: open Magisk after zygote comes back")
            // A zygote restart makes system_server reboot the Android framework.
            // On Quest that takes 1-3 minutes before windows can be placed, so
            // keep launching until Magisk actually owns the focused activity.
            // `am start` exits 0 even when the spatial window placement times
            // out, so its exit code is NOT a success signal here.
            appendLine("sleep $delaySeconds")
            if (settings.state.value.autoResetMagiskUi) {
                // Magisk Manager caches root status at process startup; force-stop
                // any pre-root instance so the launch cold-starts against live magiskd.
                appendLine("am force-stop '$pkg' 2>/dev/null || true")
            }
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 180 ]; do")
            appendLine("  echo \"[\$(date '+%H:%M:%S')] attempt \$i\"")
            if (component.contains('/')) {
                appendLine("  am start -n '$component' 2>&1")
            }
            appendLine("  monkey -p '$pkg' -c android.intent.category.LAUNCHER 1 2>&1")
            appendLine("  dumpsys activity activities 2>/dev/null | grep -q 'mFocusedApp=.*$pkg/' && exit 0")
            appendLine("  sleep 2")
            appendLine("  i=\$((i+1))")
            appendLine("done")
            appendLine("echo 'Magisk did not reach the foreground in time'")
        }
        val file = File(context.cacheDir, "rootbeer_open_magisk.sh")
        file.writeText(body)
        adb.push(file, "/data/local/tmp/rootbeer_open_magisk.sh")
        adb.shell("chmod 755 /data/local/tmp/rootbeer_open_magisk.sh")
        log("INFO", "Post-root launcher staged for $pkg")
    }

    private fun connectHint(state: AdbState): String = when (state) {
        AdbState.NeedsPairing ->
            "Pair this app with Wireless debugging first: open Settings â†’ Developer â†’ Wireless " +
                "debugging â†’ Pair device with pairing code, then enter the code in Rootbeer."
        AdbState.Unauthorized ->
            "adbd rejected this app's key. Pair again, or accept the debugging prompt in the headset."
        AdbState.Connecting -> "Still connecting to wireless ADB."
        is AdbState.Error -> state.message
        else ->
            "Wireless ADB is not connected. Pair with Wireless debugging (or `adb tcpip 5555`) and tap Connect."
    }

    private fun tagFor(line: String): String {
        val lower = line.lowercase(Locale.US)
        return when {
            lower.contains("error") || lower.contains("failed") || lower.contains("denied") ||
                lower.contains("panic") || lower.contains("fatal") -> "ERR"
            lower.contains("warn") || lower.contains("missing") -> "WARN"
            lower.contains("ok") || lower.contains("done") || lower.contains("rc=0") ||
                lower.contains("success") || line.startsWith("[+]") -> "OK"
            line.startsWith("=====") -> "INFO"
            else -> "INFO"
        }
    }

    private fun log(tag: String, message: String) {
        val time = TIME.get()!!.format(Date())
        Log.i(TAG, "[$tag] $message")
        _state.update { current ->
            current.copy(logs = (current.logs + LogLine(time, tag, message)).takeLast(800))
        }
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "1.2.6" }

    /** Reads session.log plus only the new bytes of the tmpfs fallback log. */
    private suspend fun readSessionLogs(fallbackOffset: Long): String = runCatching {
        adb.shell(
            "cat /data/local/tmp/session.log 2>/dev/null; echo; " +
                "if [ -r /debug_ramdisk/rootbeer_session.log ]; then " +
                "tail -c +${fallbackOffset + 1} /debug_ramdisk/rootbeer_session.log " +
                "2>/dev/null; fi"
        ).output
    }.getOrDefault("")

    private suspend fun hasSessionDone(fallbackOffset: Long): Boolean =
        readSessionLogs(fallbackOffset).contains("SESSION_DONE")

    private fun tailOf(text: String, lines: Int = 12): String = text.lineSequence()
        .filter { it.isNotBlank() }
        .toList()
        .takeLast(lines)
        .joinToString(" | ")

    private fun size(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    class RootFailure(message: String) : Exception(message)

    companion object {
        private const val TAG = "RootbeerRoot"

        /** Magisk SuPolicy values used by the root-apps screen. */
        const val POLICY_ASK = 0
        const val POLICY_DENY = 1
        const val POLICY_ALLOW = 2
        const val POLICY_RESTRICT = 3

        // The Quest 2 Mochi race needs a long attempt budget (see
        // MOCHI_WINDOW_MS), so the outer cap has to clear it with headroom.
        private const val FLOW_TIMEOUT_MS = 30 * 60_000L
        private const val AFTER_REBOOT_POLLS = 48
        private const val AFTER_REBOOT_DELAY_MS = 4_000L
        // The window is a hard ceiling, not a deadline: a payload that keeps
        // printing is allowed to finish. Silence is handled by EXPLOIT_IDLE_MS.
        private const val EXPLOIT_WINDOW_MS = 9 * 60_000L
        private const val EXPLOIT_IDLE_MS = 3 * 60_000L
        // The FuguQuest orchestrator runs the whole DirtyFrag chain on-device;
        // it is quicker than the Lantern tracefs loop but can restart services.
        private const val DIRTYFRAG_WINDOW_MS = 8 * 60_000L
        private const val DIRTYFRAG_IDLE_MS = 2 * 60_000L
        // Kugel races a KGSL drawobj free and then parks forever holding the
        // fake cred; it usually reports its shell in under a minute.
        private const val KUGEL_WINDOW_MS = 6 * 60_000L
        private const val KUGEL_IDLE_MS = 2 * 60_000L
        // Mochi frees an order-3 slab per attempt and reports its root shell as
        // soon as the forged cred lands. Two field runs on 52371960023100150
        // (8,704 and 33,792 attempts) produced no win, and the long run degraded
        // as it went: rate 45/s -> 22/s and gr 14 ms -> 45-74 ms, with closer
        // releases failing in bursts. The payload was designed for ~2-minute
        // runs, so the budget is deliberately short and the groom is kept at
        // full size: per-attempt quality matters more than attempt count, and a
        // reboot between runs is cheaper than a long degraded sweep.
        private const val MOCHI_WINDOW_MS = 25 * 60_000L
        private const val MOCHI_IDLE_MS = 2 * 60_000L
        // Groom 512 is the slab-shaping pool, not just setup cost: shrinking it
        // to 256 cut setup time but also the chance that the freed socket is
        // reclaimed into the forged control buffer. The park filter is the
        // cheap half to trim, so only that is reduced from the default.
        private const val MOCHI_ATTEMPTS = 40_000
        private const val MOCHI_GROOM = 512
        private const val MOCHI_FILTER = 1023
        // The flag update is a 2-instruction read-modify-write, so a store can
        // only be lost when the racing thread is preempted between its load and
        // its store. Pinning alone prevents exactly that; spinner threads on
        // the ioctl and bind CPUs force the scheduler to rotate them.
        private const val MOCHI_SPREAD = 0
        private const val EXPLOIT_ATTEMPTS = 2
        private const val DAEMON_PROBE_ATTEMPTS = 3
        private const val WARMUP_ATTEMPTS = 2
        private const val WARMUP_WINDOW_MS = 25_000L
        private const val BOOT_SETTLE_SECONDS = 75.0
        private const val MAX_SETTLE_POLLS = 20
        private val TIME = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
        }

        /**
         * Printed by the exploit before it spawns a child, sprays, or plants.
         * Seeing one of these with no session output means a relaunch is safe.
         */
        val SUPPORTED_KERNELS = setOf(
            "5.10.252-g6deb404545b9",
            "5.10.252-g5f77d6a0d7d3",
            "5.10.252-g3da587732ff5",
        )
        val PATCHED_OS_BUILDS = setOf(
            "53145330034700520", // Quest 3 Dec 2026 patched build
            "4183210022500610",  // Quest 3S Dec 2026 patched build
        )

        // Quest 2 build cutovers. Kugel's target table starts at
        // 51831760062400150 and its last public target is 52371960014100150;
        // FuguQuest's newest target is 52242990024200150, so anything above
        // that (including HorizonOS 2.9's 52322490019800150) uses Kugel.
        const val KUGEL_Q2_MIN_BUILD = 51831760062400150L
        const val KUGEL_Q2_SWITCH_BUILD = 52242990024200150L
        const val KUGEL_Q2_MAX_BUILD = 52371960014100150L

        // Mochi targets the 4.19.325-cip132 kernel shipped by HorizonOS 2.10
        // builds 52371960021400150 and 52371960023100150. Both build numbers
        // carry the same kernel image (banner and build-id differ only), so
        // the kernel release is the real gate and any newer build with the
        // same image still works.
        const val MOCHI_Q2_MIN_BUILD = 52371960021400150L
        const val MOCHI_Q2_KERNEL = "4.19.325-cip132-st16-g78e749c3966f"

        private val PRE_PLANT_FAILURES = listOf(
            "event id discovery failed",
            "trace event id probe failed",
            "base calibration failed",
        )
    }
}

