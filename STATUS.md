# STATUS — CVE-2026-98260 on Quest 3

Last verified: 2026-12-06 on a Quest 3 test unit.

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
| Device | `eureka` (Quest 3), test unit |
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
aarch64-linux-android34-clang -static -O2 -o submount tools/submount.c
aarch64-linux-android34-clang -static -O2 -o asuid    tools/asuid.c
aarch64-linux-android34-clang -static -O2 -o fixdir   tools/fixdir.c

adb push timer submount asuid fixdir /data/local/tmp/
adb push magisk/singularity_magisk.sh scripts/session.sh /data/local/tmp/
adb shell chmod 755 /data/local/tmp/timer /data/local/tmp/submount \
  /data/local/tmp/asuid /data/local/tmp/fixdir \
  /data/local/tmp/session.sh /data/local/tmp/singularity_magisk.sh

adb shell /data/local/tmp/timer ids      # optional sanity
adb shell /data/local/tmp/timer verify   # uid 0 (DAC only)
adb shell /data/local/tmp/timer caps     # uid 0 + CAP_SYS_ADMIN + permissive
adb shell /data/local/tmp/timer caps run /data/local/tmp/session.sh  # full Magisk
```

Expect a few retries: an attempt whose exec succeeds is reaped and retried
(`comm=exe status=42`). A real plant shows `comm=yexec`, `free_seen=1`,
`burst hit=1`.

## 2026-12-05 — capability root + Singularity Magisk

- `timer_clean.c caps run <cmd>` now also clears `selinux_state.enforcing`
  (and restores `initialized`) before waking the child, so the payload runs
  permissive in the same session. Plain `cred`/`cred4`/`cred8` still skip it.
- Verified `cred+36` (securebits) cleared and `cap_inheritable`,
  `cap_permitted`, `cap_ambient` all set to the same slab address
  (`X = slab_base + 0x1fe7`). Bit 21 gives `CAP_SYS_ADMIN`; tmpfs mount,
  file create and unmount all succeeded as uid 0.
- The rb_erase value always has its low two bits cleared, so
  `CAP_CHOWN`/`CAP_DAC_OVERRIDE` cannot be granted this way. Root-owned
  paths (`/data/adb`, `/debug_ramdisk`) work; `system`-owned paths (e.g.
  `/data/system/users/0/...`) remain unwritable by design.
- Applied `/data/local/tmp/singularity_magisk.sh` (SL_RESTART_ZYGOTE=0) from
  the capability root: manager `com.singularity.magisk` v30700 installed,
  `magiskd` up (`1db2ceaf:MAGISK:D`), tmpfs mounted at `/debug_ramdisk`,
  `magiskpolicy --live --magisk` applied. No partition or `system` writes.
- That run held one failed-plant zombie, so the exploit parked detached
  (`setsid`, PPid 1). Do not kill it. A reboot clears it and ends the live
  Magisk activation (files under `/data/adb` persist).

## 2026-12-05 — Superuser "changes don't stick" root cause

- Symptom: the manager kept showing an old ALLOW for Lethal Ape
  (`com.SigmaCatStudios.LethalApe`, uid 10150) and would not remember new
  grants for Root Checker (`com.joeykrim.rootcheck`, uid 10176) or the
  Singularity app (`com.lumi.singularity`, uid 10175).
- The daemon log (`/cache/magisk.log`, read as root) showed
  `sqlite3: attempt to write a readonly database` during `post-fs-data`
  and `boot-complete`, and `/data/adb/magisk.db` was mode `0000`
  (`---------- root root`).
- `magiskd` was launched from the exploit's capability root. On exec the
  kernel computes `pP' = pBset | pInheritable`; the primitive's target `X`
  carries `CAP_DAC_READ_SEARCH` (bit 2) but its low two bits are always
  cleared, so it never carries `CAP_DAC_OVERRIDE` (bit 1). A uid-0 daemon
  can read the `0000` DB but cannot open it read-write, so every policy
  write returned `SQLITE_READONLY`. Reads (SELECT) still worked, which is
  why the stale Lethal Ape row stayed visible and looked "sticky".
- Manager detection itself is correct: the log shows
  `su: request from uid=[10162]` followed by `su: waiting child` (silent
  manager allow), and `/data/user_de/0/com.singularity.magisk` resolves to
  10162. The `lchown ... EPERM` and `mknod ... EPERM` lines are expected
  from the reduced bounding set and are non-fatal.
- Repair: `chmod 600 /data/adb/magisk.db` (and any `-journal`/`-wal`/
  `-shm`), restart `magiskd` (a root `magisk --sqlite` autostarts it), then
  write the policies through the daemon's own SQL interface so the change
  is committed by `magiskd` itself.

## 2026-12-05 — final Superuser verification (after reboot + payload rerun)

Rebooted twice while testing the experimental `rchild` write (see below), then
re-ran the proven `timer_v12 caps` path and `/data/local/tmp/singularity_magisk.sh`.
Final on-device state:

```
getenforce = Permissive
magiskd pid=6851  Uid=0 0 0 0
  CapInh/Prm/Eff/Amb = 0xffffff87b76cffe4   (bits 18/19/21, bits 0/1 clear)
  CapBnd = 0x00000000000000c0
/data/adb/magisk.db mode 0600
policies: 10175|2  (com.lumi.singularity)
          10176|2  (com.joeykrim.rootcheck)
settings: zygisk=0  mnt_ns=0  bootloop=0
root-child su        rc=0
root-child su -M     rc=0
manager 10162 su     rc=0
Root Checker 10176   rc=0
Singularity 10175    rc=0
```

There is no `10150` (Lethal Ape) row; the stale entry was a DB/UI artifact.
The manager was force-stopped so it reloads the policy list.

~~Remaining limitation~~ **RESOLVED 2026-12-05 (see "su injection" below):**
`adb shell su` (uid 2000), the manager and apps all work now. The old failure
was not a capability problem in the end: the daemon requires the su client's
`/proc/<pid>/exe` to be the **same dev+inode as magiskd's own executable**
(`is_client()` in `core/daemon.rs`), and a *copy* of `magisk64` fails that
check. Binding the exact inode in as `/system/bin/su` fixes all app UIDs.

