id
echo "=== setenforce test ==="
setenforce 0 2>&1; echo "setenforce0_rc=$?"
getenforce
setenforce 1 2>&1; echo "setenforce1_rc=$?"
getenforce
echo "=== mount test ==="
mount -t tmpfs -o mode=0755 magisk /debug_ramdisk 2>&1; echo "mount_rc=$?"
grep debug_ramdisk /proc/mounts
umount /debug_ramdisk 2>&1; echo "umount_rc=$?"
echo "=== data/adb mkdir ==="
mkdir -p /data/adb/magisk 2>&1; echo "mkdir_rc=$?"
ls -ld /data/adb 2>&1
echo "=== sbin ==="
ls -ld /sbin 2>&1
ls -la /sbin 2>&1 | head -5
echo "=== selinuxfs ==="
ls -la /sys/fs/selinux 2>&1 | head -12
echo DONE
exit
