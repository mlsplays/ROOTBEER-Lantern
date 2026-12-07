# Root payload target provenance

The two payloads differ only in three kernel image addresses. Both were read
from the matching vmlinux with NDK r27 `llvm-nm` and confirmed in
`llvm-objdump`. The images are not checked in (they are large and
device-derived); the SHA-256 values identify exactly which image produced these
numbers.

## Verified images

| Image | Device | Kernel release | Source OTA build | SHA-256 |
|---|---|---|---|---|
| `q3_vmlinux.elf` | Quest 3 | `5.10.252-g6deb404545b9` | `53145330026600520` | `bb1dd2ae2a74601d5be34eaf5d5f0a54007e8edba41e3ff8a8ed9acaf87a0430` |
| `q3_5f77_vmlinux.elf` | Quest 3 | `5.10.252-g5f77d6a0d7d3` | `53145330033300520` | `85284cb400f248d56231889d8e314a1c84a74864282c3e9894b95e8ed66331ae` |
| `q3s_vmlinux.elf` | Quest 3S | `5.10.252-g6deb404545b9` | earlier 2.10 build | `b025e47900dab5aeb4fa2b07c68c4f40652e32fb075d6cf80731372b5516c641` |
| `q3s_5f77_vmlinux.elf` | Quest 3S | `5.10.252-g5f77d6a0d7d3` | `4183210021300610` | `7300ac7975211782e6edb47effe59a9dcbbeeadd46231a5bdac68f0a85a00b48` |

The corresponding extracted `kernel.img` hashes:

| Image | SHA-256 |
|---|---|
| Quest 3 `kernel.img` (5f77) | `ef101bf384d605029b464476814f2eba1f316e870f32f2639038d75370ac7859` |
| Quest 3S `kernel.img` (5f77) | `e25ab5b35a844cfd4a8f0262eedb34e8a7da057540525a0f9fc8613b6f4e429f` |

The two kernel releases share every struct layout and the same three image
addresses **per device**; only the OS build changes. That is why one payload
per device covers both and why the gate accepts both releases.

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

The 5f77 images resolve the same symbols to exactly the same addresses:

```
$ llvm-nm q3_5f77_vmlinux.elf | grep -E ' (do_timer_create|selinux_state|sysctl_perf_event_paranoid)$'
ffffffc0082bc7cc t do_timer_create
ffffffc00a9531d8 T selinux_state
ffffffc00a6fa208 T sysctl_perf_event_paranoid

$ llvm-nm q3s_5f77_vmlinux.elf | grep -E ' (do_timer_create|selinux_state|sysctl_perf_event_paranoid)$'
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

| Target | `do_timer_create` | Allocation site | `selinux_state` | `sysctl_perf_event_paranoid` | Accepted kernels | Observed build |
|---|---|---|---|---|---|---|
| Quest 3 (`TARGET_EUREKA`) | `0xffffffc0082bc7cc` | `0xffffffc0082bc860` | `0xffffffc00a9531d8` | `0xffffffc00a6fa208` | `5.10.252-g6deb404545b9`, `5.10.252-g5f77d6a0d7d3` | `53145330026600520` (6deb), `53145330033300520` (5f77) |
| Quest 3S (`TARGET_PANTHER`) | `0xffffffc0082bc69c` | `0xffffffc0082bc730` | `0xffffffc00a9431d8` | `0xffffffc00a6ea208` | `5.10.252-g6deb404545b9`, `5.10.252-g5f77d6a0d7d3` | `4183210021300610` (5f77) |

The OS incremental is not embedded in the kernel image, and several system
builds ship the same kernel. The payload therefore gates on
`ro.product.device` plus `uname -r`, accepts exactly the two calibrated
releases above, and logs the OS build for diagnosis. Any other kernel exits
`KERNEL_MISMATCH` before tracefs.

## How the 5f77 image was obtained

1. Fetch the public OTA/firmware payload for the build above.
2. Extract `boot.img` from the payload (the public payloads were unpacked with
   `payload-dumper-go`).
3. Extract the arm64 kernel from `boot.img` (the image contains `kernel.img`).
4. Reconstruct an ELF for symbol lookup with `vmlinux-to-elf`; the resulting
   `vmlinux` SHA-256 is the value in the first table.
5. Run the `llvm-nm` and `llvm-objdump` commands above.

To re-check a different image, repeat those commands and update the matching
`#if` block in `timer_clean.c` plus that target's `TARGET_BUILD` and
`TARGET_KERNEL`/`TARGET_KERNEL_ALT` values.
