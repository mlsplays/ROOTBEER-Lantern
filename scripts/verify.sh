#!/system/bin/sh
LOG=/data/local/tmp/reroot_check.log
exec >"$LOG" 2>&1
BB=/data/adb/magisk/busybox
echo "===== reroot_check $(date) ====="
echo "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"
echo "uptime=$(cut -d. -f1 /proc/uptime)"
echo "magiskd=$(pidof magiskd)"
echo "su: $(ls -l /system/bin/su 2>&1)"
echo "entries=$(ls /system/bin 2>/dev/null | wc -l)"
M=$(pidof magiskd | awk '{print $1}')
echo "magiskd_exe=$(stat -L -c 'dev=%d ino=%i' /proc/$M/exe 2>&1)"
echo "su_inode=$(stat -c 'dev=%d ino=%i' /system/bin/su 2>&1)"
echo "--- su in init ns ---"
/system/bin/su --version
/system/bin/su -c 'id'
echo "init_su_rc=$?"
echo "--- partitions ---"
for p in / /system_ext /vendor /product /odm; do
  awk -v m="$p" '$2 == m {print $2, $4, $1}' /proc/mounts
done
echo "--- app UIDs ---"
for pkg in com.joeykrim.rootcheck com.lumi.singularity com.singularity.magisk; do
  pid=$(pidof "$pkg" 2>/dev/null | awk '{print $1}')
  [ -n "$pid" ] || { echo "$pkg not running"; continue; }
  case "$pkg" in
    com.joeykrim.rootcheck) uid=10176 ;;
    com.lumi.singularity)  uid=10175 ;;
    com.singularity.magisk) uid=10162 ;;
  esac
  echo "--- $pkg pid=$pid uid=$uid ---"
  "$BB" nsenter -t "$pid" -m -- /data/local/tmp/asuid "$uid" sh -c 'su -c "id -u"; echo rc=$?' 2>&1
done
echo "--- magisk.log app requests ---"
grep -E 'request from uid=\[(10162|10175|10176)\]|return code=\[0\]' /cache/magisk.log 2>/dev/null | tail -n 12
echo "REROOT_CHECK_DONE"
chmod 666 "$LOG"
