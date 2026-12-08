#!/system/bin/sh
# desc: Singularity Magisk fork (v30.7) via tmpfs, no boot patch
# Payload: install + activate the Singularity Magisk fork (Magisk v30.7 with a
# Meta-Quest Zygisk fix) on an already-LPE'd, already-booted Quest, WITHOUT
# patching the boot image.

set -u

# The exploit's root child has no CAP_CHOWN. Magisk's su prompt creates a FIFO
# and lchown()s it to the manager UID; without CAP_CHOWN that fails and every
# new request is silently denied. This tiny LD_PRELOAD shim makes only
# "su_request_*" FIFOs world-readable/writable and passes every other call
# straight through, so prompts work without patching Magisk or the kernel.
SHIM=/data/local/tmp/librootbeer_su.so
if [ -f "$SHIM" ] && [ -r "$SHIM" ]; then
  export LD_PRELOAD="$SHIM"
else
  SHIM=""
fi

R=${IONSTACK_PAYLOAD_RESULT:-/dev/null}
# run.sh resolves and pushes the APK (preferring a signed local copy, else
# downloading the release ON THE HOST) and exports IONSTACK_APK. The download
# cannot happen here: this device has no curl. If IONSTACK_APK is missing the
# APK simply was not staged -- there is nothing this script can do to fetch it.
APK=${IONSTACK_APK:-/data/local/tmp/singularity-Magisk.apk}
DATABIN=/data/adb/magisk
SECURE_DIR=/data/adb
MAGISKTMP=/debug_ramdisk
INTLROOT="$MAGISKTMP/.magisk"
PKG=com.singularity.magisk
ARCH_DIR=lib/arm64-v8a

# Latest versionName/Code for SL Magisk
LATEST_VERSION_CODE=30700
LATEST_VERSION_NAME=1db2ceaf
WORK=/data/local/tmp/.sl_magisk_extract

# live_setup.sh stops zygote around the setup so Zygisk is present from the
# moment every app process is forked. On a headset that restarts the whole VR
# shell for ~30s, so it is opt-in here rather than the default.
# DEVIATION: default 0. Set SL_RESTART_ZYGOTE=1 for the full live_setup.sh flow.
RESTART_ZYGOTE=${SL_RESTART_ZYGOTE:-0}

log()  { echo "[sl-magisk] $*"; }
res()  { echo "$*" >> "$R"; }
die()  { res "sl_magisk=fail stage=$1 reason=$2"; log "FAIL ($1): $2"; exit 1; }

# magiskd forks asynchronously. A bare `pgrep` immediately after a boot stage
# races the daemon start and used to turn a healthy install into a failure.
wait_magiskd() {
  i=0
  while [ "$i" -lt 30 ]; do
    pgrep -x magiskd >/dev/null 2>&1 && return 0
    sleep 0.2 2>/dev/null || sleep 1
    i=$((i + 1))
  done
  return 1
}

# preserve_stub_apk() removes $MAGISKTMP/stub.apk on the first --post-fs-data.
# Whenever magiskd is restarted later, re-stage stub.apk from DATABIN so
# trusted_cert stays populated and Magisk Manager does not self-uninstall.
restage_stub_apk() {
  if [ -f "$DATABIN/stub.apk" ] && [ ! -f "$MAGISKTMP/stub.apk" ]; then
    cp -af "$DATABIN/stub.apk" "$MAGISKTMP/stub.apk" 2>/dev/null
    chmod 644 "$MAGISKTMP/stub.apk" 2>/dev/null
  fi
}

prepare_intlroot_worker() {
  { echo "KEEPVERITY=true"; echo "KEEPFORCEENCRYPT=true"; echo "RECOVERYMODE=false"; } > "$INTLROOT/config"
  chmod 0777 "$INTLROOT/worker" 2>/dev/null
  for p in system system_ext vendor product odm oem vendor_dlkm odm_dlkm system_dlkm \
           my_product my_stock my_heytap my_carrier my_region my_bigball my_manifest; do
    mkdir -p "$INTLROOT/worker/$p" 2>/dev/null && chmod 0777 "$INTLROOT/worker/$p" 2>/dev/null
  done
}

# --- 1. prerequisites --------------------------------------------------------
[ "$(id -u 2>/dev/null)" = 0 ] || die prereq not_root

