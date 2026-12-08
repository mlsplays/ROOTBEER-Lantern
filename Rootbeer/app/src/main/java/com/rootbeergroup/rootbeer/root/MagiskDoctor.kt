package com.rootbeergroup.rootbeer.root

import android.content.Context
import android.util.Log
import com.rootbeergroup.rootbeer.adb.AdbController
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.core.ActivityLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class CheckState { OK, WARN, FAIL }

data class HealthCheck(
    val id: String,
    val title: String,
    val value: String,
    val detail: String,
    val state: CheckState,
)

data class MagiskHealthReport(
    val checks: List<HealthCheck>,
    val zygiskEnabled: Boolean,
    val magiskPackage: String?,
    val checkedAt: Long = System.currentTimeMillis(),
) {
    val healthyCount: Int get() = checks.count { it.state == CheckState.OK }
    val issueCount: Int get() = checks.count { it.state != CheckState.OK }
    val allHealthy: Boolean get() = checks.isNotEmpty() && issueCount == 0
}

data class MagiskModule(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val enabled: Boolean,
    val pendingRemove: Boolean,
)

data class RepairResult(
    val ok: Boolean,
    val steps: List<String>,
    val summary: String,
)

/**
 * Live 10-point diagnostic, 1-tap repair engine, Zygisk control, and module
 * manager for Rootbeer's runtime-only Root + Singularity Magisk stack.
 *
 * Every repair operates through the uid-0 daemon (`rb_su`) or Magisk `su` over
 * wireless ADB and never writes to any system partition.
 */