### `rchild` experiment — rejected

The rb_erase primitive's normal left-only store clears the low two bits of
`X`, so `CAP_CHOWN`/`CAP_DAC_OVERRIDE` cannot be added. A variant that placed
the target in the forged node's `rb_right` and used rb_erase's first branch
(raw `child->__rb_parent_color = pc`) was implemented and tested twice. Both
runs panicked the kernel immediately after `plant6 burst hit=1`, before the
child was reaped, and the headset rebooted. `/sys/fs/pstore` was empty after
reboot, so no oops text was available. The mode is now refused in
`timer_clean.c` (`rchild`) and the proven left-only build (`timer_v12`) is the
one to use. Do not retry it without a way to keep `rb_leftmost` valid.

## 2026-12-05 — app-UID `su` fixed: bind the magisk64 inode, not a copy

Apps were denied with `Accessed denied` / SIGTRAP rc=133 even with a valid
ALLOW row. Reading `native/src/core/daemon.rs` showed why: for a non-root
caller, `is_client()` requires `/proc/<pid>/exe` to have the **same st_dev and
st_ino** as magiskd's own executable. `/system/bin/su` was a *copy*, so it was
rejected before the policy DB was consulted.

Fix (runtime only, no partition writes):

1. Build a tmpfs mirror of `/system/bin` at `/dev/suclone`, recursively
   bind-mounting each original entry and recreating symlinks (`submount.c`).
2. Create `/dev/suclone/su` and **bind-mount `/debug_ramdisk/magisk64` onto
   it**, so it is literally the same inode (`dev=75 ino=2`).
3. `MS_BIND|MS_REC` the mirror onto `/system/bin` in init's namespace;
   propagation (`shared:1` -> `master:1`) reaches zygote and every running
   app namespace.

Verified after the fix:

```
magiskd_exe /debug_ramdisk/magisk64  dev=75 ino=2
/system/bin/su                       dev=75 ino=2   regular root:root 0755
/system/bin entries=401  (original 400 + su)
init ns:      su --version -> 1db2ceaf:MAGISKSU ; su -c id -> uid=0
zygote ns:    su -c id -> uid=0
app ns 10175 (Singularity):   su -c "id -u" -> 0
app ns 10176 (Root Checker):  su -c "id -u" -> 0
app ns 10162 (manager):       su -c "id -u" -> 0
magisk.log:   su: request from uid=[10175] ... rc=0
Root Checker's exact algorithm (ls -l + reject symlink + require root +
              su --version) passes in its own namespace.
```

Rollback: `/debug_ramdisk/su -c "/data/local/tmp/submount rollback /dev/suclone"`
(unmounts `/system/bin`; a reboot also clears it). The original `/system/bin`
(dm-14, `ro`) is never written.

## Partition-write guard

`singularity_magisk.sh` now refuses to run if any system partition is mounted
`rw` (`assert_partitions_ro`). This device is system-as-root, so it checks `/`
(dm-14) as well as `/system`, `/system_ext`, `/vendor`, `/product`, `/odm`,
`/oem`, the two dlkms, `/system_dlkm` and the `my_*` partitions. Verified both
ways: a synthetic `rw` root is rejected, real mounts pass. The only `/system`
entry the workflow changes is the non-persistent `/system/bin` bind mount.
`/data/system/...` (PackageManager state) is the data partition, not a system
partition.

## Known limitations

- `caps run` is uid 0 with `CAP_SYS_ADMIN` (and other address-derived bits),
  but the primitive's low two bits are always clear, so it has no
  `CAP_CHOWN`/`CAP_DAC_OVERRIDE`. It is highly privileged but not
  unrestricted. MagiskSU still works because the su client is the exact
  `magisk64` inode (see the inode section), and per-app policy rows are seeded
  through the daemon's SQL interface.
- `/proc/slabinfo`, slab sysfs, kallsyms, BTF, cmdline, `iomem` and
  `kptr_restrict` are unavailable. Event IDs and geometry are trace-derived.
- On a failed plant the zombie must not be reaped (that would run the stale
  timer erase against un-reclaimed memory). Reboot instead.
- `tracefs` `enable` is denied, but `enable_event:kmem:<event>` triggers
  work and are used instead.

## Files

| File | Purpose |
|------|---------|
| `timer_clean.c` | final single-file exploit (uid 0 + caps + permissive) |
| `bin/timer` | exact device-verified left-only binary (formerly `timer_v12`) |
| `bin/submount`, `bin/asuid`, `bin/fixdir` | device-verified runtime helpers |
| `tools/submount.c` | tmpfs `/system/bin` mirror + inode-bound `su` (`build`/`buildonly`/`rollback`) |
| `tools/asuid.c` | drop to an app UID and exec a command |
| `tools/fixdir.c` | chmod `/data/local/tmp` via temporary `fsuid=2000` |
| `tools/rb_daemon.c` | uid-0 AF_UNIX command daemon (fallback when Magisk cannot run; peer-checked uid 0/2000) |
| `tools/rb_su.c` | client for `rb_daemon` (`-c` compatible; stdout/stderr + exit status) |
| `scripts/session.sh` | one-shot: payload + mirror + namespace verification |
| `scripts/verify.sh` | read-only status check (su, inodes, partitions, app UIDs) |
| `magisk/singularity_magisk.sh` | Magisk payload, DB self-heal, `mnt_ns=0`, partition guard |
| `build.sh`, `build.ps1` | build exploit + helpers with the NDK |
| `README.md` | user-facing writeup and usage |

## Universality on a clean headset

- `/data/adb` is not guaranteed to exist. The root shell has `CAP_SETUID`
  (bit 7) but the normal plant clears the rb_node colour bits, so
  `CAP_CHOWN`/`CAP_DAC_OVERRIDE` (bits 0/1) are absent. `session.sh`
  therefore creates `/data/adb` as the `/data` owner (uid 1000) with mode
  `0773`, after which the uid-0 payload creates root-owned children inside it.
- If Magisk still cannot bootstrap, `rb_daemon` exposes a peer-checked
  (`SO_PEERCRED`, uid 0/2000) command socket at
  `/data/local/tmp/rootbeer_daemon.sock`; `rb_su` is the `su -c`-compatible
  client. It is a last-resort backend, not a replacement for Magisk's
  per-app prompt UI.
