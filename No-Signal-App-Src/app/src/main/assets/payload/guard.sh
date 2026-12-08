#!/system/bin/sh
# Rootbeer root supervisor.
#
# A runtime root session can lose its backends without a reboot:
#   - magiskd can die (zygote restart, Magisk upgrade, OOM);
#   - a restarted magiskd lives at a new inode, so the in-memory
#     /system/bin/su mirror keeps pointing at the old magisk64 and every
#     app-UID su call fails is_client();
#   - a newly installed app has no policy row, so its su request opens the
#     unrenderable VR prompt and blocks for 70 s.
#
# This guard is started by session.sh after a successful root. It runs for
# 12 hours by default and repairs those three conditions. It is deliberately
# conservative: it never touches system partitions, never restarts zygote and
# only rebuilds the /system/bin mirror when magiskd is alive and the mirror is
# demonstrably stale.
#
# Usage: guard.sh [duration_seconds] [interval_seconds]

set -u

DUR=${1:-43200}
IVL=${2:-45}
LOG=/data/local/tmp/rootbeer_guard.log
LOCK=/data/local/tmp/rootbeer_guard.pid
RBSU=/data/local/tmp/rb_su
RBD=/data/local/tmp/rb_daemon
SUBM=/data/local/tmp/submount
CLONE=/data/local/tmp/suclone
MAGISK64=/debug_ramdisk/magisk64
ADB64=/data/adb/magisk/magisk64
SHIM=/data/local/tmp/librootbeer_su.so
BOOTSTRAP_GRACE=30
MAX_MAGISK_RESTARTS=5

log() { echo "[$(date '+%m-%d %H:%M:%S')] $*" >>"$LOG" 2>/dev/null; }

# --- single instance ---------------------------------------------------------
# A stale lock from a previous boot can name a PID that now belongs to another
# process, so only trust the PID while the lock is fresh (updated every tick).
if [ -f "$LOCK" ]; then
  old=$(cat "$LOCK" 2>/dev/null)
  age=$(( $(date +%s) - $(stat -c %Y "$LOCK" 2>/dev/null || echo 0) ))
  case "$old" in
    ''|*[!0-9]*) : ;;
    *)
      # A PID from a previous boot can be reused. Only defer when the live
      # process is actually this guard.
      if [ "$age" -lt 300 ] && kill -0 "$old" 2>/dev/null; then
        if tr '\0' ' ' <"/proc/$old/cmdline" 2>/dev/null | grep -q 'guard.sh'; then
          exit 0
        fi
      fi
      ;;
  esac
fi
echo $$ >"$LOCK" 2>/dev/null
chmod 666 "$LOCK" 2>/dev/null

# Keep the log bounded so a long session cannot fill /data.
sz=$(wc -c <"$LOG" 2>/dev/null || echo 0)
if [ "${sz:-0}" -gt 262144 ]; then
  tail -c 131072 "$LOG" >"$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
fi
touch "$LOG" 2>/dev/null
chmod 666 "$LOG" 2>/dev/null

magisk64_bin() {
  if [ -x "$MAGISK64" ]; then
    echo "$MAGISK64"
  elif [ -x "$ADB64" ]; then
    echo "$ADB64"
  fi
}

magiskd_pid() { pidof magiskd 2>/dev/null | awk '{print $1}'; }

daemon_ok() { timeout -k 2 3 "$RBSU" -c 'id -u' 2>/dev/null | grep -qx 0; }

# BEGIN tmp-su rule
# Native root tools (Quest Tools and several patchers) hard-code this path.
# Nothing here executes the file: /data/local/tmp is world-writable, so a
# planted binary must never be run by the guard. Only a byte-identical copy of
# Magisk's su is replaced (a copy fails Magisk's is_client() for app UIDs);
# anything else is left alone.
TMP_SU=/data/local/tmp/su
SU_BIN=/system/bin/su
tmp_su_is_link() { [ -L "$TMP_SU" ] && [ "$(readlink "$TMP_SU")" = "$SU_BIN" ]; }
tmp_su_is_copy() { [ -f "$TMP_SU" ] && [ ! -L "$TMP_SU" ] && cmp -s "$TMP_SU" "$SU_BIN"; }
tmp_su_link_atomic() {
  rm -f "$TMP_SU.rootbeer-new" 2>/dev/null
  ln -s "$SU_BIN" "$TMP_SU.rootbeer-new" 2>/dev/null || return 1
  mv -f "$TMP_SU.rootbeer-new" "$TMP_SU" 2>/dev/null || {
    rm -f "$TMP_SU.rootbeer-new" 2>/dev/null
    return 1
  }
}
ensure_tmp_su() {
  if [ -L "$TMP_SU" ]; then
    if tmp_su_is_link; then
      echo "tmp_su=kept"
    else
      echo "tmp_su=kept (foreign symlink $(readlink "$TMP_SU" 2>/dev/null))"
    fi
    return 0
  fi
  if [ -e "$TMP_SU" ]; then
    if tmp_su_is_copy; then
      if mv -f "$TMP_SU" "$TMP_SU.rootbeer-bak" 2>/dev/null && tmp_su_link_atomic; then
        echo "tmp_su=replaced (copy of Magisk su, backup kept)"
        return 0
      fi
      if [ -e "$TMP_SU.rootbeer-bak" ] && [ ! -e "$TMP_SU" ] &&
        mv -f "$TMP_SU.rootbeer-bak" "$TMP_SU" 2>/dev/null; then
        echo "tmp_su=restored (replace failed)"
      else
        echo "tmp_su=replace_failed"
      fi
      return 1
    fi
    echo "tmp_su=kept (foreign file)"
    return 0
  fi
  if tmp_su_link_atomic; then
    echo "tmp_su=created"
  else
    echo "tmp_su=create_failed"
    return 1
  fi
}
# END tmp-su rule