# --- 1b. HARD SAFETY GUARD: never write to a system partition ----------------
# This payload is runtime-only. It writes to /data (magisk binaries, DB, logs)
# and to tmpfs mounts; it must never write to /system, /vendor, /product,
# /system_ext, /odm or their dlkm/my_* companions. Those are read-only block
# mounts, and we treat "writable" as a fatal condition: if anything remounted
# one rw, stop immediately rather than risk a partition write / brick.
# (/system/bin is deliberately excluded -- it is our own in-memory tmpfs mirror,
# built from read-only bind mounts, not the underlying partition.)
assert_partitions_ro() {
  bad=""
  # This device is system-as-root: the system partition (dm-14) is mounted at
  # `/`, and `/system` is just a directory inside it. Check both, plus every
  # other read-only partition.
  for p in / /system /system_ext /vendor /product /odm /oem \
           /vendor_dlkm /odm_dlkm /system_dlkm \
           /my_product /my_stock /my_heytap /my_carrier /my_region \
           /my_bigball /my_manifest; do
    line=$(awk -v m="$p" '$2 == m {print; exit}' /proc/mounts 2>/dev/null)
    [ -n "$line" ] || continue
    opts=$(printf '%s\n' "$line" | awk '{print $4}')
    case ",$opts," in
      *,ro,*) : ;;
      *) bad="$bad $p(rw)" ;;
    esac
  done
  if [ -n "$bad" ]; then
    die safety "system partition(s) writable:$bad -- refusing to run (no partition writes allowed)"
  fi
  log "safety: system partitions all read-only; partition writes disabled"
  res "sl_magisk_partitions=ro"
}
assert_partitions_ro

# Belt-and-braces: this is a runtime injector, so any flash/partition-write tool
# invocation is a bug. Refuse if one is on PATH so it cannot be reached by
# accident from this shell.
if command -v fastboot >/dev/null 2>&1; then
  die safety "fastboot present in PATH; refusing to run an injector beside a flashing tool"
fi

enf=$(cat /sys/fs/selinux/enforce 2>/dev/null || echo "?")
if [ "$enf" != 0 ]; then
  log "WARNING: SELinux enforce=$enf (expected 0); daemon context work may be denied"
  res "sl_magisk_selinux=$enf"
fi

# run.sh is the only thing that stages the APK (this device has no curl).
[ -f "$APK" ] || die apk "not found at $APK -- run.sh stages it. Put singularity-Magisk.apk in the repo root, or let run.sh download it, then re-run."
log "using apk: $APK ($(wc -c < "$APK" 2>/dev/null) bytes)"
res "sl_magisk_apk=$APK"

command -v unzip >/dev/null 2>&1 || die tools "no unzip on device (need it to extract magisk binaries)"

mount | grep -q ' /data ' 2>/dev/null || grep -q ' /data ' /proc/mounts 2>/dev/null \
  || die prereq "/data not mounted"

# --- 2. idempotency: already active AND healthy? -----------------------------
# Do not return just because a process named magiskd exists. A stale daemon
# from a failed earlier run can survive while its tmpfs, DB, manager or prompt
# shim is broken. Trusting it made the next root session look successful and
# then fail the moment an app asked for su. Verify each moving part first; if
# any check fails, fall through to the full idempotent repair path below.
if pgrep -x magiskd >/dev/null 2>&1; then
  healthy=1
  [ -e "$INTLROOT" ] || healthy=0
  [ -x "$MAGISKTMP/magisk64" ] || healthy=0
  [ -x "$DATABIN/busybox" ] || healthy=0
  [ -x "$DATABIN/magisk64" ] || healthy=0
  pm path "$PKG" >/dev/null 2>&1 || healthy=0
  # A SELECT succeeds on a 0000/read-only database, which is exactly the
  # "grants do not stick" failure. Prove a write transaction instead, then
  # remove the sentinel so no user-visible setting is left behind.
  if ! timeout -k 2 8 "$MAGISKTMP/magisk64" --sqlite \
      "INSERT OR REPLACE INTO settings(key,value) VALUES('rootbeer_health','1')" \
      >/dev/null 2>&1; then
    # A live daemon can hold the DB briefly; one retry distinguishes a busy
    # lock from the persistent read-only handle this check exists to catch.
    sleep 1
    timeout -k 2 8 "$MAGISKTMP/magisk64" --sqlite \
      "INSERT OR REPLACE INTO settings(key,value) VALUES('rootbeer_health','1')" \
      >/dev/null 2>&1 || healthy=0
  fi
  if ! timeout -k 2 8 "$MAGISKTMP/magisk64" --sqlite \
      "DELETE FROM settings WHERE key='rootbeer_health'" >/dev/null 2>&1; then
    sleep 1
    timeout -k 2 8 "$MAGISKTMP/magisk64" --sqlite \
      "DELETE FROM settings WHERE key='rootbeer_health'" \
      >/dev/null 2>&1 || healthy=0
  fi

  dpid=$(pgrep -x magiskd | head -n 1)
  # A daemon started before the shim was pushed cannot answer new prompts.
  # Restart it once so LD_PRELOAD reaches magiskd; this does not touch the
  # exploit's parked processes or any mounts.
  if [ -n "$SHIM" ] && [ -n "$dpid" ] &&
     ! grep -q 'librootbeer_su.so' "/proc/$dpid/maps" 2>/dev/null; then
    log "restarting magiskd so it loads the su-prompt shim"
    for p in $(pgrep -x magiskd); do kill -9 "$p" 2>/dev/null; done
    sleep 1
    restage_stub_apk
    chmod 600 "$SECURE_DIR/magisk.db" 2>/dev/null
    "$MAGISKTMP/magisk64" --post-fs-data >/dev/null 2>&1
    wait_magiskd || healthy=0
    dpid=$(pgrep -x magiskd | head -n 1)
  fi

  if [ "$healthy" = 1 ] && pgrep -x magiskd >/dev/null 2>&1; then
    ver=$("$MAGISKTMP/magisk64" -c 2>/dev/null || echo "?")
    # Keep adb-shell su working without a prompt so the app can verify root and
    # arm its post-reboot launcher. App UIDs still get a real prompt.
    "$MAGISKTMP/magisk64" --sqlite \
      "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(2000,2,0,0,0)" \
      >/dev/null 2>&1
    "$MAGISKTMP/magisk64" --sqlite \
      "INSERT OR REPLACE INTO settings(key,value) VALUES('bootloop',0)" \
      >/dev/null 2>&1
    "$MAGISKTMP/magisk64" --sqlite \
      "DELETE FROM settings WHERE key='rootbeer_health'" >/dev/null 2>&1
    log "already active and healthy (magiskd, tmpfs, DB, manager); ver=$ver shim=$([ -n "$SHIM" ] && echo yes || echo no)"
    res "sl_magisk=already_active ver=$ver"
    exit 0
  fi

  log "existing Magisk is not healthy; repairing it instead of trusting the stale daemon"
  for p in $(pgrep -x magiskd); do kill -9 "$p" 2>/dev/null; done
  sleep 1