| `STATUS.md` | this verification record |
| `reference/` | upstream `poc.c`, `uid0.c`, `exp.c`, `trace_ids.h` |
| `src/` | development harnesses (`atest`, `ctest`, ...) kept for reference |

## 2026-12-06 on-device verification (Quest 3, HorizonOS 2.10.0)

- Clean-boot root session: oot_backend=magisk, su -c 'id -u' = 0,
  SELinux permissive, magiskd running from /debug_ramdisk.
- Manager fix verified: PATH contains /system/bin/su and /system/bin/magisk;
  no PATH directory has an su binary without magisk, so the manager no longer
  reports a foreign su. magisk -v -> `1db2ceaf:MAGISK:D`, --path ->
  `/debug_ramdisk`.
- Modules verified with a temporary module carrying
  `system/etc/rootbeer_probe.txt`: after a clean boot the file appeared in
  /system/etc with the module's content (magic mount works), and the rainbow
  module's service.sh ran at boot.
- Zygisk remains opt-in (settings.zygisk). Runtime rooting cannot persist
  `ro.dalvik.vm.native.bridge` (Android's property service rewrites direct
  modifications), so the payload no longer auto-enables Zygisk or restarts
  zygote just because a Zygisk module exists. Toggling it in Magisk still gets
  the loader injected, but a real boot-time hook is required for reliable
  Zygisk across boots.
- Release artifact (signed, not debuggable, 10 payload assets):
  `dist/Rootbeer-1.0-release.apk`
  SHA-256 `BB61541E083BDC2969C45978A765D9C3A01650651E8C807755F6439F5E62D141`
  certificate SHA-256 `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.

## 2026-12-06 root-apps screen + LED permission fix

- New **Root apps** screen in the app (`ui/AppsScreen.kt`): lists all 68
  installed user apps with icon, label, package and uid; searchable by name,
  package or uid; per-app Allow / Ask / Deny writes Magisk's `policies` table
  through `su -c 'magisk --sqlite ...'`. Verified on device: 68 apps loaded,
  3 existing policies read, `INSERT OR REPLACE` and `DELETE` round-trip.
  Reachable from the top bar and from a card on the root screen.
- **LED fix**: `/sys/class/leds/{red,green,blue}/brightness` is
  `system:system 0640`. The exploit lands uid 0 with `CAP_SETUID`/`CAP_SETGID`
  but **not** `CAP_DAC_OVERRIDE` (the plant clears those capability bits), so
  the Rainbow LED module and Singularity's own `rgb_led.sh` both silently
  failed every write and the LEDs stayed frozen. `session.sh` now drops to
  uid 1000 (the file owner) via `/system/bin/su 1000` and sets the three
  attributes to 0666 after a successful Magisk backend. Verified live:
  0640 freezes the LEDs, 0666 lets the running scripts cycle them again.
  Note: two writers (the `rainbow` module and an LED app) will fight, so keep
  only one enabled.

## 2026-12-06 Magisk Superuser list seeded with every app

- **Symptom**: opening LiveBoot (uid 10175) produced no su prompt, and
  Magisk's Superuser tab showed only the 3 apps that already had policy rows.
- **Root cause**: magiskd prompts by launching the manager and then blocking on
  a `su_request_<pid>` FIFO for up to 70 s. On this VR headset the prompt never
  renders (the `am start` lands on `MainActivity`, the request activity is not
  shown, and the FIFO is never answered), so the app's `su` call times out and
  retries. Every app without a policy row therefore hangs on its first `su`
  call. The Superuser *screen* (`SuperuserViewModel`) is a normal 2D panel and
  works.
- **Fix**: `session.sh` now seeds Magisk's `policies` table after a successful
  Magisk backend. It sets the manager and Rootbeer to Allow (`policy=2`) and
  every other third-party app to Deny (`policy=1`) with a single batched
  `magisk64 --sqlite` call. Existing rows are preserved (`INSERT OR IGNORE`),
  so apps the user already allowed/denied are not overwritten.
- The user grants root from **Magisk → Superuser**, not from Rootbeer. Deny is
  the safe default because "Ask" is the broken prompt path. Toggling an app to
  Allow in Magisk takes effect immediately; magiskd re-reads the table per
  request.
- Verified on device: 56 policy rows after seeding; `uid=2000` resolves to
  `com.android.shell` so the Superuser screen does not prune it; the
  `policies` table has `PRIMARY KEY(uid)`, so `INSERT OR IGNORE` dedupes;
  `asuid 10175 su -c 'id -u'` returns 0 after Allow.
- Rootbeer's own **Root apps** screen remains as a convenience (bulk search),
  but it writes the same table, so both views stay in sync.
- Verified on device by running the exact seeding block standalone:
  57 statements, no duplicate rows, 50 Deny + 8 Allow, idempotent on re-run.
- The old unanswered requests (LiveBoot pid 979/2608/31545/32213) kept magiskd
  spawning `am start` retries. Restarting magiskd (`kill -9` + `magisk64
  --daemon`) cleared them; afterwards `ps` shows zero `am.Am` processes, CPU is
  idle, and `su -c id` still returns uid 0. No reboot needed.
- Release artifact rebuilt (signed, not debuggable, 10 payload assets):
  `dist/Rootbeer-1.0-release.apk`
  SHA-256 `AD1F349117D38EA05E33AB181FD5E4A96B3E2FECB8572FD4703239842660EE80`
  certificate SHA-256 `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.

## 2026-12-06 V1.1 — timer push, daemon fallback, in-app OTA

### `timer` push failure was ETXTBSY, not the network

- **Symptom**: the log stops at `Push timer (4.7 MB) [10/10]`, then the session
  fails. Earlier payload files (2 MB each) push fine; `timer` is the largest and
  the only file that is *executed*.
- **Root cause**: the push wrote straight to the final path
  (`head -c <size> > /data/local/tmp/timer`). A `timer` from a previous run is
  deliberately left parked (holding a failed-plant zombie), so the path is a
  running executable. Opening it for write returns `ETXTBSY`
  (`sh: can't create ...: Text file busy`). The old retry deleted the path with
  `rm -f`, but the first attempt still stalled on the streamed 4.7 MB write, so
  the retry budget could be consumed before a clean second push.
