#!/system/bin/sh
# One-shot root session for the Quest 3 CVE-2026-98260 LPE.
#
# What this does, in order:
#   1. writes its log through files the app pre-created as the shell user, so
#      logging never depends on the root child's capability set
#   2. starts and verifies the uid-0 fallback daemon FIRST, so root exists even
#      if every later Magisk step fails (or if adbd restarts during the run)
#   3. bootstraps /data/adb via CAP_SETUID when a clean device has none
#   4. runs the Singularity Magisk payload (runtime-only: /data + tmpfs)
#   5. builds an in-memory bind-mount mirror of /system/bin on a tmpfs and
#      binds the *exact magisk64 inode* in as `su`, so the daemon's is_client()
#      check accepts app UIDs
#   6. verifies su from init, zygote and real app namespaces
#
# It NEVER writes to /system, /system_ext, /vendor, /product, /odm or any
# block device. The only /system/bin change is a non-persistent bind mount that
# disappears on umount/reboot. The payload itself aborts if a system partition
# is not read-only.
set -u

# /data/local/tmp is 0771 shell:shell.  The app pre-creates the log files as
# the shell user with mode 0666 (see RootSession.launchAndWatch), so logging
# must never depend on the root child's capability set: on some devices the
# exploit lands uid 0 with CapEff=0 and no CAP_DAC_OVERRIDE, and `exec >LOG`
# would otherwise kill the whole session before it could report anything.
# Only fall back to the fixdir shim if the app-side preparation was skipped.
LOG=/data/local/tmp/session.log
if [ ! -w "$LOG" ]; then
  /data/local/tmp/fixdir /data/local/tmp 0777 >/dev/null 2>&1 || true
  [ -w "$LOG" ] || LOG=/debug_ramdisk/rootbeer_session.log
fi
exec >"$LOG" 2>&1
echo "===== session $(date) ====="
id
grep -E -e '^Uid' -e '^Cap' /proc/self/status
echo "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"

# The exploit's normal plant clears the rb_node colour bits, so bit 0
# (CAP_CHOWN) and bit 1 (CAP_DAC_OVERRIDE) are absent from the exec'd shell.
# CAP_SETUID/CAP_SETGID (bits 6/7) remain. This is not a failure: Magisk is
# bootstrapped through the /data owner instead (see below).
CAPS=$(grep '^CapEff:' /proc/self/status 2>/dev/null | awk '{print $2}')
echo "capeff=$CAPS"
if [ -n "$CAPS" ] && [ $((0x$CAPS & 0x2)) -eq 0 ]; then
  echo "CAPS_LIMITED: CapEff=$CAPS has no CAP_DAC_OVERRIDE (expected);" \
       "using CAP_SETUID for /data"
fi

echo "===== partition safety precheck ====="
for p in /system /system_ext /vendor /product /odm; do
  line=$(awk -v m="$p" '$2 == m {print; exit}' /proc/mounts 2>/dev/null)
  [ -n "$line" ] && echo "$line"
done

# --- uid-0 daemon: always start it first -------------------------------------
# This is the guaranteed backend. It is started before the Magisk payload,
# before any /system/bin mount, and before any privileged command that can
# destabilise adbd. The socket is abstract, so a uid-0 child without
# CAP_DAC_OVERRIDE does not need a writable directory or CAP_CHOWN.
DAEMON=/data/local/tmp/rb_daemon
RBSU=/data/local/tmp/rb_su
DLOG=/data/local/tmp/rootbeer_daemon.log
FALLBACK=none
SOCK="@rootbeer_daemon"
DAEMON_STARTED=no
DAEMON_ROOT=no

echo "daemon_sock=$SOCK"
if [ -x "$DAEMON" ] && [ -x "$RBSU" ]; then
  : > "$DLOG" 2>/dev/null
  chmod 666 "$DLOG" 2>/dev/null
  # rb_daemon double-forks and calls setsid() itself, so no outer setsid is
  # needed. Clear LD_PRELOAD so the su-prompt shim is not loaded into it.
  RB_SOCK="$SOCK" LD_PRELOAD= "$DAEMON" >>"$DLOG" 2>&1 < /dev/null &
  DAEMON_STARTED=yes
  unset RB_SOCK
  i=0
  while [ "$i" -lt 30 ]; do
    if "$RBSU" -c 'id -u' 2>/dev/null | grep -qx 0; then
      DAEMON_ROOT=yes
      break
    fi
    sleep 0.2 2>/dev/null || sleep 1
    i=$((i + 1))
  done
