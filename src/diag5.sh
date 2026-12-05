id
probe() { echo "=== $1 ==="; ls -l "$1" 2>&1; head -c 500 "$1" 2>&1; echo; }
probe /sys/kernel/vmcoreinfo
probe /sys/kernel/notes
probe /proc/vmallocinfo
probe /proc/iomem
probe /proc/modules
probe /sys/kernel/debug/tracing/printk_formats
probe /sys/kernel/tracing/printk_formats
probe /sys/kernel/debug/tracing/available_filter_functions
probe /sys/kernel/tracing/available_filter_functions
probe /proc/sys/kernel/core_pattern
probe /proc/sys/kernel/modprobe
echo "=== dmesg tail ==="
dmesg 2>&1 | tail -30
echo "=== kernel logcat ==="
logcat -b kernel -d 2>&1 | tail -20
echo DONE
exit