# Magisk's log/DB path can end up mode 0000 after a crash. The daemon runs as
# uid 0 without CAP_DAC_OVERRIDE, so owning the file is not enough; restore the
# owner bits before asking it to read or write.
repair_db_perms() {
  for f in /data/adb/magisk.db /data/adb/magisk.db-journal \
           /data/adb/magisk.db-wal /data/adb/magisk.db-shm; do
    [ -e "$f" ] && chmod 600 "$f" 2>/dev/null
  done
}

start_daemon() {
  [ -x "$RBD" ] || return 1
  LD_PRELOAD= timeout -k 2 10 setsid "$RBD" >>/data/local/tmp/rootbeer_daemon.log 2>&1 </dev/null
  i=0
  while [ "$i" -lt 8 ]; do
    daemon_ok && return 0
    sleep 0.25 2>/dev/null || sleep 1
    i=$((i + 1))
  done
  return 1
}

start_magiskd() {
  [ -n "$(magiskd_pid)" ] && return 0
  [ "$(cat /sys/fs/selinux/enforce 2>/dev/null)" = 0 ] || return 1
  bin=$(magisk64_bin)
  [ -n "$bin" ] || return 1
  repair_db_perms
  if [ -f /data/adb/magisk/stub.apk ] && [ ! -f /debug_ramdisk/stub.apk ]; then
    cp -af /data/adb/magisk/stub.apk /debug_ramdisk/stub.apk 2>/dev/null
    chmod 644 /debug_ramdisk/stub.apk 2>/dev/null
  fi
  if [ -f "$SHIM" ] && [ -r "$SHIM" ]; then
    export LD_PRELOAD="$SHIM"
  fi
  timeout -k 2 20 "$bin" --daemon >>"$LOG" 2>&1
  unset LD_PRELOAD
  i=0
  while [ "$i" -lt 30 ]; do
    [ -n "$(magiskd_pid)" ] && return 0
    sleep 0.2 2>/dev/null || sleep 1
    i=$((i + 1))
  done
  # A clean exit with no daemon is still a failed restart; retry next tick.
  return 1
}

# A live PID is not a working daemon. A magiskd that is deadlocked in its
# prompt/FIFO path still owns the PID and keeps the mirror check failing, so a
# bounded SQLite write round-trip is used to tell "running" from "responsive"
# and to catch a read-only 0000 magisk.db handle.
magisk_healthy() {
  bin=$(magisk64_bin)
  [ -n "$bin" ] || return 1
  repair_db_perms
  timeout -k 2 8 "$bin" --sqlite \
    "INSERT OR REPLACE INTO settings(key,value) VALUES('rootbeer_health','1')" \
    >/dev/null 2>&1 || return 1
  timeout -k 2 8 "$bin" --sqlite \
    "DELETE FROM settings WHERE key='rootbeer_health'" >/dev/null 2>&1
}

# A mirror is only usable when magiskd is alive, /system/bin/magisk is the
# exact running inode (Magisk's is_client check), and root su answers.
mirror_ok() {
  mp=$(magiskd_pid)
  [ -n "$mp" ] || return 1
  [ -e /system/bin/magisk ] && [ -e /system/bin/su ] || return 1
  a=$(stat -Lc '%d:%i' /system/bin/magisk 2>/dev/null)
  b=$(stat -Lc '%d:%i' "/proc/$mp/exe" 2>/dev/null)
  [ -n "$a" ] && [ "$a" = "$b" ] || return 1
  timeout -k 2 6 /system/bin/su -c 'id -u' 2>/dev/null | grep -qx 0
}