fi

# A failed earlier run can leave the magisk tmpfs mounted at /debug_ramdisk
# after its daemon is gone. The mount step below refuses to hide non-empty live
# content, so detach that dead tmpfs now. This never touches a running magiskd
# (the healthy branch above returned already).
if ! pgrep -x magiskd >/dev/null 2>&1 \
    && grep -q ' /debug_ramdisk tmpfs ' /proc/mounts 2>/dev/null; then
  log "detaching stale /debug_ramdisk tmpfs (no magiskd is running)"
  umount -l /debug_ramdisk 2>/dev/null \
    && log "stale tmpfs detached" \
    || log "WARNING: could not detach stale /debug_ramdisk tmpfs"
  rm -rf /debug_ramdisk/.magisk /debug_ramdisk/magisk64 /debug_ramdisk/magisk32 \
    /debug_ramdisk/magiskpolicy /debug_ramdisk/stub.apk /debug_ramdisk/su \
    /debug_ramdisk/magisk /debug_ramdisk/resetprop /debug_ramdisk/supolicy 2>/dev/null
fi

# The session may have skipped its /data/adb tmpfs fallback because a stale
# magiskd was still alive at that time. It has just been stopped above, so
# re-check writability now; otherwise the exact reported failure recurs at the
# first mkdir below. Mounting is non-persistent and the original contents come
# back on reboot.
if [ -d "$SECURE_DIR" ] \
    && ! ( : > "$SECURE_DIR/.rootbeer_write_probe" ) 2>/dev/null; then
  log "WARNING: $SECURE_DIR is not writable by uid 0; mounting a private tmpfs for this boot"
  mount -t tmpfs -o mode=0700,size=256m tmpfs "$SECURE_DIR" 2>/dev/null \
    && log "mounted private tmpfs on $SECURE_DIR (previous contents hidden until reboot)" \
    || log "WARNING: could not mount tmpfs on $SECURE_DIR"
else
  rm -f "$SECURE_DIR/.rootbeer_write_probe" 2>/dev/null
fi

# --- 3. extract magisk binaries from the APK into DATABIN --------------------
# The daemon (bootstages.rs setup_magisk_env) hard-requires DATABIN/busybox or
# it aborts post-fs-data into safe mode, so busybox is NOT optional.
rm -rf "$WORK"; mkdir -p "$WORK" || die extract "cannot mkdir $WORK"
# A clean headset has no /data/adb at all (created by a previous Magisk
# install, if ever). /data is 0771 system:system, so creating it needs
# CAP_DAC_OVERRIDE; report that explicitly instead of a bare mkdir failure.
if [ ! -d "$SECURE_DIR" ]; then
  mkdir -p "$SECURE_DIR" || die extract "cannot create $SECURE_DIR (missing CAP_DAC_OVERRIDE?)"
  chown 0:0 "$SECURE_DIR" 2>/dev/null || true
  chmod 0700 "$SECURE_DIR" 2>/dev/null || true
fi
mkdir -p "$DATABIN" || die extract "cannot mkdir $DATABIN"

extract() { # <zip entry> <dest name> <required 0|1>
  if unzip -o -j "$APK" "$1" -d "$WORK" >/dev/null 2>&1 && [ -f "$WORK/$(basename "$1")" ]; then
    cp -f "$WORK/$(basename "$1")" "$DATABIN/$2" && chmod 755 "$DATABIN/$2"
    log "extracted $2"
  elif [ "$3" = 1 ]; then
    die extract "missing required entry $1 in apk"
  else
    log "skip optional $2 (no $1)"
  fi
}