else
  echo "WARNING: fallback daemon binaries are missing or not executable"
  ls -l "$DAEMON" "$RBSU" 2>&1
fi
echo "daemon_start=$DAEMON_STARTED"
echo "daemon_probe=$DAEMON_ROOT"
if [ "$DAEMON_ROOT" != yes ]; then
  echo "----- rootbeer_daemon.log (early) -----"
  cat "$DLOG" 2>/dev/null
  echo "----- daemon paths -----"
  ls -l "$DAEMON" "$RBSU" 2>&1
  ls -l /data/local/tmp/rootbeer_daemon.sock /data/local/tmp/rb/rootbeer_daemon.sock \
    /dev/rootbeer_daemon.sock 2>&1
  echo "----- daemon pids -----"
  pidof rb_daemon 2>&1
fi

# A zygote restart (the soft-reboot setting) can take magiskd with it, and an
# adbd crash has been observed to SIGKILL untracked uid-0 children. Keep a
# tiny detached guard that re-arms the daemon for a few minutes, so root is
# still there when the app comes back after the UI reload.
if [ "$DAEMON_ROOT" = yes ]; then
  GUARD=/data/local/tmp/rootbeer_daemon_guard.sh
  cat > "$GUARD" <<'RB_GUARD'
#!/system/bin/sh
# Rootbeer V1.11 daemon guard: restore the uid-0 backend after a soft reboot.
sleep 15
i=0
while [ "$i" -lt 90 ]; do
  if ! /data/local/tmp/rb_su -c 'id -u' 2>/dev/null | grep -qx 0; then
    RB_SOCK="@rootbeer_daemon" LD_PRELOAD= /data/local/tmp/rb_daemon \
      >>/data/local/tmp/rootbeer_daemon.log 2>&1 < /dev/null
    sleep 1
  fi
  sleep 4
  i=$((i + 1))
done
RB_GUARD
  chmod 755 "$GUARD" 2>/dev/null
  setsid "$GUARD" >/dev/null 2>&1 < /dev/null &
  echo "daemon_guard=started"
fi

# Magisk needs SELinux permissive: it writes /data/adb/magisk, starts
# magiskd, and creates its /debug_ramdisk mount. On a headset where the
# exploit could not clear enforce, every one of those steps is denied, so do
# not waste the session (or risk a zygote/adbd crash) on it.
ENF=$(cat /sys/fs/selinux/enforce 2>/dev/null)
MAGISK_ATTEMPT=yes
if [ "$ENF" != "0" ]; then
  echo "SELinux enforce=$ENF: skipping the Magisk bootstrap (requires permissive)"
  MAGISK_ATTEMPT=no
fi
echo "magisk_attempt=$MAGISK_ATTEMPT"

