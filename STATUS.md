# STATUS — CVE-2026-98260 on Quest 3

Last verified: 2026-12-04 on device `REDACTED`.

## Result

End-to-end uid-0 verified and reproducible on the target.

```
[+] child=... cred=0xffffff88... target=0xffffff88... (cred+0x8)
[+] plant1 free_seen=1
[+] plant1 burst hit=1
[+] cred write landed, waking child
[child] woke uid=0 euid=2000
[child] setuid(0)=0 resuid=0/0/2000
uid=0(root) gid=2000(shell) groups=2000(shell),...
context=u:r:shell:s0
```

The initial `euid` is still 2000 because only `cred->uid`/`cred->gid` are
zeroed by the erase; the child's `setuid(0)` then lifts euid/fsuid/suid to 0.
Several consecutive `verify` runs and a `shell` run (`id`, context, shell
command execution) all succeeded after a reboot.

## Target

| | |
|---|---|
| Device | `eureka` (Quest 3), serial `REDACTED` |
| OS | HorizonOS 2.10.0 / Android 14 (`UP1A.231005.007.A1`) |
| Build | `53145330026600520` |
| Kernel | `5.10.252-g6deb404545b9` |
| CPUs | 6 |
| RAM | 7,943,084 kB |

Kernel config of interest (from the matching config dump):

- `CONFIG_ARM64_VA_BITS_39=y`, `CONFIG_ARM64_4K_PAGES=y`
- `CONFIG_DEBUG_CREDENTIALS` **not set**
- `CONFIG_RANDSTRUCT` **not set**
- `CONFIG_KEYS=y`, `CONFIG_DEBUG_LIST=y`, `CONFIG_SELINUX=y`
- KASAN off
- `CONFIG_DEBUG_SPINLOCK`, `CONFIG_DEBUG_LOCK_ALLOC`, `CONFIG_PROVE_LOCKING`
  all **not set**

## Verified primitives

- `ids` mode discovers the three event IDs by payload signature:
  - `kmem_cache_alloc = 219`
  - `mm_page_alloc = 226`
  - `mm_page_free = 224`
  - base calibration: `0xffffff7f80000000`
  - timer allocation site low21 `0xbc860`, cred site low21 `0xb370`
- Two-phase cred leak returns exactly one `cred_jar` allocation per
  `setuid(getuid())` (`req=0xa8`, `alloc=0xc0`, `matches=1`).
- `rb_erase` write primitive proven with debug probes before removal:
  erase marker at the stale node offset; in-page target (`V+0x200`)
  zeroed; cross-page arbitrary write proven.
- Abort reliability: `./atest rb` = **29/30** successful post-`de_thread`
  aborts. The mprotect and fd-inflation variants are 0/10 on this kernel;
  `run_target` is robust-list-only.

## The offset correction that made it work

The erase writes at `rb_left + offsetof(rb_node, rb_right)` = target **+8**,
not at the target itself. The cred base had to be passed as the fake
`rb_left` for the zero write to land on `cred+8` (`uid`/`gid`).

Earlier runs passed `cred+8` as the target, which wrote at `cred+16`
(`suid`) — visible as `setuid(0)` succeeding while `getuid()` stayed 2000.
Final code calls `run_plant(R, ...)` and logs `target=R+8` as the actual
write location.

## Reproduction

```sh
# build (NDK r27+, API 34)
aarch64-linux-android34-clang -static -O2 -Wall -pthread -o timer timer_clean.c

adb push timer /data/local/tmp/timer
adb shell chmod 755 /data/local/tmp/timer
adb shell /data/local/tmp/timer ids      # optional sanity
adb shell /data/local/tmp/timer verify   # expect uid=0(root)
adb shell /data/local/tmp/timer shell    # interactive root shell
```

Expect a few retries: an attempt whose exec succeeds is reaped and retried
(`comm=exe status=42`). A real plant shows `comm=yexec`, `free_seen=1`,
`burst hit=1`.

## Known limitations

- The process runs as uid 0 in `u:r:shell:s0`. It does not get
  `CAP_DAC_OVERRIDE` or `CAP_SYS_ADMIN`; it is not unrestricted root.
- `/proc/slabinfo`, slab sysfs, kallsyms, BTF, cmdline, `iomem` and
  `kptr_restrict` are unavailable. Event IDs and geometry are trace-derived.
- On a failed plant the zombie must not be reaped (that would run the stale
  timer erase against un-reclaimed memory). Reboot instead.
- `tracefs` `enable` is denied, but `enable_event:kmem:<event>` triggers
  work and are used instead.

## Files

| File | Purpose |
|------|---------|
| `timer_clean.c` | final single-file exploit |
| `README.md` | user-facing writeup and usage |
| `STATUS.md` | this verification record |
| `reference/` | upstream `poc.c`, `uid0.c`, `exp.c`, `trace_ids.h` |
| `src/` | development harnesses (`atest`, `ctest`, ...) kept for reference |