- **Fix**: `AdbController.push()` now streams to `<path>.part`, verifies the
  byte count, then `mv -f`s it over the target. `rename(2)` replaces the
  directory entry atomically; a parked process keeps its old inode and is never
  killed or corrupted. Retries increased to 3 with a short backoff, and the
  final error now names the resulting size/rename failure.
- Verified on device: direct overwrite of a running binary gives
  `Text file busy`; the temp+rename path yields the correct final size and the
  running process still answers on its socket afterwards.

### Fallback daemon now works without `CAP_DAC_OVERRIDE`

- **Symptom**: Quest 3S reports `magiskd='none'`, SELinux enforcing,
  `/system/bin/su` missing, and "the fallback daemon did not answer".
- **Root cause**: the uid-0 child has `CAP_SETUID`/`CAP_SETGID`/`CAP_FOWNER`
  but no `CAP_DAC_OVERRIDE` and no `CAP_CHOWN`. `/data/local/tmp` is
  `0771 shell:shell`, so uid 0 falls into the "other" class and cannot create
  the socket there unless the app widened the directory first. If widening is
  refused, the daemon had nowhere to bind.
- **Fix**: the app pre-creates `/data/local/tmp/rb` as a `0777` directory before
  launching (a uid-0 process can write there through the "other" bit with no
  capability at all). `rb_daemon` and `rb_su` now walk
  `$RB_SOCK`, `/data/local/tmp/rootbeer_daemon.sock`,
  `/data/local/tmp/rb/rootbeer_daemon.sock`, then
  `/dev/rootbeer_daemon.sock`; `session.sh` picks a writable directory in the
  same order and logs `daemon_sock=`, the daemon's bind errors, `ls` of the
  binary/socket paths, and `pidof rb_daemon` when the poll fails.
- Verified on device: with `/data/local/tmp` forced to `0555`, the daemon binds
  `rb/rootbeer_daemon.sock`, `rb_su` discovers it and returns the command
  output; with the normal mode it binds the default socket. Both paths return
  rc 0.
- `session.sh` now starts the daemon unconditionally as a **hot spare**, even
  when Magisk's su answers. `FALLBACK` stays `magisk` (so policy seeding and LED
  fixes still run), but if magiskd dies after the session the app still finds
  the uid-0 backend through `rb_su`. Verified on device: the spare starts,
  binds its socket, and coexists with a working Magisk `su -c id -u` → 0.
- `rb_daemon`/`rb_su` rebuilt with NDK r28 for arm64/API 34 and re-pushed as
  payload assets.
- The app now copies the session's `daemon_sock=` / `daemon_spare=` /
  `root_backend=` lines into the visible log and appends them to the
  "Root did not come up" message. A Quest 3S failure therefore names the socket
  it tried and whether the spare started, without needing to pull
  `/data/local/tmp/session.log`.

### In-app OTA updater (V1.1)

- New `update/Updater.kt`: reads
  `https://api.github.com/repos/mlsplays/ROOTBEER-Lantern/releases/latest`,
  compares the release tag/name to `versionName` numerically (so `1.10` >
  `1.9`), downloads the `.apk` asset to `cache/updates/`, checks the package
  name, and hands it to Android's installer through a `FileProvider`.
- Runs automatically on every app open and from **Settings → Updates → Check
  for updates**. The root screen shows an update card only when a download or
  install is actionable. Download progress, retry, and the GitHub release page
  are all in-app.
- `REQUEST_INSTALL_PACKAGES` is declared; when Android has not granted
  "install unknown apps", the app opens that settings page and the user retries
  Install. The platform still enforces the release signing key, so an APK
  signed by a different key cannot replace the app.
- Manifest provider authority: `com.rootbeergroup.rootbeer.updates`
  (`@xml/file_paths`, `cache/updates/`).
- `versionCode 2`, `versionName "1.1"`; the root log and About card read the
  version from the package manager.
- Verified on device: before publication the debug build logged
  `RootbeerUpdate: latest=1.0.0 current=1.1 apk=true`; after the `1.1` release
  was published it logs `latest=1.1 current=1.1 apk=true`, so the installed
  V1.1 is correctly considered up to date.
- Full OTA download/install path verified on the headset with a temporary
  debug-only broadcast hook and a debug build reporting `versionName 1.0`:
  - check produced `latest=1.1 current=1.0 apk=true` (`Available`);
  - download wrote `cache/updates/Rootbeer-1.1.apk` with exactly 70,661,081
    bytes, matching the release asset size, and logged
    `RootbeerUpdate: downloaded V1.1 (70661081 bytes)` (`Ready`);
  - install launched Android's package installer with the FileProvider URI
    (`content://com.rootbeergroup.rootbeer.updates/...`):
    `InstallStaging` → `PackageInstallerActivity` was displayed. Because that
    test build was debug-signed, confirming would fail the signature check, as
    designed; the install handoff itself is correct.
  - the temporary broadcast hook, the fake `1.0` version, the unknown-sources
    app-op grant, and the downloaded cache file were all reverted afterwards;
    the headset is back on debug `V1.1` reporting `latest=1.1`.