extract "$ARCH_DIR/libmagisk.so"       magisk64     1
extract "$ARCH_DIR/libmagiskboot.so"   magiskboot   1
extract "$ARCH_DIR/libmagiskinit.so"   magiskinit   1
extract "$ARCH_DIR/libmagiskpolicy.so" magiskpolicy 1
extract "$ARCH_DIR/libbusybox.so"      busybox      1
extract "lib/armeabi-v7a/libmagisk.so" magisk32     0   # for 32-bit su clients
extract "assets/stub.apk"              stub.apk     0
chmod 644 "$DATABIN/stub.apk" 2>/dev/null

# live_setup.sh:129 -- module installers source these from MAGISKBIN.
unzip -oj "$APK" 'assets/*.sh' -d "$DATABIN" >/dev/null 2>&1 \
  && log "extracted assets/*.sh into $DATABIN" \
  || log "WARNING: no assets/*.sh in apk; module installers may fail"

# live_setup.sh:130-132
mkdir -p "$SECURE_DIR/modules" "$SECURE_DIR/post-fs-data.d" "$SECURE_DIR/service.d" 2>/dev/null
res "sl_magisk_databin=ok"

# --- 4. install the manager app ----------------------------------------------
# DEVIATION FROM OUR OLD ORDER, MATCHING live_setup.sh:54 -- the app goes in
# BEFORE the boot stages. post_fs_data() -> preserve_stub_apk() and
# boot_complete() -> ensure_manager() both look for the manager; installing
# afterwards meant the first manager check ran against a package that was not
# there yet.
# Install (or replace) the manager, handling the ONE failure that otherwise
# self-destructs: a signature conflict. If a manager built with a DIFFERENT
# signing key is already installed, `pm install -r` fails
# (INSTALL_FAILED_UPDATE_INCOMPATIBLE / signatures do not match), the old
# manager stays, and then the stub.apk we stage below (from THIS apk) carries a
# cert that does not match it -> preserve_stub_apk()/check_orig() flags a
# mismatch and uninstalls the app a few hundred ms after it opens. The GitHub
# release is CN=Android Debug while a hand-signed build is a release key, so
# swapping between them trips exactly this. On a signature conflict, uninstall
# the stale manager and install cleanly so the manager and the staged stub.apk
# share one key.
install_manager() {
  pm install -r -g "$APK" >/data/local/tmp/sl_pm_out 2>&1 && return 0
  if grep -qiE "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signature|INSTALL_FAILED_SHARED_USER_INCOMPATIBLE" /data/local/tmp/sl_pm_out; then
    log "manager already installed with a DIFFERENT signing key; removing it so"
    log "  the new one and its stub.apk share a cert (avoids the self-uninstall)"
    pm uninstall "$PKG" >/dev/null 2>&1
    pm install -r -g "$APK" >/data/local/tmp/sl_pm_out 2>&1 && return 0
  fi
  return 1
}

# Version gate: only touch the manager app if it is missing or outdated.
dp_out=$(dumpsys package "$PKG" 2>/dev/null)
cur_vcode=$(printf '%s\n' "$dp_out" | grep -m1 -oE 'versionCode=[0-9]+' | cut -d= -f2)
cur_vcode=${cur_vcode:-0}
cur_vname=$(printf '%s\n' "$dp_out" | grep -m1 -oE 'versionName=[^ ]+' | cut -d= -f2)
cur_vname=${cur_vname:-}

if pm path "$PKG" >/dev/null 2>&1 \
    && [ "$cur_vcode" -ge "$LATEST_VERSION_CODE" ] 2>/dev/null \
    && [ "$cur_vname" = "$LATEST_VERSION_NAME" ]; then
  log "manager already up to date (installed vcode=$cur_vcode vname=$cur_vname, latest vcode=$LATEST_VERSION_CODE vname=$LATEST_VERSION_NAME); skipping install"
  res "sl_magisk_pm=up_to_date vcode=$cur_vcode vname=$cur_vname"
else
  if pm path "$PKG" >/dev/null 2>&1; then
    log "manager outdated (installed vcode=$cur_vcode vname=$cur_vname, latest vcode=$LATEST_VERSION_CODE vname=$LATEST_VERSION_NAME); updating in place"
  else
    log "manager not installed ($PKG); installing"
  fi
  if install_manager; then
    log "installed manager $PKG"
    res "sl_magisk_pm=ok"
  else
    log "WARNING: pm install failed: $(tail -c 200 /data/local/tmp/sl_pm_out 2>/dev/null)"
    res "sl_magisk_pm=fail msg=\"$(tail -c 120 /data/local/tmp/sl_pm_out 2>/dev/null | tr '\n' ' ')\""
  fi
fi

