#!/system/bin/sh
echo "== id =="
id
echo "== enforce =="
getenforce
echo "== status =="
grep -E '^Uid:|^Gid:|^Cap' /proc/self/status
echo "== mounts =="
grep -E 'debug_ramdisk| /data ' /proc/mounts
echo "== debug_ramdisk =="
ls -la /debug_ramdisk 2>&1
echo "== data/adb =="
ls -la /data/adb 2>&1
echo "== tools =="
for t in unzip mount magisk su busybox setsid nsenter; do printf "%s -> " "$t"; command -v "$t" 2>/dev/null || echo MISSING; done
echo "== sbin =="
ls -ld /sbin 2>&1
echo "== build =="
getprop ro.build.version.incremental
echo "== selinux mode =="
cat /sys/fs/selinux/enforce 2>&1
echo "== busybox test =="
busybox --help 2>&1 | head -1
echo "PROBE_DONE"