PAYLOAD_RC=skip
if [ "$MAGISK_ATTEMPT" = yes ]; then
  # A previous crash can leave Magisk's /debug_ramdisk tmpfs populated while
  # magiskd is dead. The payload refuses to mount over live content, so tear
  # the stale tmpfs down first. This is non-persistent; the real directory is
  # revealed again after the unmount.
  if ! pidof magiskd >/dev/null 2>&1; then
    if grep -q ' /debug_ramdisk ' /proc/mounts 2>/dev/null; then
      echo "cleaning stale /debug_ramdisk tmpfs (magiskd is not running)"
      umount -l /debug_ramdisk 2>/dev/null
    fi
    rm -rf /debug_ramdisk/.magisk 2>/dev/null
    rm -f /debug_ramdisk/magisk /debug_ramdisk/magisk32 /debug_ramdisk/magisk64 \
      /debug_ramdisk/magiskpolicy /debug_ramdisk/resetprop /debug_ramdisk/su \
      /debug_ramdisk/supolicy 2>/dev/null
  fi

  # /data/adb is created by a Magisk install. A clean headset has no such
  # directory, /data is 0771 system:system, and the root shell has CAP_SETUID
  # but not CAP_DAC_OVERRIDE. Create the parent as the /data owner (uid 1000)
  # with mode 0773 so the uid-0 payload can traverse it and create children;
  # Magisk's own chmod 0700 is best-effort (`log_ok()`) and may be skipped.
  if [ ! -d /data/adb ]; then
    DATA_UID=$(stat -c %u /data 2>/dev/null)
    [ -n "$DATA_UID" ] || DATA_UID=1000
    echo "creating /data/adb via asuid $DATA_UID (CAP_SETUID)"
    if /data/local/tmp/asuid "$DATA_UID" /system/bin/mkdir -m 0773 /data/adb 2>&1; then
      echo "/data/adb created: $(stat -c '%a %u:%g' /data/adb 2>/dev/null)"
    else
      echo "WARNING: could not create /data/adb"
    fi
  fi

  echo "===== payload ====="
  # Load the su-prompt FIFO shim into magiskd (and its helpers). The shim only
  # touches paths containing "su_request_"; everything else passes through.
  SHIM=/data/local/tmp/librootbeer_su.so
  if [ -f "$SHIM" ] && [ -r "$SHIM" ]; then
    export LD_PRELOAD="$SHIM"
    echo "su-prompt shim: $SHIM"
  else
    echo "WARNING: su-prompt shim missing; new su requests may be silently denied"
  fi
  export IONSTACK_APK=/data/local/tmp/singularity-Magisk.apk
  export SL_RESTART_ZYGOTE=0
  # Keep the payload's own stage result so a failure is diagnosable on devices
  # where Magisk cannot bootstrap.
  export IONSTACK_PAYLOAD_RESULT=/data/local/tmp/rootbeer_payload_result
  : > "$IONSTACK_PAYLOAD_RESULT" 2>/dev/null
  chmod 666 "$IONSTACK_PAYLOAD_RESULT" 2>/dev/null
  sh /data/local/tmp/singularity_magisk.sh
  PAYLOAD_RC=$?
  echo "payload_rc=$PAYLOAD_RC"
  unset LD_PRELOAD

  echo "===== state ====="
  echo "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"
  echo "magiskd=$(pidof magiskd)"
  ls -ld /debug_ramdisk /debug_ramdisk/.magisk /debug_ramdisk/magisk64 2>&1
  # pidof returns every zygote thread/process; nsenter needs exactly one PID.
  ZY=$(pidof zygote64 2>/dev/null | awk '{print $1}')
  echo "zygote64=$ZY"

  # Build the mirror in a writable directory. /dev is root-owned 0755 and the
  # root child has no CAP_DAC_OVERRIDE, so mkdir /dev/suclone fails with
  # "No such file or directory". /data/local/tmp is widened to 0777 by the app.
  CLONE=/data/local/tmp/suclone
  # The payload extracts magisk64 to /debug_ramdisk, but if a stale tmpfs had
  # to be cleaned above the binary is still in /data/adb/magisk.
  MAGISK64=/debug_ramdisk/magisk64
  [ -x "$MAGISK64" ] || MAGISK64=/data/adb/magisk/magisk64
  echo "===== inject /system/bin mirror (in-memory only) ====="
  # `su --version` exits 0 even when magiskd is dead, so it cannot be used to
  # decide that a mirror is healthy. A mirror is only healthy when magiskd is
  # alive AND /system/bin/magisk is the exact same inode as the running
  # magiskd executable: Magisk's is_client() check rejects a non-root caller
  # (the app) when a previous tmpfs left an older magisk64 behind. Root su
  # would keep working, which makes the old check a false positive.
  MAGISK_PID=$(pidof magiskd 2>/dev/null | awk '{print $1}')
  MIRROR_ACTIVE=no
  if [ -n "$MAGISK_PID" ] && [ -e /system/bin/su ] && [ -e /system/bin/magisk ]; then
    MIRROR_ID=$(stat -Lc '%d:%i' /system/bin/magisk 2>/dev/null)
    DAEMON_ID=$(stat -Lc '%d:%i' "/proc/$MAGISK_PID/exe" 2>/dev/null)
    if [ -n "$MIRROR_ID" ] && [ "$MIRROR_ID" = "$DAEMON_ID" ]; then
      if timeout 8 /system/bin/su -c 'id -u' 2>/dev/null | grep -qx 0; then
        MIRROR_ACTIVE=yes
      fi
    else
      echo "stale mirror: /system/bin/magisk=$MIRROR_ID magiskd=$DAEMON_ID"
    fi
  fi
  if [ "$MIRROR_ACTIVE" = yes ]; then
    echo "mirror already active; skipping rebuild"
    submount_rc=0
  else
    # Tear down a previous mirror first. A plain umount of the clone leaves
    # the nested `su` bind mount behind, which makes the builder abort with
    # EEXIST and leaves /system/bin unusable. `rollback` detaches the mirror
    # from /system/bin and restores the real system directory. Repeated runs
    # can stack tmpfs layers, so detach until the real directory is exposed.
    # This only runs when magiskd is not answering, so a working mount is
    # never lost.
    i=0
    while [ "$i" -lt 4 ] && grep -q ' /system/bin tmpfs ' /proc/mounts 2>/dev/null; do
      /data/local/tmp/submount rollback "$CLONE" >/dev/null 2>&1
      i=$((i + 1))
    done
    umount -l "$CLONE" 2>/dev/null
    rm -rf "$CLONE" 2>/dev/null
    mkdir -p "$CLONE" 2>/dev/null
    echo "magisk64=$MAGISK64"
    /data/local/tmp/submount build "$CLONE" "$MAGISK64"
    submount_rc=$?
  fi
  echo "submount_rc=$submount_rc"
  ls -l /system/bin/su 2>&1
  # Exercise the exact path the app uses: drop to the app's uid and ask su for
  # root. Root-only `su -c id` passes even with a stale magisk64 inode, so this
  # is the check that catches a broken mirror before the UI reports success.
  APPUID=$(pm list packages -U com.rootbeergroup.rootbeer 2>/dev/null |
    sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
  if [ -n "$APPUID" ]; then
    echo -n "app_uid_su="
    timeout 10 /data/local/tmp/asuid "$APPUID" /system/bin/su -c 'id -u' 2>&1
    echo "app_uid_su_rc=$?"
  fi
  timeout 15 /system/bin/su -c 'id' 2>&1
  echo "init_su_rc=$?"

  echo "===== verify (zygote ns) ====="
  if [ -n "$ZY" ]; then
    /data/adb/magisk/busybox nsenter -t "$ZY" -m -- sh -c '
      echo "ns=$(readlink /proc/self/ns/mnt)"
      ls -l /system/bin/su 2>&1
      timeout 15 /system/bin/su -c id 2>&1
      echo "zygote_su_rc=$?"
    ' 2>&1
  fi

  echo "===== verify mirror visibility (no su prompt) ====="
  # Universal: use the Rootbeer app itself, which is always installed and
  # running while this session executes. We only check that /system/bin/su is
  # visible in its mount namespace; invoking su here would open a prompt.
  APP_PKG=com.rootbeergroup.rootbeer
  app_pid=$(pidof "$APP_PKG" 2>/dev/null | awk '{print $1}')
  app_uid=$(pm list packages -U "$APP_PKG" 2>/dev/null | tr ' ' '\n' |
    sed -n 's/^uid://p' | head -n 1)
  echo "app: pkg=$APP_PKG pid=${app_pid:-none} uid=${app_uid:-none}"
  if [ -n "$app_pid" ] && [ -n "$app_uid" ]; then
    /data/adb/magisk/busybox nsenter -t "$app_pid" -m -- /data/local/tmp/asuid "$app_uid" sh -c '
      id
      ls -l /system/bin/su 2>&1
    ' 2>&1
  fi

  echo "===== magisk db ====="
  /debug_ramdisk/magisk64 --sqlite 'SELECT uid,policy,until,logging,notification FROM policies ORDER BY uid' 2>&1
  /debug_ramdisk/magisk64 --sqlite 'SELECT * FROM settings' 2>&1

  echo "===== final mounts under /system/bin ====="
  grep ' /system/bin ' /proc/self/mountinfo 2>&1
fi

# --- final backend -----------------------------------------------------------
# Magisk's su is preferred when it actually answers. Otherwise the uid-0
# daemon that was started at the top is the backend. The daemon stays running
# as a hot spare even when Magisk wins, so root survives a later magiskd death
# or zygote restart.
if [ -x /system/bin/su ] && timeout 10 /system/bin/su -c 'id -u' 2>/dev/null | grep -qx 0; then
  FALLBACK=magisk
elif [ "$DAEMON_ROOT" = yes ]; then
  echo "Magisk su is not usable; using the uid-0 fallback daemon"
  FALLBACK=daemon
elif [ "$DAEMON_STARTED" = yes ]; then
  echo "WARNING: fallback daemon did not answer"
  echo "----- rootbeer_daemon.log -----"
  cat "$DLOG" 2>/dev/null
  echo "----- daemon paths -----"
  ls -l "$DAEMON" "$RBSU" 2>&1
  echo "----- daemon pids -----"
  pidof rb_daemon 2>&1
fi
echo "root_backend=$FALLBACK"
[ "$DAEMON_STARTED" = yes ] && echo "daemon_spare=started"

# --- Magisk Superuser list ---------------------------------------------------
# The su prompt activity cannot render on this VR headset: it opens as a 1x1
# panel and the request FIFO blocks, so an unlisted app's su call deadlocks.
# Seed the Magisk policy table with every user app as Deny instead. Magisk's
# Superuser screen is a normal 2D panel, so the user can grant root there.
# Existing rows (allowed apps, the manager, Rootbeer itself) are preserved.
if [ "$FALLBACK" = magisk ]; then
  POLICY_SQL=/data/local/tmp/rootbeer_policy.sql
  : > "$POLICY_SQL"
  OWN_UID=$(pm list packages -U com.rootbeergroup.rootbeer 2>/dev/null |
    sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
  MGR_PKG=$(pm list packages 2>/dev/null | sed -n 's/^package://p' |
    grep -i magisk | head -n 1)
  MGR_UID=
  if [ -n "$MGR_PKG" ]; then
    MGR_UID=$(pm list packages -U "$MGR_PKG" 2>/dev/null |
      sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
  fi
  # The manager and Rootbeer need root themselves; keep them allowed.
  for u in "$MGR_UID" "$OWN_UID"; do
    [ -n "$u" ] &&
      echo "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES($u,2,0,1,0);" >> "$POLICY_SQL"
  done
  SKIP=" 0 1000 2000 $OWN_UID $MGR_UID "
  pm list packages -3 -U 2>/dev/null | while read -r pkg uidf; do
    u=${uidf#uid:}
    case "$u" in ''|*[!0-9]*) continue ;; esac
    case "$SKIP" in *" $u "*) continue ;; esac
    echo "INSERT OR IGNORE INTO policies(uid,policy,until,logging,notification) VALUES($u,1,0,1,0);" >> "$POLICY_SQL"
  done
  if [ -s "$POLICY_SQL" ]; then
    /debug_ramdisk/magisk64 --sqlite "$(cat "$POLICY_SQL")" 2>&1
    echo "magisk_policies=$(/debug_ramdisk/magisk64 --sqlite 'SELECT count(*) FROM policies' 2>/dev/null)"
  fi
fi

# --- LED permissions ---------------------------------------------------------
# /sys/class/leds/{red,green,blue}/brightness is owned by system:system with
# mode 0640. The exploit lands uid 0 with CAP_SETUID/CAP_SETGID but *not*
# CAP_DAC_OVERRIDE (the plant clears those capability bits), so root scripts
# such as the Rainbow LED module or an LED app's own helper cannot write the
# attributes and the LEDs stay frozen. Drop to uid 1000, which owns the files,
# and relax the mode. The vendor light HAL keeps its own open fds and is not
# affected; mode is restored to 0640 by the kernel on the next boot.
if [ "$FALLBACK" = magisk ]; then
  for led in red green blue; do
    /system/bin/su 1000 -c "chmod 666 /sys/class/leds/$led/brightness" 2>/dev/null
  done
  echo "led_perm=$(ls -l /sys/class/leds/red/brightness 2>/dev/null | awk '{print $1}')"
fi

RESULT=/data/local/tmp/rootbeer_result
mgr=$(pm list packages 2>/dev/null | sed -n 's/^package://p' | grep -i magisk | head -n 1)
[ -n "$mgr" ] || mgr=missing
{
  echo "ROOTBEER_RESULT=1"
  echo "payload_rc=$PAYLOAD_RC"
  echo "magiskd=$(pidof magiskd 2>/dev/null | awk '{print $1}')"
  echo "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"
  echo "su_path=$(test -e /system/bin/su && echo present || echo missing)"
  echo "root_backend=$FALLBACK"
  echo "daemon_sock=${SOCK:-none}"
  echo "daemon_start=$DAEMON_STARTED"
  echo "daemon_probe=$DAEMON_ROOT"
  echo "magisk_attempt=$MAGISK_ATTEMPT"
  echo "manager=$mgr"
} > "$RESULT" 2>/dev/null
chmod 666 "$RESULT" 2>/dev/null
echo "result written: $RESULT"

# The exploit clears selinux_state.initialized for ~1-2s while it writes the
# enforcing flag. The app waits for a settled boot before starting, but if the
# framework still died during that window, init may have given up restarting
# zygote while the flag was cleared. The flag is restored now, so recover the
# UI instead of leaving the headset on a black screen. Do this only at the very
# end: restarting zygote invalidates the PID used for the mirror checks above.
if ! pidof system_server >/dev/null 2>&1; then
  echo "system_server absent after root; restarting zygote to restore the UI"
  setprop ctl.restart zygote 2>&1
  echo "zygote restart requested"
fi

echo SESSION_DONE
chmod 666 "$LOG" 2>/dev/null || true