# --- 5. stand up the magisk tmpfs at /debug_ramdisk --------------------------
# get_magisk_tmp() accepts ONLY /debug_ramdisk or /sbin, and live_setup.sh picks
# /debug_ramdisk on "Android Q+ without sbin" (its line 122-124), which is us.
#
# DEVIATION: live_setup.sh:77-79 force-unmounts /debug_ramdisk. We refuse
# instead. That is an emulator script; here, mounting a tmpfs over a NON-empty
# /debug_ramdisk hides live content for every process on the device.
dr_mounted=0; grep -q ' /debug_ramdisk ' /proc/mounts 2>/dev/null && dr_mounted=1
dr_entries=$(ls -A "$MAGISKTMP" 2>/dev/null | tr '\n' ' ')
log "/debug_ramdisk: mounted=$dr_mounted entries=[$dr_entries]"
res "sl_magisk_debug_ramdisk=\"mounted=$dr_mounted entries=[$dr_entries]\""

case "$dr_entries" in
  ""|".magisk "|".magisk") : ;;
  *) die tmpfs "/debug_ramdisk is non-empty ([$dr_entries]); refusing to mount over live content" ;;
esac

if [ ! -e "$MAGISKTMP" ]; then
  die tmpfs "/debug_ramdisk does not exist and / is read-only; cannot create mountpoint"
fi

if [ ! -w "$MAGISKTMP" ] || [ "$dr_mounted" = 0 ]; then
  if mount -t tmpfs -o mode=0755 magisk "$MAGISKTMP" 2>/data/local/tmp/sl_mnt_err; then
    log "mounted tmpfs at $MAGISKTMP"
  else
    die tmpfs "mount tmpfs at $MAGISKTMP failed: $(cat /data/local/tmp/sl_mnt_err 2>/dev/null)"
  fi
fi

# live_setup.sh:134-138 -- these four go on the tmpfs, not just in DATABIN.
# stub.apk is the one that used to be missing: preserve_stub_apk()
# (package.rs:444) reads $MAGISKTMP/stub.apk to populate `trusted_cert`, and
# post_fs_data() calls it first thing (bootstages.rs:113). magiskinit normally
# stages it in initramfs. Without it trusted_cert stays EMPTY, every manager
# check mismatches in check_orig() (package.rs:301) and calls uninstall_pkg() --
# the app deletes itself a few hundred ms after you open it, logged as
# "pkg: APK signature mismatch" in /cache/magisk.log. `check-signature` is on by
# default in release builds (native/src/core/Cargo.toml:11). preserve_stub_apk()
# then REMOVES the file, so this must be redone every boot.
for f in magisk64 magisk32 magiskpolicy stub.apk; do
  [ -f "$DATABIN/$f" ] || { log "skip $f (not extracted)"; continue; }
  cp -af "$DATABIN/$f" "$MAGISKTMP/$f" || die tmpfs "cannot place $f on tmpfs"
done
chmod 755 "$MAGISKTMP/magisk64" 2>/dev/null
chmod 644 "$MAGISKTMP/stub.apk" 2>/dev/null
ln -sf magisk64 "$MAGISKTMP/magisk" 2>/dev/null
MAGISK="$MAGISKTMP/magisk64"

# live_setup.sh:143-145 -- applet symlinks. `su` is the one apps invoke.
ln -sf ./magisk64    "$MAGISKTMP/su"        2>/dev/null
ln -sf ./magisk64    "$MAGISKTMP/resetprop" 2>/dev/null
ln -sf ./magiskpolicy "$MAGISKTMP/supolicy" 2>/dev/null

# live_setup.sh:147-151. worker is its own PRIVATE tmpfs -- it is the workdir
# module mounts are staged in, and it must not propagate to other namespaces.
mkdir -p "$INTLROOT/device" "$INTLROOT/worker" || die tmpfs "cannot create $INTLROOT layout"
if ! grep -q " $INTLROOT/worker " /proc/mounts 2>/dev/null; then
  mount -t tmpfs -o mode=0755 magisk "$INTLROOT/worker" 2>/dev/null \
    && log "mounted worker tmpfs" || log "WARNING: worker tmpfs mount failed"
fi
mount --make-private "$INTLROOT/worker" 2>/dev/null || log "WARNING: make-private on worker failed"
# The daemon only reads RECOVERYMODE from this; write it fresh so nothing stale
# is inherited. live_setup.sh just touches it.
{ echo "KEEPVERITY=true"; echo "KEEPFORCEENCRYPT=true"; echo "RECOVERYMODE=false"; } > "$INTLROOT/config"

export MAGISKTMP
# live_setup.sh:154 -- finds/creates the preinit device used for sepolicy rules.
MAKEDEV=1 "$MAGISK" --preinit-device >/data/local/tmp/sl_preinit_out 2>&1 \
  && log "preinit-device: $(cat /data/local/tmp/sl_preinit_out 2>/dev/null)" \
  || log "WARNING: --preinit-device failed: $(head -c 160 /data/local/tmp/sl_preinit_out 2>/dev/null)"