- Note: OTA only works between builds signed with the release key. The test
  headset currently has a debug-signed install, so `adb install -r` of the
  release correctly fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`; uninstall
  the debug build once before sideloading the release.

### V1.1 artifact

- `dist/Rootbeer-1.1-release.apk` (signed, not debuggable, 10 payload assets,
  `versionCode 2`, `versionName 1.1`)
- SHA-256 `0EC5464343434FD7B53D90945C7F176322C01EBFD8C4DC22CFBF30B98F9C89F9`
- certificate SHA-256 `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`
- Payload asset hashes: `rb_daemon 4D9E3F7D8ACAC53D…`,
  `rb_su CB609C7E040A10CD…` (SHA-256 prefixes).
- Published as GitHub release `1.1` with `Rootbeer-1.1-release.apk` attached:
  <https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.1>
- Verified through the public API: `releases/latest` returns tag `1.1`, the
  asset is `uploaded`, its GitHub digest is
  `sha256:0ec5464343434fd7b53d90945c7f176322c01ebfd8c4dc22cfbf30b98f9c89f9`
  (matching the local file), and a ranged fetch returns HTTP 206 with a `PK`
  header. Older installs see the release on the next app open.
- The same repository briefly gained a separate `1.01` release pointing at the
  *old* 1.0 APK (digest `AD1F3491…`). It is left in place, but `1.1` and `1.01`
  compare equal numerically and V1.1 was published later, so it is the
  `latest` release and the updater selects the V1.1 asset.

## 2026-12-06 V1.11 - soft reboot keeps root

V1.11 fixes the failure where a Soft reboot left the app showing
`Root did not come up`, `magiskd='none'`, or "the fallback daemon did not
answer", and stops a stale `/system/bin` mirror from reporting false success.

### Payload order: uid-0 daemon first, Magisk second

- `session.sh` now starts the uid-0 daemon and proves it answers *before* any
  Magisk bootstrap, mirror build, or zygote restart. The daemon is kept as a
  hot spare for the rest of the boot, so a later `magiskd` crash still leaves a
  working root path.
- `rb_daemon`/`rb_su` prefer the Linux abstract socket `@rootbeer_daemon`, then
  the filesystem sockets. The abstract name has no directory permissions or
  SELinux label on disk, so it survives `/data/local/tmp` being `0555` and
  avoids the "did not answer" path on enforcing builds.
- Magisk bootstrap is skipped when SELinux is enforcing and `/data/adb` is not
  writable, instead of failing the whole session.
- A detached guard (`/data/local/tmp/rootbeer_daemon_guard.sh`) polls for the
  daemon after a soft reboot or an `adbd` crash and re-arms it if it is gone.
- The mirror is built under `/data/local/tmp/suclone`; only a writable clone
  directory is used. Nothing writes a system partition or block device.

### Mirror health is now a real end-to-end check

- `su --version` exits 0 even when `magiskd` is dead, so it was removed as the
  health signal. A mirror is only considered active when **all** of these hold:
  - `magiskd` is alive;
  - `/system/bin/magisk` is the same device:inode as
    `/proc/<magiskd>/exe` (a previous tmpfs leaves an older `magisk64` behind,
    and Magisk's `is_client()` then rejects the app even though root `su`
    works);
  - `su -c 'id -u'` actually prints `0`.
- Stale `/system/bin` tmpfs layers are detached before a rebuild, but only when
  `magiskd` is not answering, so a live Magisk mount is never torn down.
- `session.sh` now also drops to the installed app's uid (`asuid`) and runs
  `su -c 'id -u'`, so the exact caller path the UI uses is verified before the
  app reports success.
- Verified on device after the change: the stale layer was detected as
  `/system/bin/magisk=1048597:2` vs `magiskd=80:2`; the rebuild produced
  `mirror: total=400 reg=181 dir=3 lnk=216`, `MOUNTED /system/bin entries=405`,
  `app_uid_su=0`, and `rb_su` (app uid `10204`) returned `0`. Before the fix
  the same app-uid call failed with `Accessed denied` / `Trap` (rc 133).

### Soft reboot is safe to use again

- `setprop ctl.restart zygote` was run on the test Quest 3. `adbd` stopped
  answering for about two minutes (the USB ADB interface stayed enumerated),
  then returned without a full reboot. Uptime stayed continuous.
- After it returned: `getprop sys.boot_completed=1`, `magiskd` alive,
  `/system/bin/su -c 'id -u'` → `0`, `/data/local/tmp/rb_su -c 'id -u'` → `0`,
  and the hot-spare daemon was still running. Root survived the soft reboot.
- `RootSession.kt` now waits up to 48 × 4 s (~3 min) for ADB after a soft
  reboot instead of 12 × 3 s (36 s), and every fifth poll forces a fresh
  transport (`AdbController.connect(force = true)`) because libadb keeps
  reporting "connected" while `adbd` is restarting. The progress line shows the
  elapsed wait.

### Auto-connect and update check on launch

- `MainActivity` now calls `AdbController.connect()` when the activity is
  created, and again whenever the auto-connect switch is turned on. The paired
  key is reused; if pairing is missing the state still updates and the card
  asks for the code. On the next frame the root card shows the live ADB state
  and, when connected, runs the cheap `checkRootStatus()` probe, so a rooted
  boot appears without tapping Connect.
- `AppSettings.autoConnect` now defaults to `true`. Existing installs had the
  old `false` default persisted, so a one-time preference migration flips it
  on; a later manual opt-out is still respected.
- Verified on device after `am force-stop` + relaunch with no taps:
  `ADB identity ready` → `Connecting via mDNS/loopback:5555` →
  `ADB connected … as uid 2000` → `Root is already active for this boot ·
  magiskd 7118 · Permissive`.
- The OTA check already compares versions numerically, but its automatic result
  was hidden unless an update was actionable. The root screen now shows
  `Checking`, `Up to date`, and `Error` states as well.
- `Updater` now falls back to `/releases?per_page=30` when `/releases/latest`
  is missing an APK or lags behind, picks the highest published version with an
  APK, ignores drafts/prereleases, and logs
  `check: latest=… current=… newer=… apk=…`.
- Verified end-to-end by temporarily installing a `versionName 1.10` build over
  the release: the log read
  `check: latest=1.11 current=1.10 newer=true apk=true`, i.e. a higher release
  version is detected. The final `1.11` build was reinstalled afterwards and
  logged `latest=1.11 current=1.11 newer=false`.

### V1.11 artifact

- `versionCode 3`, `versionName "1.11"`; the About card and root log read the
  installed package version.
- Payload asset SHA-256:
  - `session.sh` `BAB8C4F5E675E4F68C177897ECF747238B33D2AEF33C25A2E9B300A79726134F`
  - `rb_daemon` `FEA8B579CBCBCD86E76EB482A62D1FFC2252B64B6EB9E03307497F419CB00C06`
  - `rb_su` `F4C2C6F8C2B1EE21E1F8E4DCA44637F281742F982A8C90B98238300AE882F8E7`
- `dist/Rootbeer-1.11-release.apk` (signed, not debuggable, `versionCode 3`,
  `versionName 1.11`, 70,678,769 bytes),
  SHA-256 `66E783F31CFE4AA67AEC1D2BEA20345248AADBDC1872E4850E07647F03E01119`,
  certificate SHA-256 `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.
