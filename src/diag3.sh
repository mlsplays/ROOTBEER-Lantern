id
echo "KPTR=$(cat /proc/sys/kernel/kptr_restrict 2>/dev/null)"
echo "CAPLAST=$(cat /proc/sys/kernel/cap_last_cap 2>/dev/null)"
echo "--- kallsyms sample ---"
head -3 /proc/kallsyms 2>&1
grep -m3 -E ' (selinux_state|init_cred|init_task|selinux_enforcing)$' /proc/kallsyms 2>&1
echo "--- tools ---"
command -v unzip
command -v toybox
command -v busybox
command -v magisk
echo "--- data/adb ---"
ls -ldn /data/adb 2>&1
ls -la /data/adb 2>&1 | head -8
echo "--- debug_ramdisk ---"
grep debug_ramdisk /proc/mounts 2>&1
ls -ldn /debug_ramdisk 2>&1
ls -la /debug_ramdisk 2>&1
echo "--- selinux ---"
cat /sys/fs/selinux/enforce 2>&1
echo "--- magisk present? ---"
ls -la /data/adb/magisk 2>&1 | head -5
pgrep -x magiskd 2>&1
echo DONE
exit