res "sl_magisk_tmpfs=ok"

# --- 6. SELinux: install the magisk domain into the LIVE policy --------------
# live_setup.sh:156-169. This is what creates the `magisk` SELinux domain that
# MagiskSU needs to hand root to other apps. Without it, su for apps only works
# while SELinux is permissive -- which is the state our exploit happens to leave
# behind, but leaning on that is not the same as Magisk working.
RULESCMD=""
rule="$INTLROOT/preinit/sepolicy.rule"
[ -f "$rule" ] && RULESCMD="--apply $rule"
if [ -d /sys/fs/selinux ]; then
  if [ -f /vendor/etc/selinux/precompiled_sepolicy ]; then
    "$DATABIN/magiskpolicy" --load /vendor/etc/selinux/precompiled_sepolicy --live --magisk $RULESCMD \
      >/data/local/tmp/sl_pol_out 2>&1
  elif [ -f /sepolicy ]; then
    "$DATABIN/magiskpolicy" --load /sepolicy --live --magisk $RULESCMD >/data/local/tmp/sl_pol_out 2>&1
  else
    "$DATABIN/magiskpolicy" --live --magisk $RULESCMD >/data/local/tmp/sl_pol_out 2>&1
  fi
  if [ $? = 0 ]; then
    log "magiskpolicy --live --magisk applied"
    res "sl_magisk_sepolicy=ok"
  else
    log "WARNING: magiskpolicy failed: $(head -c 200 /data/local/tmp/sl_pol_out 2>/dev/null)"
    res "sl_magisk_sepolicy=fail"
  fi
fi

# --- 7. drive the boot stages ------------------------------------------------
# live_setup.sh:74-82,171-177. Stopping zygote first is what makes Zygisk apply
# to every app process; without it Zygisk cannot touch anything already running.
# `start` is trapped so a failure or a payload timeout cannot leave the headset
# with no framework. (A SIGKILL would still skip the trap -- if this payload is
# enabled, give it room via IONSTACK_PAYLOAD_TIMEOUT.)
if [ "$RESTART_ZYGOTE" = 1 ]; then
  log "stopping framework (SL_RESTART_ZYGOTE=1)"
  trap 'start 2>/dev/null; trap - EXIT INT TERM' EXIT INT TERM
  "$MAGISK" --stop 2>/dev/null
  stop
  setprop sys.boot_completed 0
  res "sl_magisk_zygote_restart=1"
else
  log "NOT restarting the framework; Zygisk will not inject already-running procs"
  log "  (set SL_RESTART_ZYGOTE=1 for the full live_setup.sh behaviour)"
  res "sl_magisk_zygote_restart=0"
fi

# The root child has CAP_SYS_ADMIN but not CAP_DAC_OVERRIDE (the plant clears
# bits 0/1), and not CAP_MAC_ADMIN. Magisk's module mount creates worker dirs
# with mode 000 and clones SELinux labels, both assuming a full-capability
# root. Without these workarounds the overlay build dies with EACCES and every
# module/Zygisk silently stops working. Pre-create the partition roots
# traversable; the LD_PRELOAD shim ignores the label EPERM.
prepare_intlroot_worker
res "sl_magisk_worker=ready"

# Zygisk is native-bridge based. Magisk normally enables it from the boot
# image, where magiskinit seeds ro.dalvik.vm.native.bridge before Android's
# property service starts. We root an already-booted system, so that property
# cannot be made permanent here. Honour an explicit Zygisk toggle from the
# Magisk database (default is off) and otherwise leave it alone -- do not
# force a zygote restart on every root session just because a Zygisk module
# happens to be installed.
#
# `magisk --sqlite` is a request to magiskd, so the daemon has to exist before
# these settings can be read (on a clean device this request is also what
# creates and initialises magisk.db). Start it now, exactly as the real boot
# sequence would; --post-fs-data below then just drives the boot stages on the
# already-running daemon.
if ! pgrep -x magiskd >/dev/null 2>&1; then
  log "starting magiskd early so settings apply before post-fs-data"
  "$MAGISK" --daemon </dev/null >/dev/null 2>&1 &
  wait_magiskd || log "WARNING: magiskd did not start early"
fi

ZYG_WANT=$("$MAGISK" --sqlite "SELECT value FROM settings WHERE key='zygisk'" 2>/dev/null | sed -n 's/^value=//p' | head -n 1)
log "zygisk setting before post-fs-data: ${ZYG_WANT:-<unset>}"
if [ "$ZYG_WANT" = 1 ]; then
  "$MAGISK" --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES('zygisk',1)" >/dev/null 2>&1 \
    && log "zygisk enabled (explicitly enabled in Magisk)" \
    || log "WARNING: could not enable zygisk"