- Published as GitHub release `1.11` with `Rootbeer-1.11-release.apk` attached:
  <https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.11>
- The asset was replaced in place (same tag and version) after the auto-connect
  and update-visibility changes. Verified through the public API:
  `releases/latest` returns tag `1.11`, the asset is `uploaded`, and its GitHub
  digest is
  `sha256:66e783f31cfe4aa67aec1d2bea20345248aadbdc1872e4850e07647f03e01119`
  (matching the local file).
- Because the version did not change, an already-installed `1.11` cannot OTA to
  this replacement; install it once with `adb install -r` (or from the release
  page). Later version bumps update normally.
- Known gap: the Quest 3S `q3s_*` DirtyFrag targets in the research tree are
  not bundled in V1.11. The device chooser was deferred so this release keeps
  the verified CVE-2026-98260 path only; it must not run the Q3S method on a
  Quest 3.

## 2026-12-07 V1.12 - Quest 3 / 3S, build gate, kernel limiter, silent OTA

### Two device payloads, one app

- `timer_clean.c` now builds two binaries from the same source:
  `-DTARGET_EUREKA` -> `Lantern-3` and `-DTARGET_PANTHER` -> `Lantern-3s`.
  Only the selected model's binary is pushed, under `/data/local/tmp/timer`;
  the other never reaches the headset. The app no longer ships a generic
  `timer` asset, so an alphabetical asset push can no longer overwrite the
  selected model with the Quest 3 build.
- A required Quest 3 / Quest 3S switch sits directly above the Root button.
  The selection persists in `SettingsStore` and defaults from
  `ro.product.device` (`Build.DEVICE`). Root is disabled when the selection
  does not match the headset, and the payload repeats the full-tag check
  (`eureka` = Quest 3, `panther` = Quest 3S) before it touches tracefs.
  Selecting Quest 3S therefore can never run the 3S method on a Quest 3.

### Build gate without ADB

- The app reads `Build.VERSION.INCREMENTAL` (the value of
  `ro.build.version.incremental`) before offering Root:
  - Quest 3 (`eureka`): `<= 53145330020900520` is refused.
  - Quest 3S (`panther`): `<= 4183210015200609` is refused; the oldest
    calibrated 3S build is `4183210015200610`.
  The Quest 3 threshold cannot be applied to the 3S: every 3S incremental is
  an order of magnitude smaller, so it would block the entire model.
- A non-Meta device, an unknown `ro.product.device`, an unreadable
  incremental, or a too-old build all produce the same failure text:
  "Rootbeer's exploit is unsupported for too old an update." The payload
  enforces the same floor with exit code 5, so bypassing the UI does not
  bypass the check.

### Kernel limiter instead of a kernel refusal

- The old exact kernel-name refusal is gone. Any kernel is allowed, but an
  uncalibrated kernel is not used silently: the root screen shows a warning
  and requires an explicit confirmation. Only then does the app launch the
  payload with `RB_ACCEPT_UNVERIFIED_KERNEL=1`; the payload returns exit code
  6 otherwise. The calibrated 2.10 kernels
  (`5.10.252-g6deb404545b9`, `5.10.252-g5f77d6a0d7d3`) skip the warning.
  The build gate remains the primary check for old images.

### OTA: same key, no installer prompt when root answers

- Download verification now compares the SHA-256 of the APK's current signer
  certificates with the installed package before installing, in addition to
  the package-name check. Android still enforces the signature; the app now
  fails with a clear message before showing the installer.
- When a root backend is available, the update is installed silently through
  the app's ADB connection (required for Root anyway). The APK is pushed to
  `/data/local/tmp`, `pm install -r -d --user 0` runs detached with `setsid`,
  and the exit status is polled from a file. Backend order is the prompt-free
  Rootbeer daemon (`rb_su`) then Magisk `su`; a backend that does not answer
  `id -u` as 0 is skipped. A stale `su` mirror is never probed while magiskd
  is dead, and `/system/bin/su` is never touched when `rb_su` already answers.
- Without a working root backend the update falls back to Android's package
  installer and its confirmation prompt. The UI reports the silent-install
  error so the fallback is not mysterious.
- The release check still uses `/releases/latest`, with the
  `/releases?per_page=30` fallback, and only accepts tags newer than the
  installed `versionName`.

### V1.12 artifact

- `versionCode 4`, `versionName "1.12"`; built from the same release keystore
  (the local release keystore, never committed).
