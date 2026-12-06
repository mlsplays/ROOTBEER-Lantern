
# Lantern Root

Quest 3 / Quest 3S exploit based on **CVE-2026-98260**. Developed by the Rootbeer group.

![enter image description here](https://media.discordapp.net/attachments/1578905537674739814/1578961760898129930/Untitled_-_December_05_2026_at_00.11.521.png?ex=6b161a3b&is=6b14c8bb&hm=5ae82764aa67221db1797c64979fe58012e9587471a9155de4cb06c678d959e3&format=webp&quality=lossless)

---

## Compatibility

> **PATCHED ON LATEST 2.10!** It still works on most 2.10 versions.

- **Quest 3 (confirmed):** incremental `53145330026600520` and below.
- **Quest 3S (confirmed):** `4183210015200610` and below.
- Anything above these is patched and **cannot** be rooted unless you paid for
  **ROOTBEER-Valkyrie**, which may work on the latest versions.

| | |
|---|---|
| Device | Meta Quest 3 (`eureka`), 6 CPUs, ~7.94 GB RAM |
| OS | HorizonOS 2.10.0, Android 14 (`UP1A.231005.007.A1`) |
| Kernel | `5.10.252-g6deb404545b9`, arm64, 4 KiB pages, 39-bit VA |
| Result | `uid=0(root)` **inside `u:r:shell:s0`** |

---

## What this actually gets you

Root by **DAC only**. The exploit owns root-owned files, but it does **not**
grant `CAP_DAC_OVERRIDE` or `CAP_SYS_ADMIN`, and the SELinux domain stays
`u:r:shell:s0`.

```
uid=0(root) gid=2000(shell) ...
CapEff=0  CapBnd=0xc0
context=u:r:shell:s0
```

In practice this is **not** unrestricted system root:

- `/data/adb` is still denied by SELinux.
- `setenforce 0`, `mount`, and raw block-device reads are still denied.
- Packaged Magisk installers (e.g. Singularity's `singularity_magisk.sh`)
  abort at `mkdir -p /data/adb/magisk`.

### ⚠️ Safety: do not force SELinux permissive

Do **not** repurpose the zero-write primitive to clear kernel data such as
`selinux_state`. There is no kernel read primitive on this target
(`/proc/kallsyms`, `/proc/kcore`, `/dev/mem`, BTF, module sections, and
`selinux_state` are all unavailable), so the address cannot be verified.
Writing 8 zero bytes at a guessed address corrupts live kernel memory and
**bricks the headset** — recovery then requires a full firmware flash.

This project only writes through primitives the exploit itself establishes.
Nothing is written to a path that is not reachable from a normal shell.

---

## The bug

On 5.10, `begin_new_exec()` can still abort **after** `de_thread()` has
replaced the exec thread's pid with the group leader. When the abort happens
at `exec_mmap()` (because `old_mm->core_state` was set), the kernel skips
`posix_cpu_timers_exit()` and `exit_itimers()`, but `do_exit()`'s
`exit_itimers()` still frees every `k_itimer`.

A `CLOCK_THREAD_CPUTIME_ID` timer armed on the exec thread is now freed while
its `timerqueue_node` is still linked in the task's rb-tree.
`posix_cpu_timer_del()` cannot find the task anymore (the timer still names
the pre-`de_thread` tid), so it never dequeues the timer and never notices.
Later `release_task()` → `__exit_signal()` → `posix_cpu_timers_exit()` →
`cleanup_timerqueue()` walks the stale tree, and `rb_erase()` operates on a
node that lives inside a freed `posix_timers_cache` object — which has been
reclaimed with attacker data.

## The chain

1. **Exec abort after `de_thread`.** A 2048-entry robust futex list is
   attached to the exec thread. `exec_mm_release()` →
   `futex_exec_release()` → `exit_robust_list()` walks that list between
   `de_thread()` and the `core_state` check in `exec_mmap()`. A
   `CLONE_VM|SIGCHLD` helper spins on `tgkill(tgid, tid, 0) == ESRCH` (the
   tid disappeared, i.e. `de_thread` ran), then null-faults on the shared mm.
   Its `do_coredump()`/`coredump_wait()` sets `old_mm->core_state`, so the
   exec returns `-EINTR` after the timer has been stranded. This is
   robust-list-only on 5.10: there is no `mmap_read_lock_killable()` to
   exploit, and the mprotect/fd-inflation variants fail here.

2. **Heap profiling through ftrace.** `trace_pipe_raw` is parsed straight out
   of the ring buffer. Event IDs are discovered at runtime by signature
   (`kmem_cache_alloc`, `mm_page_alloc`, `mm_page_free`); the linear-map base
   is calibrated from a rolling window of order-1 page allocations; the victim
   slab is tracked until its `mm_page_free`.

3. **Two-phase cred leak.** A child `execve()`s the exploit binary, reports
   ready, then blocks. The parent starts tracing and tells the child to run
   exactly one `setuid(getuid())`. On 5.10 `__sys_setuid()` always calls
   `prepare_creds()` and `commit_creds()` installs the result, so the single
   `cred_jar` allocation (`req=0xa8`, `alloc=0xc0`) seen on that path is the
   live `current->cred`. Its kernel address comes from the kmem event.

4. **Order-1 reclaim.** Arming only timer index 2048 → its 8 KiB slab (order
   1, 31 objects) is freed when the zombie is released. Before reaping, 2048
   `AF_UNIX` socket pairs are prepared and a burst of 8192-byte `write()`s
   races the free. The winning send lands the forged rb-node at the stale node
   offset.

5. **Controlled write.** The forged node has `__rb_parent_color = 0`,
   `rb_right = NULL`, `rb_left = cred`. The left-only erase branch does a zero
   write at `rb_left + offsetof(rb_node, rb_right)` = `cred + 8`
   (`uid` and `gid`). Passing the cred *base* as the target is what lands the
   write on `cred+8`; passing `cred+8` lands on `suid`.

6. **Escalation.** With `cred->uid == 0` the child calls `setuid(0)`:
   `kuid == old->uid`, so it is accepted and sets euid/fsuid/suid to 0.
   `cred == real_cred` stays true, the SELinux blob stays valid, and
   `execve("/system/bin/sh")` carries the cred through the normal
   `commit_creds` path.

---

## Build

Use NDK r27+ API-34 clang. API 21 links but fails TLS alignment for a static
binary.

```sh
aarch64-linux-android34-clang -static -O2 -Wall -pthread -o timer timer_clean.c
```

Equivalent generic line (if your NDK defaults to a new enough API):

```sh
aarch64-linux-android21-clang -static -O2 -Wall -pthread -o timer timer_clean.c
```

## Usage

```sh
adb push timer /data/local/tmp/
adb shell chmod 755 /data/local/tmp/timer

adb shell /data/local/tmp/timer ids      # tracefs + slab geometry
adb shell /data/local/tmp/timer leak     # base + cred leak only, no UAF
adb shell /data/local/tmp/timer verify   # default: plant, confirm uid 0
adb shell /data/local/tmp/timer shell    # interactive uid-0 shell
```

| Mode | Description |
|------|-------------|
| `verify` | Default. Leak cred, trigger UAF, plant the zero write, `setuid(0)`, print `id` and the SELinux context. |
| `shell` | Same, then `execve("/system/bin/sh", {"sh","-i"})`. |
| `leak` | Calibrate base, leak the child cred address, no plant. |
| `ids` | Discover trace event IDs, identify the timer and cred slabs, print geometry. |

`verify`/`shell` need a `setuid(getuid())` on the child only to fabricate the
traced live cred; that is part of the leak, not the escalation.

## Runtime constants

No vmlinux and no kernel symbols are needed. Everything is derived at runtime:

| Value | Source |
|-------|--------|
| trace event IDs | kmem/page event signature scan at runtime |
| linear-map base | timer alloc ↔ `mm_page_alloc` correlation |
| `k_itimer` object | `0x108` alloc; `it.cpu.node` at `+0x78` |
| timer slab | order 1 (8 KiB), 31 objects |
| `cred_jar` object | `req=0xa8`, `alloc=0xc0` |
| `cred->uid` / `gid` | `cred + 8` |
| victim timer | index 2048, `CLOCK_THREAD_CPUTIME_ID`, `SIGEV_SIGNAL`, 3600 s |

`/proc/slabinfo` is not readable and the slab sysfs attributes are blocked on
this build, so all geometry comes from the trace, not from sysfs.

## Failure model / safety

- If the victim slab is not observed freeing, or the burst misses the page,
  the process **parks without reaping**.
- A failed plant leaves a zombie behind. The stale timer is only erased when
  that zombie is released. **Do not `kill`, `wait`, or reap it by hand —
  reboot.**
- A successful plant reaps once, wakes the child, and exits.
- `status=42` / `comm=exe` in the log means the exec succeeded on that
  attempt; the wrapper re-execs with an empty `argv[0]` and exits 42, and the
  exploit retries.
- `CONFIG_SELINUX=y`: uid 0 does not mean a permissive domain. You get
  `u:r:shell:s0`.

## Verified on device

Last verified 2026-12-04 on serial `REDACTED`, build
`53145330026600520`:

```
[+] child=... cred=0xffffff88... target=0xffffff88... (cred+0x8)
[+] plant1 free_seen=1
[+] plant1 burst hit=1
[+] cred write landed, waking child
[child] woke uid=0 euid=2000
[child] setuid(0)=0 resuid=0/0/2000
uid=0(root) gid=2000(shell) ...
context=u:r:shell:s0
```

- `ids`: `kmem_cache_alloc=219`, `mm_page_alloc=226`, `mm_page_free=224`;
  base `0xffffff7f80000000`; timer site low21 `0xbc860`, cred site `0xb370`.
- Abort reliability: `./atest rb` = **29/30** post-`de_thread` aborts.
- Known-blocked surfaces: `/proc/slabinfo`, slab sysfs, `kallsyms`, BTF,
  `cmdline`, `iomem`, `kptr_restrict`, and tracefs `enable`
  (`enable_event:kmem:<event>` is used instead).

## Layout

```
timer_clean.c   single-file exploit (build target)
README.md       this file
STATUS.md       verified run notes and handoff
reference/      upstream poc.c, uid0.c, exp.c, trace_ids.h
src/            development harnesses (atest, ctest, trace probes, ...)
```

## Credits

- **Rootbeer group:** No Signal (Founder), Eclipse (for making the repos), Jammantech,(Making lantern) boytt8
(Existing)
- `woshigenm/CVE-2026-98260` — original POSIX CPU-timer UAF chain
  (`reference/poc.c`, `reference/uid0.c`, MIT)
- `YuKongA`/`yukonga` — kbuild profiling and tracefs event-probing approach

This port re-derives the 5.10 offsets and replaces static call sites with
runtime trace probes.