elif [ -z "$ZYG_WANT" ]; then
  "$MAGISK" --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES('zygisk',0)" >/dev/null 2>&1 || true
  log "zygisk left disabled (fresh install default)"
else
  log "zygisk left disabled (not enabled in Magisk)"
fi

# Runtime-only Magisk has no boot image to recover; a stale bootloop counter
# left by an earlier daemon would otherwise push it into safe mode.
"$MAGISK" --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES('bootloop',0)" >/dev/null 2>&1 || true

log "post-fs-data ..."
"$MAGISK" --post-fs-data 2>/data/local/tmp/sl_pfd_err
if ! wait_magiskd; then
  # One retry. A stale /debug_ramdisk or a module that aborted the first pass
  # can leave the daemon dead even though the binaries and DB are fine. Clear
  # only the runtime state directory, never the binaries: $MAGISK lives on
  # /debug_ramdisk and must still exist for the retry to execute.
  log "magiskd not running after first post-fs-data; retrying once"
  sleep 1
  if grep -q ' /debug_ramdisk tmpfs ' /proc/mounts 2>/dev/null; then
    umount "$INTLROOT/worker" 2>/dev/null
    rm -rf "$INTLROOT" 2>/dev/null
    mkdir -p "$INTLROOT/device" "$INTLROOT/worker" 2>/dev/null
    mount -t tmpfs -o mode=0755 magisk "$INTLROOT/worker" 2>/dev/null \
      && mount --make-private "$INTLROOT/worker" 2>/dev/null || true
    prepare_intlroot_worker
    restage_stub_apk
    log "cleared stale Magisk runtime state before retry"
  fi
  "$MAGISK" --post-fs-data 2>>/data/local/tmp/sl_pfd_err
fi
if ! wait_magiskd; then
  die daemon "magiskd not running after --post-fs-data: $(head -c 200 /data/local/tmp/sl_pfd_err 2>/dev/null)"
fi
ver=$("$MAGISK" -c 2>/dev/null || echo "?")
log "magiskd up; ver=$ver"
res "sl_magisk_daemon=up ver=$ver"

# The injected CLI is what lets the manager resolve `magisk -v`/`--path`, and
# keeps it from reporting /system/bin/su as a foreign su binary.
if [ -e /system/bin/magisk ]; then
  log "magisk CLI injected at /system/bin/magisk"
  res "sl_magisk_cli=visible"
else
  log "WARNING: /system/bin/magisk missing after post-fs-data"
  res "sl_magisk_cli=missing"
fi
if [ "$ZYG_WANT" = 1 ]; then
  if [ -e /system/lib64/libzygisk.so ] || [ -e /system/lib/libzygisk.so ]; then
    log "zygisk loader injected into /system/lib*"
    res "sl_magisk_zygisk_lib=visible"
  else
    log "WARNING: libzygisk.so not visible after post-fs-data"
    res "sl_magisk_zygisk_lib=missing"
  fi
else
  res "sl_magisk_zygisk_lib=disabled"
fi

# This payload starts magiskd from an LPE'd root shell whose capability set may
# lack CAP_DAC_OVERRIDE.  Magisk's restorecon() deliberately chmods magisk.db to
# 0000, so the daemon can otherwise keep a read-only DB handle: SELECTs work but
# Superuser grants/removals silently fail to persist.  The DB still lives in
# 0700 /data/adb, so re-exposing it to root only is safe.  Probe a real write
# (a 1-row sentinel) and restart the daemon once if the handle is read-only.
chmod 600 "$SECURE_DIR/magisk.db" 2>/dev/null
"$MAGISK" --sqlite 'SELECT count(*) FROM policies' >/dev/null 2>&1
"$MAGISK" --sqlite 'INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(2147483647,2,0,1,0)' >/dev/null 2>&1
dbprobe=$("$MAGISK" --sqlite 'SELECT uid FROM policies WHERE uid=2147483647' 2>/dev/null)
"$MAGISK" --sqlite 'DELETE FROM policies WHERE uid=2147483647' >/dev/null 2>&1
case "$dbprobe" in
  *2147483647*) log "magisk.db writable" ;;
  *)
    log "WARNING: magisk.db not writable; restarting magiskd with a readable DB"
    for p in $(pgrep -x magiskd); do kill -9 "$p" 2>/dev/null; done
    sleep 1
    restage_stub_apk
    chmod 600 "$SECURE_DIR/magisk.db" 2>/dev/null
    "$MAGISK" --post-fs-data 2>>/data/local/tmp/sl_pfd_err
    chmod 600 "$SECURE_DIR/magisk.db" 2>/dev/null
    "$MAGISK" --sqlite 'SELECT count(*) FROM policies' >/dev/null 2>&1
    ;;
esac

# Keep adb-shell su working without a prompt so the app can verify root and arm
# its post-reboot launcher. Applications still get the normal Magisk prompt.
"$MAGISK" --sqlite "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(2000,2,0,0,0)" >/dev/null 2>&1 \
  && log "seeded adb-shell su policy" \
  || log "WARNING: could not seed adb-shell su policy"