# mirror_ok proves root su answers; the patcher calls su as its app UID. Probe
# the same kind of caller before publishing a compatibility link to it.
app_su_ok() {
  own=$(timeout -k 2 20 pm list packages -U com.rootbeergroup.rootbeer 2>/dev/null |
    sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
  [ -n "$own" ] || return 1
  timeout -k 2 8 /data/local/tmp/asuid "$own" /system/bin/su -c 'id -u' \
    2>/dev/null | grep -qx 0
}

rebuild_mirror() {
  [ -x "$SUBM" ] || return 1
  [ -n "$(magiskd_pid)" ] || return 1
  bin=$(magisk64_bin)
  [ -n "$bin" ] || return 1
  i=0
  while [ "$i" -lt 4 ] && grep -q ' /system/bin tmpfs ' /proc/mounts 2>/dev/null; do
    timeout -k 2 10 "$SUBM" rollback "$CLONE" >/dev/null 2>&1
    i=$((i + 1))
  done
  umount -l "$CLONE" 2>/dev/null
  rm -rf "$CLONE" 2>/dev/null
  mkdir -p "$CLONE" 2>/dev/null || return 1
  timeout -k 2 30 "$SUBM" build "$CLONE" "$bin" >>"$LOG" 2>&1
}

# Keep every installed third-party app at Deny so a new install cannot hang
# magiskd on the VR prompt that never renders. Existing Allow rows survive.
seed_policies() {
  bin=$(magisk64_bin)
  [ -n "$bin" ] && [ -n "$(magiskd_pid)" ] || return 0
  repair_db_perms
  SQL=/data/local/tmp/rootbeer_guard_policy.sql
  : >"$SQL" 2>/dev/null || return 0
  own=$(timeout -k 2 20 pm list packages -U com.rootbeergroup.rootbeer 2>/dev/null |
    sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
  mgrpkg=$(timeout -k 2 20 pm list packages 2>/dev/null | sed -n 's/^package://p' | grep -i magisk | head -n 1)
  mgruid=
  if [ -n "$mgrpkg" ]; then
    mgruid=$(timeout -k 2 20 pm list packages -U "$mgrpkg" 2>/dev/null |
      sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
  fi
  for u in "$mgruid" "$own"; do
    [ -n "$u" ] &&
      echo "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES($u,2,0,1,0);" >>"$SQL"
  done
  skip=" 0 1000 2000 ${own:-} ${mgruid:-} "
  timeout -k 2 30 pm list packages -3 -U 2>/dev/null | while read -r pkg uidf; do
    u=${uidf#uid:}
    case "$u" in ''|*[!0-9]*) continue ;; esac
    case "$skip" in *" $u "*) continue ;; esac
    echo "INSERT OR IGNORE INTO policies(uid,policy,until,logging,notification) VALUES($u,1,0,1,0);" >>"$SQL"
  done
  if [ -s "$SQL" ]; then
    timeout -k 2 15 "$bin" --sqlite "$(cat "$SQL")" >/dev/null 2>&1 || return 1
  fi
  return 0
}

log "guard start pid=$$ duration=${DUR}s interval=${IVL}s"
START=$(date +%s)
END=$((START + DUR))
tick=0
mirror_last_try=0
magisk_fail=0
daemon_fail=0
magisk_next_try=0
magisk_restarts=0
magisk_disabled=0

# Pre-1.27 sessions wrote an inline /data/local/tmp/rootbeer_daemon_guard.sh.
# An in-place app upgrade leaves that process running; two supervisors would
# restart the daemon independently. Retire it once the new guard owns the lock.
for p in $(ps -A -o pid,args 2>/dev/null | awk '/rootbeer_daemon_guard\.sh/ && !/awk/ {print $1}'); do
  # The old guard is a shell waiting on sleep; mksh can defer SIGTERM until
  # that child exits, so SIGKILL is the reliable upgrade path.
  [ "$p" != "$$" ] && kill -9 "$p" 2>/dev/null
done
rm -f /data/local/tmp/rootbeer_daemon_guard.sh 2>/dev/null

# Seed the Allow rows first: app_su_ok asks su as Rootbeer's own UID, and an
# armed-without-session guard has no row yet. Otherwise this probe waits on the
# VR prompt that never renders.
seed_policies
if mirror_ok && app_su_ok; then
  ensure_tmp_su
else
  log "tmp su skipped (Magisk mirror not app-UID verified)"
fi

while [ "$(date +%s)" -lt "$END" ]; do
  tick=$((tick + 1))
  echo $$ >"$LOCK" 2>/dev/null

  # The daemon is the last-resort backend and is cheap to probe.
  if ! daemon_ok; then
    daemon_fail=$((daemon_fail + 1))
    # A daemon left by a shell-uid process answers locally but cannot return
    # uid 0; a uid-0 daemon that stopped answering is wedged. Replace the
    # first immediately and the second after three consecutive failures
    # (~135 s), instead of retrying a dead socket until reboot.
    for p in $(pidof rb_daemon 2>/dev/null); do
      u=$(awk '/^Uid:/{print $2}' "/proc/$p/status" 2>/dev/null)
      if [ -n "$u" ] && { [ "$u" != 0 ] || [ "$daemon_fail" -ge 3 ]; }; then
        kill -9 "$p" 2>/dev/null
      fi
    done
    if [ "$daemon_fail" -ge 3 ]; then
      log "daemon unresponsive; replacing it"
      daemon_fail=0
    fi
    if start_daemon; then
      log "daemon restarted"
    else
      log "daemon unavailable; retrying next tick"
    fi
  else
    daemon_fail=0
  fi

  # Do not fight the Magisk payload during its own bootstrap.
  if [ $(( $(date +%s) - START )) -gt "$BOOTSTRAP_GRACE" ]; then
    if [ -z "$(magiskd_pid)" ]; then
      now=$(date +%s)
      if [ "$magisk_disabled" != 1 ] && [ "$now" -ge "$magisk_next_try" ]; then
        magisk_fail=0
        magisk_restarts=$((magisk_restarts + 1))
        if [ "$magisk_restarts" -le "$MAX_MAGISK_RESTARTS" ] && start_magiskd; then
          log "magiskd restarted ($magisk_restarts/$MAX_MAGISK_RESTARTS)"
          mirror_last_try=0
        else
          magisk_next_try=$((now + 300))
          if [ "$magisk_restarts" -ge "$MAX_MAGISK_RESTARTS" ]; then
            magisk_disabled=1
            log "magiskd restart budget exhausted; using the uid-0 daemon"
          else
            log "magiskd restart failed; next attempt in 5 min"
          fi
        fi
      fi
    fi

    if [ $((tick % 5)) -eq 1 ] && [ -n "$(magiskd_pid)" ]; then
      if magisk_healthy; then
        magisk_fail=0
      else
        magisk_fail=$((magisk_fail + 1))
        log "magiskd health probe failed ($magisk_fail/2)"
        if [ "$magisk_fail" -ge 2 ] && [ "$magisk_disabled" != 1 ]; then
          for p in $(pidof magiskd 2>/dev/null); do kill -9 "$p" 2>/dev/null; done
          log "restarting a wedged magiskd"
          magisk_fail=0
          magisk_next_try=0
          magisk_restarts=$((magisk_restarts + 1))
          if [ "$magisk_restarts" -le "$MAX_MAGISK_RESTARTS" ] && start_magiskd; then
            :
          else
            magisk_next_try=$(( $(date +%s) + 300 ))
            log "wedged magiskd did not restart"
            if [ "$magisk_restarts" -ge "$MAX_MAGISK_RESTARTS" ]; then
              magisk_disabled=1
              log "magiskd restart budget exhausted; using the uid-0 daemon"
            fi
          fi
          mirror_last_try=0
        fi
      fi
    fi

    if [ $((tick % 5)) -eq 1 ] && [ -n "$(magiskd_pid)" ] && ! mirror_ok; then
      now=$(date +%s)
      # A failed rebuild can leave a half-mounted clone; do not thrash mounts
      # every tick. One attempt per ten minutes is enough to recover.
      if [ $((now - mirror_last_try)) -ge 600 ]; then
        mirror_last_try=$now
        if rebuild_mirror; then
          log "su mirror rebuilt"
          if mirror_ok && app_su_ok; then ensure_tmp_su; fi
        else
          log "su mirror rebuild failed"
        fi
      fi
    fi

    if [ $((tick % 16)) -eq 1 ] && [ -n "$(magiskd_pid)" ]; then
      if seed_policies; then
        log "policies reseeded"
        # A guard armed without a session, or a link deleted later, gets the
        # path back once its own Allow row exists and the mirror answers.
        if [ ! -e "$TMP_SU" ] && mirror_ok && app_su_ok; then ensure_tmp_su; fi
      else
        log "policy reseed failed"
      fi
    fi
  fi

  # End cleanly if a newer guard took the lock, or the daemon and Magisk are
  # both gone and cannot be restarted for several ticks.
  current=$(cat "$LOCK" 2>/dev/null)
  [ "$current" = "$$" ] || exit 0

  sleep "$IVL"
done

rm -f "$LOCK" 2>/dev/null
log "guard exit"