- `dist/Rootbeer-1.12-release.apk` (signed, not debuggable, 70,606,944 bytes),
  SHA-256 `6D2F6E1F56061DAF8AD5CFCF119FB53F60C6735FDA8CAA5BFAAF47A8EB370B9B`,
  certificate SHA-256
  `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.
- Payload SHA-256:
  - `Lantern-3` `97A0A50804A9525ACE5FF1730FD15C54494225AA4CAB048D5CE2459426EB4E46`
  - `Lantern-3s` `60E0A8DA36EAF189A7D2644F5ACBE04DED0F111586A42200DA5BA51CA4B4733B`
  - `rb_daemon` `AA2DE4222DF8448CB356B2944CC3049391020F235BE9475F7ED1F010834E8B00`
  - `rb_su` `36CFBC196E7CDFAAF12E28BBFEA6B3DAFE58AFA5881B9898B486815E42D27B9D`
- On-device checks: the Quest 3 (build `53145330033300520`, kernel
  `5.10.252-g5f77d6a0d7d3`) passes the gate, `ids` identifies the timer/cred
  slabs, and a full `caps run session.sh` reaches uid 0. In a Magisk-failed
  boot the session used `root_backend=daemon` and `rb_su -c 'id -u'`
  returned 0; the detached `pm install` command returned `Success`.
- Known boundary: a sideloaded collaborator 1.28 build reports a higher
  `versionName`, so OTA correctly does not offer this 1.12 downgrade. Users on
  the published 1.11 channel update normally.

### V1.12 publication

- Committed on `release/1.12` (`58bbd82`, tag `1.12`) and published:
  <https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.12>.
- GitHub reports the asset as `Rootbeer-1.12-release.apk`, 70,606,944 bytes,
  digest `sha256:6d2f6e1f56061daf8ad5cfcf119fb53f60c6735fda8caa5bfaaf47a8eb370b9b`,
  matching the locally built APK. `/releases/latest` returns `1.12`, and the
  installed app logs `latest=1.12 current=1.12 newer=false`.
- Silent-install command verified on the Quest 3 after re-running the payload:
  the detached `rb_su -c "/system/bin/pm install -r -d --user 0 ..."` returned
  `Success` with exit 0 and updated the installed package timestamp. This is
  the exact command `RootInstaller` sends over the app's ADB connection.
- `dist/` is a local artifact directory and is not committed; the APK lives on
  the release page.

## 2026-12-07 V1.12.1 - new Home/Mods/Root/Tools UI, Frida tools, patched-build block

### New UI

- The single scrolling screen is now four bottom tabs:
  - **Home** - device/build/kernel card, root status, backend and update state.
  - **Mods** - mod list from `ModManager` with install/uninstall and backups.
  - **Root** - the 1.12 root flow unchanged (Quest 3/3S selector, kernel
    acknowledgement, payload run, log), plus **Root apps** (`AppsScreen`) for
    the per-app su policy. The tab is disabled until wireless ADB connects and
    the quick tile shows a snackbar instead of starting half a session.
  - **Tools** - activity log plus the Frida card; Settings stays in the
    top-bar sub-screen so the tab bar stays at four.
- Screens and components are adapted from the collaborator's newer menu on
  `main` (`HomeScreen`, `ModsScreen`, `V120Components`, `Dest`) but wired to
  the 1.12 `RootSession`/`AdbController`/`SettingsStore` APIs. The
  1.20-only tabs (Rooty/AI/Dev) are not carried over.

### Frida server (Tools)

- `FridaManager` resolves the latest release through the GitHub API, then
  downloads the matching `frida-server-<ver>-android-<abi>.xz` asset.
- Verification: the GitHub asset `digest` when published, the decompressed
  SHA-256 against a pinned/derived value, the ELF `e_machine`/ABI, and the
  SHA-256 of the copy on the device. XZ decompression runs on the phone
  (`org.tukaani:xz:1.10`), not on the headset.
- Installs to `/data/local/tmp/frida-server` (0777) and starts it through the
  root backend, exporting the device's `BOOTCLASSPATH`,
  `DEX2OATBOOTCLASSPATH`, `ANDROID_*` and `SYSTEMSERVERCLASSPATH` because the
  Rootbeer daemon starts with a sanitised environment and ART aborts without
  them.
- Start / Stop / Uninstall / Reinstall are wired end-to-end. Reinstall stops a
  running server before pushing (replacing a mapped executable hits ETXTBSY).
  Because the payload can land uid 0 **without** `CAP_DAC_OVERRIDE`, the shell
  user pre-creates the log/backend files and unlinks them on uninstall; the
  root child only has to write.
- On-device self-test (Quest 3, build `53145330033300520`, daemon backend):
  install `Success(/data/local/tmp/frida-server (arm64) sha256 7462527d�)`,
  start `FridaLaunch(ok=true, pid=14538, uid=0, privileged=true)` with
  `CapEff=ffffff88aaad3fe4` (bit 19 = `CAP_SYS_PTRACE`), stop `stopped`,
  reinstall `Success`, start again (pid 14816), then uninstall reports the
  binary gone. Start launches the script detached and polls `/proc` for the
  pid: the daemon keeps the adb client attached while the server lives, so the
  old code reported `did not start` even though the server was listening.
  `frida-server` logs `Using CollectorTypeCC GC` and both APEX ICU files, so
  the ART environment is complete.

### Patched-build gate

- `DeviceGate` gained `maxIncrementalExclusive`. For Quest 3 the ceiling is
  HorizonOS `5314533.3470.520` (`53145330347000520`), which is fully patched
  against CVE-2026-98260: the pre-flight now refuses it with "fully patched"
  instead of running a payload that cannot plant. Builds between the existing
  floor (`53145330020900520`) and that ceiling still run.
- Quest 3S has no reported fully-patched build yet, so its ceiling stays
  `null`; the floor still applies.

### V1.12.1 artifact

- `versionCode 5`, `versionName "1.12.1"`, same release keystore.
- OTA keeps using `/releases/latest`, so installed 1.12 sees 1.12.1 as an
  update once the tag is published.

### V1.12.1 publication

- Committed on `release/1.12` (`d18f3ac`) and tagged `1.12.1`; published:
  <https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.12.1>.
- Asset `Rootbeer-1.12.1-release.apk`, 71,098,584 bytes, digest
  `sha256:6338697ec8d77655ec3bc92134544611a30364af9a2599ad3fe3f74caea4ba80`,
  matching the local APK; signer is still
  `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.
- `/releases/latest` returns `1.12.1`; the installed app logs
  `latest=1.12.1 current=1.12.1 newer=false apk=true`, so 1.12 devices see
  the update normally.
## 2026-12-07 V1.12.2 - simpler root UI, method tabs, Quest 3S patched block, easy wireless ADB

### Simpler root UI

- The Root tab now shows one status (Not rooted / Rooting / Rooted) and the
  Root button; the technical log is collapsed behind "Details" by default.
- A new "Simple mode" switch in Settings keeps that behaviour. It is on for
  fresh installs and for upgrades (the key is absent on older installs, so the
  default applies); turning it off restores the full terminal.
- Root methods are selected with tabs directly above the Root button. Lantern
  is the shipped method and the only entry in 1.12.2.
- New installs start in Light theme with the Blue accent. Existing installs
  keep their saved theme/accent because the stored preferences are unchanged.

### Easy wireless ADB

- Home and Root share one "Pair wireless ADB" dialog (`ui/PairDialog.kt`):
  enter the 6-digit code, the pairing port is discovered automatically, and the
  dialog reports the connected transport. Home also has Connect / Pair /
  Reconnect / Disconnect buttons again.
- The duplicate private dialog in `RootScreen` was removed; both screens now
  use the same code path as the top-bar auto-connect.