# This LPE/tmpfs Magisk runs magiskd in a mount namespace that does not match
# the per-app namespaces Android's zygote creates, so the default "requester"
# mode fails every app su with setns: EPERM.  Magisk's Global mode is the
# correct choice here (and the app's su still runs as the requested uid).
"$MAGISK" --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES('mnt_ns',0)" >/dev/null 2>&1

if [ "$RESTART_ZYGOTE" = 1 ]; then
  log "starting framework"
  start
  trap - EXIT INT TERM
fi

log "service ..."
"$MAGISK" --service 2>/dev/null || log "WARNING: --service returned nonzero"
# live_setup.sh:176 -- let zygote come up before boot-complete resets its props.
sleep 2
log "boot-complete ..."
"$MAGISK" --boot-complete 2>/dev/null || log "WARNING: --boot-complete returned nonzero"

# boot_complete() restores the native-bridge property, so re-arm Zygisk now.
# The app restarts zygote after this session, and that new zygote loads the
# injected native bridge only if the property is set at restart time.
ZYG_LIB=""
if [ "$ZYG_WANT" = 1 ]; then
  if [ -e /system/lib64/libzygisk.so ]; then
    ZYG_LIB=/system/lib64/libzygisk.so
  elif [ -e /system/lib/libzygisk.so ]; then
    ZYG_LIB=/system/lib/libzygisk.so
  fi
fi
if [ -n "$ZYG_LIB" ]; then
  "$MAGISK" --zygote-restart >/dev/null 2>&1 \
    && log "zygisk armed for the zygote restart ($ZYG_LIB)" \
    || log "WARNING: --zygote-restart failed"
  res "sl_magisk_zygisk=armed lib=$ZYG_LIB"
elif [ "$ZYG_WANT" = 1 ]; then
  "$MAGISK" --sqlite "INSERT OR REPLACE INTO settings(key,value) VALUES('zygisk',0)" >/dev/null 2>&1
  log "WARNING: zygisk loader missing; leaving zygisk disabled"
  res "sl_magisk_zygisk=unavailable"
else
  log "zygisk disabled"
  res "sl_magisk_zygisk=disabled"
fi

# A daemon can die while --service/--boot-complete run modules. The session
# already has the uid-0 fallback, but a dead Magisk must not be reported as up
# and then disappear the first time the user opens a root app.
if ! wait_magiskd; then
  log "magiskd died after the boot stages; restarting it once"
  "$MAGISK" --daemon </dev/null >/dev/null 2>&1 &
  wait_magiskd || true
fi
if pgrep -x magiskd >/dev/null 2>&1; then
  daemon_state=up
else
  daemon_state=down
  res "sl_magisk_daemon=down"
fi

# --- 8. summary --------------------------------------------------------------
mods=$(ls -1 "$SECURE_DIR/modules" 2>/dev/null | wc -l 2>/dev/null || echo 0)
mgr=$(pm path "$PKG" >/dev/null 2>&1 && echo installed || echo MISSING)
log "done. daemon=$daemon_state ver=$ver modules=$mods manager=$mgr"
[ "$RESTART_ZYGOTE" = 1 ] || log "NOTE: Zygisk not active for already-running procs (SL_RESTART_ZYGOTE=0)"
res "sl_magisk=ok ver=$ver modules=$mods manager=$mgr daemon=$daemon_state"
rm -rf "$WORK"

# --- 9. cleanup temp files ---------------------------------------------------
log "cleaning up temp files ..."
rm -f /data/local/tmp/sl_pm_out \
      /data/local/tmp/sl_mnt_err \
      /data/local/tmp/sl_preinit_out \
      /data/local/tmp/sl_pol_out \
      /data/local/tmp/sl_pfd_err \
      /data/local/tmp/sl_result \
      /data/local/tmp/sp_mnt_err \
      /data/local/tmp/ba_mnt_err \
      /data/local/tmp/stager.log \
      /data/local/tmp/stager.err \
      /data/local/tmp/out_cfg.spec \
      /data/local/tmp/out_inject.spec \
      /data/local/tmp/out_libas.spec \
      /data/local/tmp/out_inject_revert.spec \
      /data/local/tmp/ba_mnt_err \
      /data/local/tmp/run.log
rm -f /data/local/tmp/kugel.log \
      /data/local/tmp/kugel.log.prev \
      /data/local/tmp/kugel_q2 \
      /data/local/tmp/ks.log \
      /data/local/tmp/ks_q2.log \
      /data/local/tmp/vec_monitor.log \
      /data/local/tmp/vec_monitor.done
rm -f /data/local/tmp/eh_pm_out \
      /data/local/tmp/eh_mnt_err \
      /data/local/tmp/eh_preinit_out \
      /data/local/tmp/eh_pol_out \
      /data/local/tmp/eh_pfd_err
exit 0
