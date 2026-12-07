# Root payload target provenance

The two payloads differ only in three kernel image addresses. Both were read
from the matching vmlinux with NDK r27d `llvm-nm` and confirmed in `llvm-objdump`.
The images are not checked in (they are large and device-derived); the SHA-256
values identify exactly which image produced these numbers.

| Image | Kernel release | SHA-256 |
|---|---|---|
| Quest 3 `q3_vmlinux.elf` | `5.10.252-g6deb404545b9` | `bb1dd2ae2a74601d5be34eaf5d5f0a54007e8edba41e3ff8a8ed9acaf87a0430` |
| Quest 3S `q3s_vmlinux.elf` | `5.10.252-g6deb404545b9` | `b025e47900dab5aeb4fa2b07c68c4f40652e32fb075d6cf80731372b5516c641` |

Both images report the same kernel git revision; only the build and symbol
addresses differ. That is why the payloads share every struct layout and the
primitive but must not share image addresses.

## Symbol extraction

```
$ llvm-nm q3_vmlinux.elf | grep -E ' (do_timer_create|selinux_state|sysctl_perf_event_paranoid)$'
ffffffc0082bc7cc t do_timer_create
ffffffc00a9531d8 T selinux_state
ffffffc00a6fa208 T sysctl_perf_event_paranoid

$ llvm-nm q3s_vmlinux.elf | grep -E ' (do_timer_create|selinux_state|sysctl_perf_event_paranoid)$'
ffffffc0082bc69c t do_timer_create
ffffffc00a9431d8 T selinux_state
ffffffc00a6ea208 T sysctl_perf_event_paranoid
```

The KASLR slide site is the return address of the first `kmem_cache_alloc`
inside `do_timer_create`, i.e. call address + 4:

```
$ llvm-objdump -d --start-address=0xffffffc0082bc72c --stop-address=0xffffffc0082bc734 q3s_vmlinux.elf
ffffffc0082bc72c: 9407f023  bl 0xffffffc0084b87b8 <kmem_cache_alloc>
ffffffc0082bc730: b50001c0  cbnz x0, 0xffffffc0082bc768 <do_timer_create+0xcc>

$ llvm-objdump -d --start-address=0xffffffc0082bc85c --stop-address=0xffffffc0082bc864 q3_vmlinux.elf
ffffffc0082bc85c: 9407f003  bl 0xffffffc0084b8868 <kmem_cache_alloc>
ffffffc0082bc860: ...
```

| Target | `do_timer_create` | Allocation site | `selinux_state` | `sysctl_perf_event_paranoid` | Calibrated incremental |
|---|---|---|---|---|---|
| Quest 3 (`TARGET_EUREKA`) | `0xffffffc0082bc7cc` | `0xffffffc0082bc860` | `0xffffffc00a9531d8` | `0xffffffc00a6fa208` | `53145330026600520` |
| Quest 3S (`TARGET_PANTHER`) | `0xffffffc0082bc69c` | `0xffffffc0082bc730` | `0xffffffc00a9431d8` | `0xffffffc00a6ea208` | `4183210015200610` |

The Quest 3S incremental comes from the panther v2.10 fingerprint
`oculus/panther/panther:14/UP1A.231005.007.A1/4183210015200610:user/...`, which
the port harness used when it generated the panther target header. It is not
embedded in the kernel image, so confirm it with `getprop
ro.build.version.incremental` on a Quest 3S before treating the gate as
hardware-validated.

To re-check a different image, repeat the two commands above and update the
matching `#if` block in `timer_clean.c` plus that target's `TARGET_BUILD`.
