id
echo "ENF=$(getenforce)"
grep -E 'Cap(Eff|Bnd|Prm|Inh)' /proc/self/status
echo ---MOUNT---
grep -E 'debug_ramdisk| /data ' /proc/mounts
echo ---DR---
ls -la /debug_ramdisk 2>&1
echo ---ADB---
ls -ld /data/adb 2>&1
echo ---TOOLS---
command -v unzip
command -v magisk
command -v su
pgrep -x magiskd
echo DONE
exit
