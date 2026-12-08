package com.rootbeergroup.rootbeer.root

import android.content.Context
import android.os.Build
import android.util.Log
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.AdbState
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
import java.util.concurrent.atomic.AtomicInteger

class RootSession(
    private val context: Context,
    private val adb: AdbController,
    private val settings: SettingsStore,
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
    private var watchdog: Job? = null
    private var allowUnverifiedKernel = false

    /**
     * Incremented for every new session. A blocked ADB read can outlive a
     * reset, so every state write is checked against the generation it
     * belongs to; a stale coroutine can never clobber a newer session.
     */
    private val generation = AtomicInteger(0)

    /**
     * [allowUnverifiedKernel] is only true after the root screen showed the
     * kernel warning and the user accepted it.  The payload still refuses an
     * unverified kernel unless it receives the matching environment flag.
     */
    fun start(allowUnverifiedKernel: Boolean = false) {
        if (job?.isActive == true) return
        this.allowUnverifiedKernel = allowUnverifiedKernel
        val run = generation.incrementAndGet()
        _state.value = UiState(phase = Phase.ROOTING)

        job = scope.launch {
            try {
                val finished = withTimeoutOrNull(FLOW_TIMEOUT_MS) { execute(run) }
                if (finished == null) {
                    // The blocking ADB calls may still be finishing, but the UI
                    // must not stay on "Rooting" forever. The detached exploit is
                    // deliberately left running (never kill a parked timer).
                    log("ERR", "Root session timed out after ${FLOW_TIMEOUT_MS / 60_000} minutes.")
                    failRun(
                        run,
                        progress = "Timed out",
                        message = "The root session timed out. Reconnect and tap Retry; " +
                            "the exploit process (if any) was left running on purpose.",
                    )
                }
            } finally {
                // Cancellation, a dropped connection or any other early exit
                // must never leave the card spinning on "Rooting".
                settleIfStuck(run)
            }
        }

        watchdog?.cancel()
        watchdog = scope.launch {
            // The timeout above cannot interrupt a thread parked in a blocking
            // ADB read. This independent watchdog clears the badge anyway and
            // only cancels monitoring; the detached exploit is never killed.
            delay(FLOW_TIMEOUT_MS + 30_000L)
            if (run == generation.get() && _state.value.phase == Phase.ROOTING) {
                log("ERR", "Root session watchdog fired: ADB did not answer.")
                failRun(
                    run,
                    progress = "ADB not responding",
                    message = "Rootbeer stopped waiting for ADB. The exploit was left " +
                        "running on purpose; reconnect ADB and tap Retry.",
                )
                job?.cancel(CancellationException("root session watchdog"))
            }
        }
    }

    private fun failRun(run: Int, progress: String, message: String) {
        if (run != generation.get()) return
        _state.update {
            it.copy(phase = Phase.FAILED, progress = progress, error = message)
        }
    }

    private fun settleIfStuck(run: Int) {
        if (run != generation.get()) return
        if (_state.value.phase != Phase.ROOTING) return
        _state.update {
            it.copy(
                phase = Phase.FAILED,
                progress = "Idle",
                error = "The root session ended before it could verify root. Tap Retry.",
            )
        }
    }

    private fun updateRun(run: Int, block: (UiState) -> UiState) {
        if (run != generation.get()) return
        _state.update(block)
    }

    /**
     * Settles a ROOTING badge left behind by a process that was killed or by a
     * soft reboot. When ADB is already connected, a live root is shown as
     * rooted instead of a false failure.
     */
    suspend fun recoverOrphaned() {
        if (job?.isActive == true) return
        if (_state.value.phase != Phase.ROOTING) return
        if (adb.state.value is AdbState.Connected) {
            val probe = probeRoot()
            if (probe.rooted) {
                logRooted(probe)
                return
            }
        }
        _state.update {
            it.copy(
                phase = Phase.FAILED,
                progress = "Idle",
                error = "The previous root session ended unexpectedly. Tap Retry.",
            )
        }
    }

    /** Cancels monitoring and clears the card. The detached exploit is untouched. */
    fun reset() {
        generation.incrementAndGet()
        watchdog?.cancel()
        watchdog = null
        job?.cancel(CancellationException("reset by user"))
        job = null
        _state.value = UiState()
    }

    /**
     * Stops watching the current session and settles the status. This only
     * cancels monitoring; a detached exploit process is never killed or
     * reaped, matching the rest of the root flow.
     */
    suspend fun stopWaiting() {
        generation.incrementAndGet()
        watchdog?.cancel()
        watchdog = null
        job?.cancel(CancellationException("stopped by user"))
        job = null
        _state.update {
            it.copy(
                phase = Phase.FAILED,
                progress = "Stopped",
                error = "Stopped waiting. The exploit was left running on purpose; " +
                    "reconnect ADB and tap Retry if root did not come up.",
            )
        }
        if (adb.state.value is AdbState.Connected) {
            runCatching { probeRoot() }.getOrNull()?.let { probe ->
                if (probe.rooted) logRooted(probe)
            }
        }
    }

    /** Cheap read-only check so a still-rooted boot shows up without rerunning the exploit. */
    suspend fun checkRootStatus() {
        if (job?.isActive == true) return
        if (adb.state.value !is AdbState.Connected) return
        val probe = probeRoot()
        if (probe.rooted) logRooted(probe)
    }

    private fun logRooted(probe: RootProbe) {
        if (probe.viaDaemon) {
            log("OK", "Root is active for this boot · uid-0 daemon · ${probe.mode}")
        } else {
            log("OK", "Root is active for this boot · magiskd ${probe.magiskd.ifBlank { "?" }} · ${probe.mode}")
        }
        _state.update {
            it.copy(
                phase = Phase.DONE,
                rooted = true,
                progress = if (probe.viaDaemon) "Root active (daemon)" else "Root active",
                detail = if (probe.viaDaemon) {
                    "uid 0 · Rootbeer daemon (Magisk unavailable)"
                } else {
                    "uid 0 · magiskd ${probe.magiskd.ifBlank { "?" }} · ${probe.mode}"
                },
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
            "timeout 15 su -c 'magisk --sqlite \"SELECT uid,policy FROM policies\"' 2>&1 " +
                "|| echo __POLICY_FAIL__"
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
            "timeout 15 su -c 'magisk --sqlite \"$sql\"' 2>&1 " +
                "|| echo __POLICY_FAIL__"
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
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.US)
        val failed = lower.contains("__policy_fail__")
        return when {
            lower.contains("inaccessible or not found") ->
                "Magisk is not running on this boot — root with Magisk first"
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
                "Magisk is not running on this boot — root with Magisk first"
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
     * Root is considered live when either su actually returns uid 0, the
     * Magisk daemon is running with SELinux permissive and /system/bin/su
     * present, or the uid-0 fallback daemon answers. The second form matters
     * because a fresh su request can block on the Magisk prompt: a blank su
     * output is not proof that root failed.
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
        val result = runCatching {
            adb.shell("cat /data/local/tmp/rootbeer_result 2>/dev/null").output
        }.getOrDefault("")
        val suVisible = suPath.isNotBlank() || result.contains("su_path=present")
        val suUid = if (magiskd.isNotBlank() && enforce == "0" && suVisible) {
            ""
        } else {
            runCatching {
                adb.shell("timeout -k 2 8 su -c 'id -u' 2>/dev/null").output.trim()
            }.getOrDefault("")
        }
        val magiskRooted = suUid == "0" ||
            (magiskd.isNotBlank() && enforce == "0" && suVisible)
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
                        "timeout 8 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null"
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
                            "(${attempt * (AFTER_REBOOT_DELAY_MS / 1000L).toInt()}s)…"
                    )
                }
            }
            delay(AFTER_REBOOT_DELAY_MS)
        }
        return last
    }

    private suspend fun execute(run: Int) {
        try {
            val s = settings.state.value
            val check = DeviceGate.check(s.questModel)
            log("INFO", "Rootbeer engine ${appVersion()} — CVE-2026-98260")
            log(
                "INFO",
                "Target: ${Build.MODEL} (${check.device}) · build ${check.buildLabel} · " +
                    "API ${Build.VERSION.SDK_INT}"
            )
            log(
                "INFO",
                "Kernel: ${check.kernel.ifBlank { "unreadable" }} · " +
                    if (check.kernelVerified) "calibrated" else "unverified"
            )
            check.problem?.let { throw RootFailure(it) }
            if (check.kernelVerified) {
                log("OK", "Kernel matches the calibrated 2.10 image")
            } else if (!allowUnverifiedKernel) {
                throw RootFailure(
                    "Kernel ${check.kernel.ifBlank { "unknown" }} is not verified. " +
                        "Confirm the kernel warning to continue; an uncalibrated kernel " +
                        "can fail or reboot the headset."
                )
            } else {
                log(
                    "WARN",
                    "KERNEL_UNVERIFIED: ${check.kernel.ifBlank { "unknown" }} — " +
                        "continuing after the user acknowledged the risk"
                )
            }

            var adbState = adb.state.value
            if (adbState !is AdbState.Connected) {
                log("EXEC", "Connecting wireless ADB…")
                adbState = adb.connect()
                if (adbState !is AdbState.Connected) {
                    throw RootFailure(connectHint(adbState))
                }
            }
            val connected = adbState as AdbState.Connected
            log("OK", "ADB connected · ${connected.via} · shell uid ${connected.shellUid}")

            val shellId = adb.shell("id").output.trim()
            if (!shellId.contains("uid=2000")) {
                throw RootFailure("ADB shell is not the shell user. Got: $shellId")
            }

            updateRun(run) { it.copy(progress = "Checking root state…") }
            val preProbe = probeRoot()
            val alreadyRooted = preProbe.rooted

            if (alreadyRooted) {
                log("OK", "Root is already active for this boot — skipping the exploit")
            } else {
                updateRun(run) { it.copy(progress = "Staging payload…") }
                val payload = stagePayload()
                val selectedAsset = s.questModel.asset
                for ((index, file) in payload.withIndex()) {
                    // Never push the legacy `timer` asset (and do not let the
                    // unselected model's binary reach the headset).  Exactly
                    // one Lantern binary becomes /data/local/tmp/timer; the
                    // payload repeats the full-tag check before tracefs.
                    if (file.name == "timer") continue
                    if (file.name == "Lantern-3" || file.name == "Lantern-3s") {
                        if (file.name != selectedAsset) continue
                        log(
                            "EXEC",
                            "Push ${file.name} → timer (${size(file.length())}) " +
                                "[${index + 1}/${payload.size}]"
                        )
                        adb.push(file, "/data/local/tmp/timer")
                        continue
                    }
                    log("EXEC", "Push ${file.name} (${size(file.length())}) [${index + 1}/${payload.size}]")
                    adb.push(file, "/data/local/tmp/${file.name}")
                }

                log("EXEC", "chmod payload")
                adb.shell(
                    "chmod 0777 /data/local/tmp 2>/dev/null; " +
                        "chmod 755 /data/local/tmp/timer /data/local/tmp/submount /data/local/tmp/asuid " +
                        "/data/local/tmp/fixdir /data/local/tmp/session.sh " +
                        "/data/local/tmp/singularity_magisk.sh /data/local/tmp/rb_daemon " +
                        "/data/local/tmp/rb_su"
                )
                adb.shell(
                    "chmod 644 /data/local/tmp/librootbeer_su.so " +
                        "/data/local/tmp/singularity-Magisk.apk"
                )

                updateRun(run) { it.copy(progress = "Running the exploit…") }
                waitForSystemSettled()
                runExploit()
            }

            updateRun(run) { it.copy(progress = "Verifying root and su…") }
            val probe = probeRoot()
            val result = runCatching {
                adb.shell("cat /data/local/tmp/rootbeer_result 2>/dev/null").output.trim()
            }.getOrDefault("")
            val verified = runCatching {
                adb.shell(
                    "grep -hE '^(uid=0|init_su_rc=|SESSION_DONE|payload_rc=|CAPS_LIMITED|" +
                        "daemon_sock=|daemon_spare=|root_backend=)' " +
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
            if (result.isNotBlank()) result.lineSequence().forEach { log("INFO", it) }

            var softRebooted = false
            // Settle the badge as soon as root is proven. The Magisk launch,
            // the zygote reload and the ADB reconnect after it must never leave
            // the card spinning on "Rooting" once root is actually up.
            if (probe.viaDaemon) {
                log(
                    "WARN",
                    "Magisk is unavailable on this device; root commands run through the " +
                        "Rootbeer uid-0 daemon (/data/local/tmp/rb_su)."
                )
                log("OK", "uid-0 daemon answered · SELinux ${probe.mode}")
                updateRun(run) {
                    it.copy(
                        phase = Phase.DONE,
                        rooted = true,
                        progress = "Root active (daemon)",
                        detail = "uid 0 · Rootbeer daemon (Magisk unavailable)",
                        error = null,
                    )
                }
            } else {
                log("OK", "su ready · magiskd ${probe.magiskd.ifBlank { "?" }} · SELinux ${probe.mode}")
                if (probe.suUid == "0") log("INFO", "su -c id -u -> 0")
                if (probe.suPath.isNotBlank()) log("INFO", probe.suPath)
                updateRun(run) {
                    it.copy(
                        phase = Phase.DONE,
                        rooted = true,
                        progress = "Root active",
                        detail = "uid 0 · magiskd ${probe.magiskd.ifBlank { "?" }} · ${probe.mode}",
                        error = null,
                    )
                }

                // Re-read the switches here, not from the snapshot taken when
                // the run started: turning "Soft reboot after root" off while
                // the exploit is running must actually skip the reboot and let
                // the session finish as rooted.
                val live = settings.state.value
                if (s.softReboot && !live.softReboot && !alreadyRooted) {
                    log(
                        "INFO",
                        "Soft reboot was turned off during this run — ending without " +
                            "restarting zygote."
                    )
                }
                val magiskPkg = detectMagiskPackage()
                if (live.softReboot || live.openMagisk) {
                    stageMagiskLauncher(
                        magiskPkg,
                        if (live.softReboot && !alreadyRooted) 12 else 1,
                    )
                }

                if (live.softReboot && !alreadyRooted) {
                    // A zygote restart is the point where a fragile magiskd
                    // dies. Make sure the uid-0 daemon is answering first, so
                    // root survives even if Magisk does not come back.
                    val spare = runCatching {
                        adb.shell(
                            "timeout 8 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null"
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
                    updateRun(run) { it.copy(progress = "Soft rebooting (zygote)…") }
                    if (magiskPkg != null) {
                        log("EXEC", "Arming the Magisk launcher for after the reload")
                        adb.shell(
                            "su -c 'setsid /data/local/tmp/rootbeer_open_magisk.sh " +
                                ">/data/local/tmp/rootbeer_open_magisk.log 2>&1 < /dev/null &'"
                        )
                    }
                    log("WARN", "Soft reboot: restarting zygote — the headset UI will reload")
                    delay(2000)
                    val restart = runCatching {
                        adb.shell(
                            "timeout 15 su -c 'setprop ctl.restart zygote' 2>&1"
                        ).output.trim()
                    }.getOrDefault("")
                    if (restart.isNotBlank()) log("INFO", restart)
                    log("INFO", "Zygote restart requested. Magisk opens when the UI is back.")
                    softRebooted = true
                } else if (live.openMagisk) {
                    log("EXEC", "Opening Magisk")
                    adb.shell(
                        "su -c 'setsid /data/local/tmp/rootbeer_open_magisk.sh " +
                            ">/data/local/tmp/rootbeer_open_magisk.log 2>&1 < /dev/null &'"
                    )
                }
            }

            val finalProbe = if (softRebooted) {
                log("INFO", "Waiting for ADB and root after the soft reboot…")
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
                    updateRun(run) {
                        it.copy(
                            phase = Phase.DONE,
                            rooted = true,
                            progress = "Root active (daemon)",
                            detail = "uid 0 · Rootbeer daemon (after soft reboot)",
                        )
                    }
                } else {
                    log("OK", "Root active after soft reboot · magiskd ${after.magiskd.ifBlank { "?" }}")
                    updateRun(run) {
                        it.copy(
                            phase = Phase.DONE,
                            rooted = true,
                            progress = "Root active",
                            detail = "uid 0 · magiskd ${after.magiskd.ifBlank { "?" }} · ${after.mode}",
                        )
                    }
                }
                after
            } else {
                probe
            }

            updateRun(run) {
                it.copy(
                    phase = Phase.DONE,
                    rooted = true,
                    progress = when {
                        finalProbe.viaDaemon -> "Root active (daemon)"
                        softRebooted -> "Soft reboot requested"
                        else -> "Root active"
                    },
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.e(TAG, "root flow failed", t)
            log("ERR", t.message ?: t.javaClass.simpleName)
            if (run == generation.get()) {
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        progress = "Failed",
                        error = t.message ?: t.javaClass.simpleName,
                    )
                }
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
                    "waiting ${wait}s before the exploit…"
            )
            _state.update { it.copy(progress = "Waiting for Android to settle…") }
            delay(wait * 1_000L)
        }
        throw RootFailure(
            "Could not confirm that Android finished starting (no uptime from ADB). " +
                "Reconnect wireless ADB and tap Retry."
        )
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
        warmUpTracefs()
        var attempt = 1
        while (true) {
            val retry = launchAndWatch(attempt)
            if (retry == null) return
            if (attempt >= EXPLOIT_ATTEMPTS) {
                throw RootFailure(
                    "$retry Tracefs did not initialise after $EXPLOIT_ATTEMPTS attempts; " +
                        "reboot the headset and try again."
                )
            }
            attempt++
            log("WARN", "Exploit exited before planting; retrying ($attempt/$EXPLOIT_ATTEMPTS)…")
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
        for (attempt in 1..WARMUP_ATTEMPTS) {
            log("INFO", "Warming up tracefs ($attempt/$WARMUP_ATTEMPTS)…")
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
                "/data/local/tmp/rootbeer_result; " +
                ": > /data/local/tmp/session.log; chmod 0666 /data/local/tmp/session.log; " +
                ": > /data/local/tmp/rootbeer_result; chmod 0666 /data/local/tmp/rootbeer_result; " +
                ": > /data/local/tmp/rootbeer_daemon.log; chmod 0666 /data/local/tmp/rootbeer_daemon.log"
        )
        log(
            "EXEC",
            "Launching timer caps run session.sh" + if (attempt > 1) " (attempt $attempt)" else ""
        )
        // adbd SIGKILLs the shell's whole process group when the stream closes.
        // `setsid` moves timer into its own session so it keeps running (and can
        // park while holding a failed-plant zombie). Keep the shell alive for a
        // moment so setsid() has definitely completed before adbd tears the
        // group down. Never kill the parked timer afterwards.
        val kernelAck =
            if (allowUnverifiedKernel &&
                !DeviceGate.check(settings.state.value.questModel).kernelVerified
            ) {
                "RB_ACCEPT_UNVERIFIED_KERNEL=1 "
            } else {
                ""
            }
        val started = adb.shell(
            "${kernelAck}setsid /data/local/tmp/timer caps run /data/local/tmp/session.sh " +
                ">/data/local/tmp/rootbeer_exploit.log 2>&1 < /dev/null & " +
                "sleep 2; echo started:$!"
        ).output.trim()
        log("INFO", started.ifBlank { "exploit started" })

        var seen = 0
        val launchAt = System.currentTimeMillis()
        var checkedStart = false
        val deadline = launchAt + EXPLOIT_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            delay(2_500)
            val text = runCatching {
                adb.shell("cat /data/local/tmp/session.log 2>/dev/null").output
            }.getOrDefault("")
            if (text.isNotBlank()) {
                val lines = text.lineSequence().toList()
                if (lines.size > seen) {
                    lines.drop(seen).forEach { line ->
                        if (line.isNotBlank()) log(tagFor(line), line)
                    }
                    seen = lines.size
                }
            }
            if (text.contains("SESSION_DONE")) {
                log("OK", "Session finished")
                return null
            }

            // The session epilogue can stall on a Magisk su prompt that cannot
            // render in VR. The payload has already finished at that point, so
            // stop waiting as soon as root actually answers: the card must
            // settle on Rooted even if session.sh never prints SESSION_DONE.
            if (text.contains("payload_rc=0") && probeRoot().rooted) {
                log("OK", "Root is live; not waiting for the session epilogue")
                return null
            }

            val early = runCatching {
                adb.shell("cat /data/local/tmp/rootbeer_exploit.log 2>/dev/null").output
            }.getOrDefault("")

            // Discovery and calibration finish before any child is spawned or
            // any slab is sprayed, so a failure there can be retried safely.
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

            if (!checkedStart && System.currentTimeMillis() - launchAt > 20_000L) {
                checkedStart = true
                if (text.isBlank() && early.isBlank()) {
                    throw RootFailure(
                        "The exploit process did not start. Wireless ADB may have dropped the " +
                            "detached process — reconnect and tap Retry."
                    )
                }
                if (early.isNotBlank()) {
                    log("INFO", "Exploit is running (${early.lineSequence().count()} log lines so far)")
                }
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
            log("INFO", "Extracting ${names.size} payload files from the APK…")
            for (name in names) {
                val out = File(dir, "$name.tmp")
                context.assets.open("payload/$name").use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
                val target = File(dir, name)
                if (!out.renameTo(target)) {
                    target.delete()
                    if (!out.renameTo(target)) throw RootFailure("Could not stage $name")
                }
            }
            stampFile.writeText(stamp)
        }
        return names.map { File(dir, it) }.filter { it.isFile }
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
            log("WARN", "No Magisk package found — skipping the post-root launcher")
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
            "Pair this app with Wireless debugging first: open Settings → Developer → Wireless " +
                "debugging → Pair device with pairing code, then enter the code in Rootbeer."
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
        // SimpleDateFormat is not thread-safe; checkRootStatus/probe logs can
        // race with a running flow.
        val time = synchronized(TIME) { TIME.format(Date()) }
        Log.i(TAG, "[$tag] $message")
        _state.update { current ->
            current.copy(logs = (current.logs + LogLine(time, tag, message)).takeLast(800))
        }
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "1.2.2.2" }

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

        private const val FLOW_TIMEOUT_MS = 10 * 60_000L
        private const val AFTER_REBOOT_POLLS = 48
        private const val AFTER_REBOOT_DELAY_MS = 4_000L
        private const val EXPLOIT_WINDOW_MS = 4 * 60_000L
        private const val EXPLOIT_ATTEMPTS = 2
        private const val DAEMON_PROBE_ATTEMPTS = 3
        private const val WARMUP_ATTEMPTS = 2
        private const val WARMUP_WINDOW_MS = 25_000L
        private const val BOOT_SETTLE_SECONDS = 75.0
        private const val MAX_SETTLE_POLLS = 20
        private val TIME = SimpleDateFormat("HH:mm:ss", Locale.US)

        /**
         * Printed by the exploit before it spawns a child, sprays, or plants.
         * Seeing one of these with no session output means a relaunch is safe.
         */
        private val PRE_PLANT_FAILURES = listOf(
            "event id discovery failed",
            "trace event id probe failed",
            "base calibration failed",
        )
    }
}
