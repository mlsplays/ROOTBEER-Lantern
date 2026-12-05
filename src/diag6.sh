id
T=/sys/kernel/tracing
echo "=== tracefs ==="
ls -ld $T 2>&1
for f in kprobe_events dynamic_events trace trace_pipe set_event; do ls -l $T/$f 2>&1; done
echo "=== try kprobe ==="
echo 'p:slprobe security_compute_av state=%x0' > $T/kprobe_events 2>&1; echo "kprobe_add_rc=$?"
cat $T/kprobe_events 2>&1 | tail -5
echo "=== try dynamic ==="
echo 'p:slprobe2 security_compute_av state=%x0' > $T/dynamic_events 2>&1; echo "dyn_add_rc=$?"
cat $T/dynamic_events 2>&1 | tail -5
echo "=== probe files ==="
ls -l $T/events/kprobes/ 2>&1
echo "=== enable probe ==="
echo 1 > $T/events/kprobes/slprobe/enable 2>&1; echo "enable_rc=$?"
echo 1 > $T/events/kprobes/slprobe2/enable 2>&1; echo "enable2_rc=$?"
echo "=== trigger avc ==="
ls -la /data/adb 2>/dev/null
dd if=/dev/block/sde9 of=/dev/null bs=1 count=1 2>/dev/null
cat /proc/1/attr/current 2>/dev/null
echo "=== read trace ==="
head -40 $T/trace 2>&1
echo "=== cleanup ==="
echo '-:slprobe' > $T/kprobe_events 2>&1; echo "kprobe_del_rc=$?"
echo '-:slprobe2' > $T/dynamic_events 2>&1; echo "dyn_del_rc=$?"
echo DONE
exit
