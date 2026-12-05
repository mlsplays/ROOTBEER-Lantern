id
echo "--- kcore ---"
ls -l /proc/kcore 2>&1
dd if=/proc/kcore of=/dev/null bs=4096 count=1 2>&1; echo "kcore_dd_rc=$?"
echo "--- boot_a ---"
ls -l /dev/block/by-name/boot_a 2>&1
dd if=/dev/block/by-name/boot_a of=/data/local/tmp/boot_head bs=4096 count=1 2>&1; echo "boot_dd_rc=$?"
ls -l /data/local/tmp/boot_head 2>&1
od -An -tx1 -N 16 /data/local/tmp/boot_head 2>&1
echo "--- config.gz ---"
ls -l /proc/config.gz 2>&1
zcat /proc/config.gz 2>&1 | grep -E 'CONFIG_SECURITY_SELINUX_(DISABLE|DEVELOP)|CONFIG_RANDOMIZE_BASE|CONFIG_ARM64_VA_BITS|CONFIG_RANDSTRUCT' 2>&1 | head
echo "--- kallsyms ---"
ls -l /proc/kallsyms 2>&1
dd if=/proc/kallsyms of=/data/local/tmp/ks_head bs=1024 count=4 2>&1; echo "ks_dd_rc=$?"
head -3 /data/local/tmp/ks_head 2>&1
echo "--- mem ---"
ls -l /dev/mem 2>&1
echo DONE
exit