class MagiskDoctor(
    private val context: Context,
    private val adb: AdbController,
    private val log: ActivityLog? = null,
) {
    suspend fun inspect(): MagiskHealthReport = withContext(Dispatchers.IO) {
        if (adb.state.value !is AdbState.Connected) {
            return@withContext MagiskHealthReport(
                checks = listOf(
                    HealthCheck(
                        id = "adb",
                        title = "Wireless ADB",
                        value = "disconnected",
                        detail = "Connect wireless ADB first to inspect live root and Magisk state.",
                        state = CheckState.FAIL,
                    )
                ),
                zygiskEnabled = false,
                magiskPackage = null,
            )
        }

        val script = """
            DEV=${'$'}(getprop ro.product.device 2>/dev/null | tr -d '\r')
            echo "DEV=${'$'}DEV"
            OS_BUILD=${'$'}(getprop ro.build.version.incremental 2>/dev/null | tr -d '\r')
            echo "OS_BUILD=${'$'}OS_BUILD"
            KERNEL=${'$'}(uname -r 2>/dev/null | tr -d '\r')
            echo "KERNEL=${'$'}KERNEL"
            ENF=${'$'}(cat /sys/fs/selinux/enforce 2>/dev/null || echo "?")
            echo "ENF=${'$'}ENF"
            DAEMON_UID=${'$'}(timeout -k 2 5 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null | tr -d '\r')
            echo "DAEMON_UID=${'$'}DAEMON_UID"
            MAGISK_PID=${'$'}(pidof magiskd 2>/dev/null | awk '{print ${'$'}1}')
            echo "MAGISK_PID=${'$'}MAGISK_PID"
            SU_UID=${'$'}(timeout -k 2 6 /system/bin/su -c 'id -u' 2>/dev/null | tr -d '\r')
            echo "SU_UID=${'$'}SU_UID"
            MAGISK_VER=${'$'}(timeout -k 2 5 /system/bin/magisk -v 2>/dev/null | tr -d '\r')
            echo "MAGISK_VER=${'$'}MAGISK_VER"
            MGR_PKG=${'$'}(pm list packages 2>/dev/null | sed -n 's/^package://p' | grep -i magisk | head -n 1 | tr -d '\r')
            echo "MGR_PKG=${'$'}MGR_PKG"
            MGR_PID=""
            if [ -n "${'$'}MGR_PKG" ]; then
              MGR_PID=${'$'}(pidof "${'$'}MGR_PKG" 2>/dev/null | awk '{print ${'$'}1}')
            fi
            echo "MGR_PID=${'$'}MGR_PID"
            GUARD_PID=${'$'}(cat /data/local/tmp/rootbeer_guard.pid 2>/dev/null | tr -d '\r')
            GUARD_ALIVE=no
            if [ -n "${'$'}GUARD_PID" ] && kill -0 "${'$'}GUARD_PID" 2>/dev/null; then GUARD_ALIVE=yes; fi
            if ps -A -o args 2>/dev/null | grep -q '[g]uard.sh'; then GUARD_ALIVE=yes; fi
            echo "GUARD_ALIVE=${'$'}GUARD_ALIVE"
            echo "GUARD_PID=${'$'}GUARD_PID"
            TMP_SU=${'$'}(ls -ld /data/local/tmp/su 2>/dev/null | tr -d '\r')
            echo "TMP_SU=${'$'}TMP_SU"

            ROOT_CMD=""
            if [ "${'$'}DAEMON_UID" = "0" ]; then
              ROOT_CMD="/data/local/tmp/rb_su -c"
            elif [ "${'$'}SU_UID" = "0" ]; then
              ROOT_CMD="/system/bin/su -c"
            fi

            if [ -n "${'$'}ROOT_CMD" ]; then
              timeout -k 2 12 ${'$'}ROOT_CMD '
                MP=${'$'}(pidof magiskd 2>/dev/null | awk "{print \${'$'}1}")
                SHIM_OK=no
                if [ -n "${'$'}MP" ] && grep -q "librootbeer_su.so" "/proc/${'$'}MP/maps" 2>/dev/null; then
                  SHIM_OK=yes
                fi
                echo "SHIM_OK=${'$'}SHIM_OK"

                MIRROR_ID=${'$'}(stat -Lc "%d:%i" /system/bin/magisk 2>/dev/null)
                DAEMON_ID=""
                if [ -n "${'$'}MP" ]; then
                  DAEMON_ID=${'$'}(stat -Lc "%d:%i" "/proc/${'$'}MP/exe" 2>/dev/null)
                fi
                echo "MIRROR_ID=${'$'}MIRROR_ID"
                echo "DAEMON_ID=${'$'}DAEMON_ID"

                DB_MODE=${'$'}(stat -c "%a" /data/adb/magisk.db 2>/dev/null)
                echo "DB_MODE=${'$'}DB_MODE"
                DB_WRITABLE=no
                if [ -x /debug_ramdisk/magisk64 ]; then
                  if timeout -k 2 6 /debug_ramdisk/magisk64 --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES(\"rootbeer_doc\",1)" >/dev/null 2>&1; then
                    timeout -k 2 6 /debug_ramdisk/magisk64 --sqlite "DELETE FROM settings WHERE key=\"rootbeer_doc\"" >/dev/null 2>&1
                    DB_WRITABLE=yes
                  fi
                  ZYG=${'$'}(timeout -k 2 6 /debug_ramdisk/magisk64 --sqlite "SELECT value FROM settings WHERE key=\"zygisk\"" 2>/dev/null | sed -n "s/^value=//p" | head -n 1)
                  echo "ZYGISK=${'$'}ZYG"
                fi
                echo "DB_WRITABLE=${'$'}DB_WRITABLE"

                APPUID=${'$'}(pm list packages -U com.rootbeergroup.rootbeer 2>/dev/null | sed -n "s/.*uid:\([0-9]*\).*/\1/p" | head -n 1)
                APP_SU=""
                if [ -n "${'$'}APPUID" ] && [ -x /data/local/tmp/asuid ] && [ -e /system/bin/su ]; then
                  APP_SU=${'$'}(timeout -k 2 6 /data/local/tmp/asuid "${'$'}APPUID" /system/bin/su -c "id -u" 2>/dev/null | tr -d "\r")
                fi
                echo "APP_SU=${'$'}APP_SU"

                MGR_PKG=${'$'}(pm list packages 2>/dev/null | sed -n "s/^package://p" | grep -i magisk | head -n 1)
                MGR_STALE=no
                if [ -n "${'$'}MGR_PKG" ] && [ -n "${'$'}MP" ]; then
                  MGR_P=${'$'}(pidof "${'$'}MGR_PKG" 2>/dev/null | awk "{print \${'$'}1}")
                  if [ -n "${'$'}MGR_P" ]; then
                    T_MGR=${'$'}(stat -c %Y "/proc/${'$'}MGR_P" 2>/dev/null || echo 0)
                    T_MAG=${'$'}(stat -c %Y "/proc/${'$'}MP" 2>/dev/null || echo 0)
                    if [ "${'$'}T_MGR" -gt 0 ] && [ "${'$'}T_MAG" -gt 0 ] && [ "${'$'}T_MGR" -lt "${'$'}T_MAG" ]; then
                      MGR_STALE=yes
                    fi
                  fi
                fi
                echo "MGR_STALE=${'$'}MGR_STALE"
              ' 2>/dev/null
            fi
        """.trimIndent()

        val raw = runCatching { adb.shell(script, timeoutMs = 20_000).output }.getOrDefault("")
        val map = parseKeyValues(raw)

        val dev = map["DEV"].orEmpty()
        val osBuild = map["OS_BUILD"].orEmpty()
        val kernel = map["KERNEL"].orEmpty()
        val enf = map["ENF"].orEmpty()
        val daemonUid = map["DAEMON_UID"].orEmpty()
        val magiskPid = map["MAGISK_PID"].orEmpty()
        val suUid = map["SU_UID"].orEmpty()
        val magiskVer = map["MAGISK_VER"].orEmpty()
        val shimOk = map["SHIM_OK"] == "yes"
        val mirrorId = map["MIRROR_ID"].orEmpty()
        val daemonId = map["DAEMON_ID"].orEmpty()
        val dbMode = map["DB_MODE"].orEmpty()
        val dbWritable = map["DB_WRITABLE"] == "yes"
        val mgrPkg = map["MGR_PKG"].orEmpty().ifBlank { null }
        val mgrStale = map["MGR_STALE"] == "yes"
        val appSu = map["APP_SU"].orEmpty()
        val tmpSu = map["TMP_SU"].orEmpty()
        val guardAlive = map["GUARD_ALIVE"] == "yes"
        val guardPid = map["GUARD_PID"].orEmpty()
        val zygiskEnabled = map["ZYGISK"] == "1"

        val mirrorMatches = mirrorId.isNotBlank() && daemonId.isNotBlank() && mirrorId == daemonId

        val kernelSupported = kernel in RootSession.SUPPORTED_KERNELS && osBuild !in RootSession.PATCHED_OS_BUILDS
        val deviceSupported = dev == "eureka" || dev == "panther"
        val deviceLabel = when (dev) {
            "eureka" -> "Quest 3 (eureka)"
            "panther" -> "Quest 3S (panther)"
            else -> dev.ifBlank { "unknown" }
        }

        val checks = listOf(
            HealthCheck(
                id = "kernel",
                title = "Kernel & firmware profile",
                value = if (kernel.isNotBlank()) kernel else "unknown",
                detail = when {
                    osBuild in RootSession.PATCHED_OS_BUILDS ->
                        "$deviceLabel build $osBuild has patched firmware; Lantern cannot root it."
                    !deviceSupported ->
                        "Device '$deviceLabel' is not Quest 3 (eureka) or Quest 3S (panther)."
                    kernelSupported ->
                        "$deviceLabel · verified kernel profile (OS build ${osBuild.ifBlank { "?" }})."
                    else ->
                        "$deviceLabel is on an uncalibrated kernel (expected ${RootSession.SUPPORTED_KERNELS.joinToString(" or ")})."
                },
                state = if (deviceSupported && kernelSupported) CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "selinux",
                title = "SELinux mode",
                value = when (enf) {
                    "0" -> "Permissive"
                    "1" -> "Enforcing"
                    else -> "Unknown"
                },
                detail = if (enf == "0") "Magisk and runtime mounts are permitted."
                else "SELinux is enforcing; Magisk cannot run on this boot (daemon-only).",
                state = if (enf == "0") CheckState.OK else CheckState.WARN,
            ),
            HealthCheck(
                id = "daemon",
                title = "Rootbeer uid-0 daemon",
                value = if (daemonUid == "0") "active (uid 0)" else "offline",
                detail = if (daemonUid == "0") "Hot-spare daemon answers /data/local/tmp/rb_su."
                else "Daemon is not answering; run the root flow first.",
                state = if (daemonUid == "0") CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "magiskd",
                title = "Magisk daemon (magiskd)",
                value = if (magiskPid.isNotBlank()) "PID $magiskPid · ${magiskVer.ifBlank { "active" }}" else "not running",
                detail = when {
                    magiskPid.isBlank() -> "magiskd is not running. Tap Repair Root & Magisk to restart it."
                    suUid != "0" -> "magiskd is alive but su did not return uid 0. Tap Repair to rebuild."
                    else -> "magiskd is alive and /system/bin/su answers uid 0."
                },
                state = when {
                    magiskPid.isNotBlank() && suUid == "0" -> CheckState.OK
                    magiskPid.isNotBlank() -> CheckState.WARN
                    else -> CheckState.FAIL
                },
            ),
            HealthCheck(
                id = "shim",
                title = "SU prompt shim",
                value = if (shimOk) "loaded" else "not loaded",
                detail = if (shimOk) "librootbeer_su.so is mapped inside magiskd."
                else "Prompt shim is missing from magiskd; tap Repair to reload it.",
                state = if (shimOk) CheckState.OK else CheckState.WARN,
            ),
            HealthCheck(
                id = "mirror",
                title = "/system/bin/su mirror inode",
                value = when {
                    mirrorMatches -> "matched ($mirrorId)"
                    mirrorId.isBlank() -> "missing"
                    else -> "stale ($mirrorId ≠ $daemonId)"
                },
                detail = if (mirrorMatches) "/system/bin/magisk matches running magiskd (is_client passes)."
                else "Mirror inode does not match magiskd — app su calls will fail until rebuilt.",
                state = if (mirrorMatches) CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "db",
                title = "magisk.db writability",
                value = if (dbWritable) "writable (mode ${dbMode.ifBlank { "?" }})" else "read-only / unreachable (mode ${dbMode.ifBlank { "?" }})",
                detail = if (dbWritable) "Superuser grants and settings persist cleanly."
                else "magisk.db is not writable; Superuser toggles will not stick until repaired.",
                state = if (dbWritable) CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "manager",
                title = "Magisk Manager app",
                value = when {
                    mgrPkg == null -> "not installed"
                    mgrStale -> "$mgrPkg (stale process)"
                    else -> mgrPkg
                },
                detail = when {
                    mgrPkg == null -> "Singularity Magisk Manager is not installed."
                    mgrStale -> "Magisk Manager started before magiskd — Superuser tab will appear greyed out until force-stopped."
                    else -> "Manager is installed and fresh relative to magiskd."
                },
                state = when {
                    mgrPkg == null -> CheckState.FAIL
                    mgrStale -> CheckState.WARN
                    else -> CheckState.OK
                },
            ),
            HealthCheck(
                id = "appsu",
                title = "App-UID su path",
                value = if (appSu == "0") "verified (uid 0)" else "failed (${appSu.ifBlank { "no answer" }})",
                detail = if (appSu == "0") "Apps granted Allow in Magisk receive real root."
                else "App-UID su failed; rebuild the mirror and re-seed policies with Repair.",
                state = if (appSu == "0") CheckState.OK else CheckState.FAIL,
            ),
            HealthCheck(
                id = "tmpsu",
                title = "/data/local/tmp/su link",
                value = when {
                    tmpSu.contains("-> /system/bin/su") -> "linked -> /system/bin/su"
                    tmpSu.isNotBlank() -> "present (custom)"
                    else -> "missing"
                },
                detail = if (tmpSu.isNotBlank()) "Native root tools and patchers can find /data/local/tmp/su."
                else "Compatibility symlink is absent; Repair can create it when Magisk is healthy.",
                state = if (tmpSu.isNotBlank()) CheckState.OK else CheckState.WARN,
            ),
            HealthCheck(
                id = "guard",
                title = "Root supervisor (guard.sh)",
                value = if (guardAlive) "running (PID ${guardPid.ifBlank { "active" }})" else "stopped",
                detail = if (guardAlive) "Automatically repairs magiskd, mirror, and new app policies."
                else "Supervisor is not running; tap Repair to arm it.",
                state = if (guardAlive) CheckState.OK else CheckState.WARN,
            ),
        )

        MagiskHealthReport(
            checks = checks,
            zygiskEnabled = zygiskEnabled,
            magiskPackage = mgrPkg,
        )
    }

    /**
     * Repairs every recoverable Magisk / mirror / DB / Manager / guard issue in
     * one shot without re-running the kernel exploit or touching partitions.
     */
    suspend fun repairAll(onStep: (String) -> Unit = {}): RepairResult = withContext(Dispatchers.IO) {
        val steps = mutableListOf<String>()
        fun record(msg: String) {
            steps += msg
            onStep(msg)
        }
        if (adb.state.value !is AdbState.Connected) {
            return@withContext RepairResult(false, listOf("Wireless ADB is not connected."), "Connect ADB first.")
        }

        val rootPrefix = resolveRootPrefix()
            ?: return@withContext RepairResult(
                false,
                listOf("Neither rb_su nor Magisk su answers as uid 0."),
                "Root the headset first before repairing Magisk.",
            )
        record("Using root backend: $rootPrefix")

        val repairScript = """
            set -u
            SHIM=/data/local/tmp/librootbeer_su.so
            MAGISK64=/debug_ramdisk/magisk64
            [ -x "${'$'}MAGISK64" ] || MAGISK64=/data/adb/magisk/magisk64

            # 1. Repair DB permissions
            for f in /data/adb/magisk.db /data/adb/magisk.db-journal /data/adb/magisk.db-wal /data/adb/magisk.db-shm; do
              [ -e "${'$'}f" ] && chmod 600 "${'$'}f" 2>/dev/null
            done
            echo "STEP:Repaired magisk.db permissions (0600)"

            # 2. Re-stage stub.apk if missing so Magisk Manager never self-uninstalls
            if [ -f /data/adb/magisk/stub.apk ] && [ ! -f /debug_ramdisk/stub.apk ]; then
              cp -af /data/adb/magisk/stub.apk /debug_ramdisk/stub.apk 2>/dev/null
              chmod 644 /debug_ramdisk/stub.apk 2>/dev/null
              echo "STEP:Re-staged /debug_ramdisk/stub.apk"
            fi

            # 3. Check magiskd health, shim, and DB write; restart if needed
            NEED_RESTART=no
            MP=${'$'}(pidof magiskd 2>/dev/null | awk '{print ${'$'}1}')
            if [ -z "${'$'}MP" ]; then
              NEED_RESTART=yes
            else
              if [ -f "${'$'}SHIM" ] && ! grep -q 'librootbeer_su.so' "/proc/${'$'}MP/maps" 2>/dev/null; then
                NEED_RESTART=yes
              fi
              if ! timeout -k 2 6 "${'$'}MAGISK64" --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES('rootbeer_doc',1)" >/dev/null 2>&1; then
                NEED_RESTART=yes
              else
                timeout -k 2 6 "${'$'}MAGISK64" --sqlite "DELETE FROM settings WHERE key='rootbeer_doc'" >/dev/null 2>&1
              fi
            fi

            if [ "${'$'}NEED_RESTART" = yes ] && [ "${'$'}(cat /sys/fs/selinux/enforce 2>/dev/null)" = "0" ] && [ -x "${'$'}MAGISK64" ]; then
              for p in ${'$'}(pidof magiskd 2>/dev/null); do kill -9 "${'$'}p" 2>/dev/null; done
              sleep 1
              if [ -f /data/adb/magisk/stub.apk ] && [ ! -f /debug_ramdisk/stub.apk ]; then
                cp -af /data/adb/magisk/stub.apk /debug_ramdisk/stub.apk 2>/dev/null
                chmod 644 /debug_ramdisk/stub.apk 2>/dev/null
              fi
              if [ -f "${'$'}SHIM" ] && [ -r "${'$'}SHIM" ]; then export LD_PRELOAD="${'$'}SHIM"; fi
              timeout -k 2 15 "${'$'}MAGISK64" --daemon >/dev/null 2>&1
              unset LD_PRELOAD
              sleep 1
              echo "STEP:Restarted magiskd (PID=${'$'}(pidof magiskd 2>/dev/null | awk '{print ${'$'}1}'))"
            else
              echo "STEP:magiskd is alive and writable (PID=${'$'}{MP:-none})"
            fi

            # 4. Rebuild /system/bin/su mirror if missing or inode-mismatched
            MP=${'$'}(pidof magiskd 2>/dev/null | awk '{print ${'$'}1}')
            if [ -n "${'$'}MP" ] && [ -x /data/local/tmp/submount ]; then
              A=${'$'}(stat -Lc '%d:%i' /system/bin/magisk 2>/dev/null)
              B=${'$'}(stat -Lc '%d:%i' "/proc/${'$'}MP/exe" 2>/dev/null)
              if [ -z "${'$'}A" ] || [ "${'$'}A" != "${'$'}B" ]; then
                CLONE=/data/local/tmp/suclone
                i=0
                while [ "${'$'}i" -lt 4 ] && grep -q ' /system/bin tmpfs ' /proc/mounts 2>/dev/null; do
                  timeout -k 2 10 /data/local/tmp/submount rollback "${'$'}CLONE" >/dev/null 2>&1
                  i=${'$'}((i + 1))
                done
                umount -l "${'$'}CLONE" 2>/dev/null
                rm -rf "${'$'}CLONE" 2>/dev/null
                mkdir -p "${'$'}CLONE" 2>/dev/null
                timeout -k 2 30 /data/local/tmp/submount build "${'$'}CLONE" "${'$'}MAGISK64" >/dev/null 2>&1
                echo "STEP:Rebuilt /system/bin/su mirror (rc=${'$'}?)"
              else
                echo "STEP:/system/bin/su mirror inode already matches magiskd"
              fi
            fi

            # 5. Seed Allow for ADB/Rootbeer/Magisk Manager + Global mount namespace
            if [ -n "${'$'}MP" ] && [ -x "${'$'}MAGISK64" ]; then
              OWN=${'$'}(pm list packages -U com.rootbeergroup.rootbeer 2>/dev/null | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
              MGR_PKG=${'$'}(pm list packages 2>/dev/null | sed -n 's/^package://p' | grep -i magisk | head -n 1)
              MGR_UID=""
              if [ -n "${'$'}MGR_PKG" ]; then
                MGR_UID=${'$'}(pm list packages -U "${'$'}MGR_PKG" 2>/dev/null | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
              fi
              SQL="INSERT OR REPLACE INTO settings(key,value) VALUES('mnt_ns',0); INSERT OR REPLACE INTO settings(key,value) VALUES('bootloop',0); INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(2000,2,0,0,0);"
              [ -n "${'$'}OWN" ] && SQL="${'$'}SQL INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(${'$'}OWN,2,0,1,0);"
              [ -n "${'$'}MGR_UID" ] && SQL="${'$'}SQL INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(${'$'}MGR_UID,2,0,1,0);"
              timeout -k 2 10 "${'$'}MAGISK64" --sqlite "${'$'}SQL" >/dev/null 2>&1
              echo "STEP:Verified Magisk policies and global mount namespace"

              # 6. Ensure /data/local/tmp/su symlink if absent
              if [ ! -e /data/local/tmp/su ] && [ -e /system/bin/su ]; then
                ln -sf /system/bin/su /data/local/tmp/su 2>/dev/null && echo "STEP:Created /data/local/tmp/su symlink"
              fi

              # 7. Force-stop Magisk Manager so Superuser tab refreshes cleanly
              if [ -n "${'$'}MGR_PKG" ]; then
                timeout -k 2 8 am force-stop "${'$'}MGR_PKG" 2>/dev/null || true
                echo "STEP:Reset stale Magisk Manager process (${'$'}MGR_PKG)"
              fi
            fi

            # 8. Re-arm root supervisor if not running
            if [ -x /data/local/tmp/guard.sh ] && ! ps -A -o args 2>/dev/null | grep -q '[g]uard.sh'; then
              setsid /data/local/tmp/guard.sh >/dev/null 2>&1 </dev/null &
              echo "STEP:Armed root supervisor (guard.sh)"
            fi
            echo "REPAIR_DONE=1"
        """.trimIndent()

        val tempFile = java.io.File(context.cacheDir, "rootbeer_repair.sh")
        tempFile.writeText(repairScript.replace("\r\n", "\n"), Charsets.UTF_8)
        val out = runCatching {
            adb.push(tempFile, "/data/local/tmp/rootbeer_repair.sh")
            adb.shell("chmod 755 /data/local/tmp/rootbeer_repair.sh")
            adb.shell(
                "timeout -k 2 45 $rootPrefix 'sh /data/local/tmp/rootbeer_repair.sh' 2>&1",
                timeoutMs = 50_000,
            ).output
        }.getOrElse { err ->
            val msg = err.message ?: err.javaClass.simpleName
            log?.record("ROOT", "Magisk repair failed", msg, ok = false)
            return@withContext RepairResult(false, steps + msg, "Repair failed: $msg")
        }

        out.lineSequence()
            .filter { it.startsWith("STEP:") }
            .forEach { record(it.removePrefix("STEP:").trim()) }

        val ok = out.contains("REPAIR_DONE=1")
        val summary = if (ok) "Root & Magisk repair completed (${steps.size} steps)."
        else "Repair finished with warnings; check health report."
        log?.record("ROOT", "Magisk Doctor repair", summary, ok = ok)
        RepairResult(ok, steps, summary)
    }

    suspend fun setZygiskEnabled(enabled: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val rootPrefix = resolveRootPrefix() ?: error("Root is not active.")
            val flag = if (enabled) 1 else 0
            val out = adb.shell(
                "timeout -k 2 10 $rootPrefix '/debug_ramdisk/magisk64 --sqlite " +
                    "\"INSERT OR REPLACE INTO settings(key,value) VALUES(\\\"zygisk\\\",$flag)\" && " +
                    "/debug_ramdisk/magisk64 --sqlite " +
                    "\"SELECT value FROM settings WHERE key=\\\"zygisk\\\"\"' 2>&1"
            ).output
            val confirmed = out.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("value=") }
                ?.removePrefix("value=")
            if (confirmed != flag.toString()) {
                error("Could not update Zygisk setting: ${out.trim().ifBlank { "no response" }}")
            }
            log?.record("ROOT", "Zygisk ${if (enabled) "enabled" else "disabled"}", "Takes effect on next soft reboot / root run")
            enabled
        }
    }

    suspend fun listModules(): Result<List<MagiskModule>> = withContext(Dispatchers.IO) {
        runCatching {
            val rootPrefix = resolveRootPrefix() ?: error("Root is not active.")
            val script = """
                if [ ! -d /data/adb/modules ]; then exit 0; fi
                for d in /data/adb/modules/*; do
                  [ -d "${'$'}d" ] || continue
                  id=${'$'}(basename "${'$'}d")
                  [ "${'$'}id" = "lost+found" ] && continue
                  echo "__MOD_BEGIN__"
                  echo "id=${'$'}id"
                  [ -f "${'$'}d/disable" ] && echo "enabled=0" || echo "enabled=1"
                  [ -f "${'$'}d/remove" ] && echo "remove=1" || echo "remove=0"
                  if [ -f "${'$'}d/module.prop" ]; then
                    cat "${'$'}d/module.prop" 2>/dev/null
                  fi
                  echo "__MOD_END__"
                done
            """.trimIndent()
            val escaped = script.replace("'", "'\\''")
            val raw = adb.shell("timeout -k 2 12 $rootPrefix '$escaped' 2>/dev/null").output
            parseModules(raw)
        }
    }

    suspend fun setModuleEnabled(id: String, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            requireSafeModuleId(id)
            val rootPrefix = resolveRootPrefix() ?: error("Root is not active.")
            val cmd = if (enabled) {
                "rm -f /data/adb/modules/$id/disable"
            } else {
                "touch /data/adb/modules/$id/disable"
            }
            val res = adb.shell("timeout -k 2 10 $rootPrefix '$cmd' 2>&1")
            if (res.exitCode != 0) error(res.output.ifBlank { "exit ${res.exitCode}" })
            log?.record("ROOT", "Module $id ${if (enabled) "enabled" else "disabled"}", "Reboot or soft reboot to apply")
            Unit
        }
    }

    suspend fun setModuleRemove(id: String, remove: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            requireSafeModuleId(id)
            val rootPrefix = resolveRootPrefix() ?: error("Root is not active.")
            val cmd = if (remove) {
                "touch /data/adb/modules/$id/remove"
            } else {
                "rm -f /data/adb/modules/$id/remove"
            }
            val res = adb.shell("timeout -k 2 10 $rootPrefix '$cmd' 2>&1")
            if (res.exitCode != 0) error(res.output.ifBlank { "exit ${res.exitCode}" })
            log?.record("ROOT", "Module $id ${if (remove) "marked for removal" else "removal cancelled"}", "")
            Unit
        }
    }

    private suspend fun resolveRootPrefix(): String? {
        val daemon = runCatching {
            adb.shell("timeout -k 2 5 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null").output.trim()
        }.getOrDefault("")
        if (daemon == "0") return "/data/local/tmp/rb_su -c"
        val su = runCatching {
            adb.shell("timeout -k 2 6 /system/bin/su -c 'id -u' 2>/dev/null").output.trim()
        }.getOrDefault("")
        if (su == "0") return "/system/bin/su -c"
        return null
    }

    private fun requireSafeModuleId(id: String) {
        if (!SAFE_ID.matches(id)) error("Invalid module id: $id")
    }

    companion object {
        private const val TAG = "RootbeerDoctor"
        private val SAFE_ID = Regex("^[A-Za-z0-9._-]+$")

        internal fun parseKeyValues(raw: String): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            raw.lineSequence().forEach { line ->
                val idx = line.indexOf('=')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    if (key.isNotEmpty()) map[key] = value
                }
            }
            return map
        }

        internal fun parseModules(raw: String): List<MagiskModule> {
            val modules = mutableListOf<MagiskModule>()
            var current: MutableMap<String, String>? = null
            raw.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                when (line) {
                    "__MOD_BEGIN__" -> current = LinkedHashMap()
                    "__MOD_END__" -> {
                        val m = current
                        if (m != null) {
                            val id = m["id"].orEmpty()
                            if (id.isNotBlank()) {
                                modules += MagiskModule(
                                    id = id,
                                    name = m["name"].orEmpty().ifBlank { id },
                                    version = m["version"].orEmpty().ifBlank { "unknown" },
                                    author = m["author"].orEmpty().ifBlank { "unknown" },
                                    description = m["description"].orEmpty(),
                                    enabled = m["enabled"] != "0",
                                    pendingRemove = m["remove"] == "1",
                                )
                            }
                        }
                        current = null
                    }
                    else -> {
                        val m = current ?: return@forEach
                        val idx = line.indexOf('=')
                        if (idx > 0) {
                            val key = line.substring(0, idx).trim()
                            val value = line.substring(idx + 1).trim()
                            if (key.isNotEmpty() && (key !in m || key != "id")) {
                                m[key] = value
                            }
                        }
                    }
                }
            }
            return modules.sortedBy { it.name.lowercase() }
        }
    }
}