### Quest 3S patched build

- `DeviceGate` now refuses Quest 3S build `4183210022500610`
  (`4183210.02250.0610`) with the same "fully patched" message as Quest 3
  `53145330347000520`. The 3S floor remains `4183210015200609`, so
  `4183210015200610` still runs.
- The gate remains an inclusive upper bound: the patched build and anything
  newer are refused before a payload is pushed.

### V1.12.2 artifact

- `versionCode 6`, `versionName "1.12.2"`, same release keystore.
- `dist/Rootbeer-1.12.2-release.apk` (signed, 71,114,972 bytes), SHA-256
  `06062b5cd163c5916b6a95a7764680d4a49eaa5d1a603b36bb78f8070ca15792`,
  certificate SHA-256
  `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.
- Installed on the Quest 3 test unit as `versionCode 6` / `1.12.2`; launch and
  navigation produce no `FATAL EXCEPTION` and no ANR.
### V1.12.2 publication

- Committed on `release/1.12` (`6aa6575`) and tagged `1.12.2`; published:
  <https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.12.2>.
- Asset `Rootbeer-1.12.2-release.apk`, 71,114,972 bytes, digest
  `sha256:06062b5cd163c5916b6a95a7764680d4a49eaa5d1a603b36bb78f8070ca15792`,
  matching `dist/`.
- `/releases/latest` returns `1.12.2`; the installed 1.12.2 logs
  `latest=1.12.2 current=1.12.2 newer=false apk=true`.

## 2026-12-07 V1.2.2.1 - rooting-state hotfix

Release tag: `1.12.2.1`. App versionName: `1.2.2.1`, versionCode 7.

### Root status settles once root is live
- The Root card switches to Rooted as soon as the probe proves uid 0. The
  Magisk launch, the zygote reload and the post-reboot ADB wait can no longer
  leave it spinning on "Rooting".
- "Soft reboot after root" is re-read at the decision point, so turning it off
  while rooting is in progress skips the zygote reload and finishes as rooted.
  Previously the start-of-run snapshot still rebooted.
- A generation counter rejects state writes from a stale session; a watchdog
  clears the ROOTING badge even if a blocking ADB read never returns, and a
  "Stop waiting" control cancels monitoring without touching a parked exploit.
- `recoverOrphaned()` probes root and settles on Rooted when ADB is live.

### Update path
- The updater compares against `BuildConfig.RELEASE_TAG` (`1.12.2.1`), not
  the display versionName (`1.2.2.1`), so it does not keep offering itself.
- Older installs (1.11, 1.12, 1.12.1, 1.12.2) compare their versionName with the
  1.12.2.1 tag and are offered the update normally.

### V1.2.2.1 artifact
- `dist/Rootbeer-1.2.2.1-release.apk` (signed), 71,131,352 bytes, SHA-256
  `8167e8059ec353315144968640836705d0e6ad97f450141dfeab1c99f38fc80d`,
  certificate SHA-256
  `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.
- Installed on the Quest 3 test unit as versionCode 7 / 1.2.2.1.
- After the verification reboot the headset had a pending OS dialog and
  Wireless debugging was off, so the app could not re-run the exploit. The
  same code with the temporary test hook still present had launched without a
  crash; the failed run settled as FAILED on the ADB authorization error
  instead of staying on "Rooting".
### V1.2.2.1 publication
- Tag `1.12.2.1` pushed at `cc5c721`; release published:
  https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.12.2.1
- Asset `Rootbeer-1.2.2.1-release.apk`, 71,131,352 bytes, GitHub digest
  `sha256:8167e8059ec353315144968640836705d0e6ad97f450141dfeab1c99f38fc80d`,
  matching `dist/`.
- `/releases/latest` returns `1.12.2.1`.
## 2026-12-07 V1.2.2.2 - payload stall follow-up

Release tag: `1.12.2.2`. App versionName: `1.2.2.2`, versionCode 8.

### Why 1.2.2.1 could still look stuck
- `session.sh` invoked `su` as Rootbeer's own uid (`app_uid_su=`) before
  the Magisk policy rows were seeded. The Magisk prompt cannot render in VR, so
  the request blocked until the manager answered; the client ignores SIGTERM,
  so `timeout` did not return and the script never reached `SESSION_DONE`.
- The app's exploit watcher only left the `Rooting` state on `SESSION_DONE`
  or the four-minute window, even though `payload_rc=0`, `magiskd` and
  `enforce=0` already proved root was live.

### Fix
- Removed the app-uid `su` probe from `session.sh`. The root-level su check
  and the namespace visibility check still validate the mirror, and neither
  can open a prompt.
- `RootSession` now stops waiting as soon as `payload_rc=0` is in the
  session log and a probe answers rooted, then runs the normal verification and
  settles on Rooted. A slow or blocked epilogue can no longer hold the card.
- All `su` invocations under `timeout` now use `timeout -k 2` so a signal
  that is ignored cannot park the script forever.

### V1.2.2.2 artifact
- `dist/Rootbeer-1.2.2.2-release.apk` (signed), 71,131,416 bytes, SHA-256
  `78b9890027cfcec5de5f7576423d9e9a77bbdb11b25b879fd4f782d83488fe09`,
  certificate SHA-256
  `91a32341965a65ddf08b11250cc9457c1896a2d950b26c89c383bd4b0c78e00d`.
- Installed on the Quest 3 test unit as versionCode 8 / 1.2.2.2; on launch it
  reported `Root is active for this boot � magiskd 8190 � Permissive`.
### V1.2.2.2 publication
- Tag `1.12.2.2` pushed at `4230fe6`; release published:
  https://github.com/mlsplays/ROOTBEER-Lantern/releases/tag/1.12.2.2
- Asset `Rootbeer-1.2.2.2-release.apk`, 71,131,416 bytes, GitHub digest
  `sha256:78b9890027cfcec5de5f7576423d9e9a77bbdb11b25b879fd4f782d83488fe09`,
  matching `dist/`.
- `/releases/latest` returns `1.12.2.2`. On the installed 1.2.2.2 build the
  updater reports `latest=1.12.2.2 current=1.12.2.2 newer=false` (no loop);
  older builds compare their versionName against the tag and are offered the
  update.