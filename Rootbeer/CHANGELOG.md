# ROOTBEER changelog

## Unreleased — Quest 3S build 4183210024500610 (kernel 5.10.252-g3da587732ff5)

Build 2250 (commit `3bf0e8797`) moved `posix_cpu_timers_exit()` ahead of
`exec_mmap()` in `begin_new_exec()`. That is the CVE-2026-98260 fix, so the
timer chain cannot run on 2250 or on 2450 (commit `a42ea9967`, an empty build
commit on top of 2250).

- **New chain: CVE-2026-52910.** `reuseport_attach_prog()` still swaps
  `reuse->prog` and destroys the old program through
  `sk_reuseport_prog_free()` with no RCU grace period. A reader inside
  `reuseport_select_sock()` that loaded the pointer can still call
  `prog->bpf_func()`. The kernel is 5.10.252 (fix is in 5.10.259), so the bug
  is present in the 2450 tree.
- **Primitive.** The `struct bpf_prog` vmalloc page is freed lazily
  (`free_vmap_area_noflush`), so the reader's stale TLB entry still maps the
  physical page. A pipe write reclaims it with a forged page that is both a
  `struct bpf_prog` and a `struct cred`. `bpf_func` is
  `__do_sys_capset+0x1f0` (`mov x0,x20; bl commit_creds`), whose epilogue has
  the same 0x70 frame, canary slot and shadow-call-stack pop as
  `bpf_prog_run_save_cb.59604`, so it returns cleanly to
  `reuseport_select_sock` with index 0. The process runs with uid 21 (the prog
  type), then `setuid(0)` installs a real cred copied from it.
- **KASLR** reuses the tracefs `kmem_cache_alloc` leak from the timer chain;
  `do_timer_create+0x94`, `selinux_state` and `sysctl_perf_event_paranoid` are
  at the same addresses as the 5f77 Quest 3S image.
- **Gate.** `5.10.252-g3da587732ff5` is added to `SUPPORTED_KERNELS`; the
  Quest 3S payload selects the reuseport chain by `uname -r`.
- **Status.** Builds and symbol-verified, but not yet run on a headset. Timing
  (`KN_TMIN`, `KN_TMAX`, `KN_STEP`, `KN_WDELAY`, `KN_ITER`) is tunable from the
  environment because the race window was calibrated for x86, not arm64.

## v1.3.3 — preemption inside the flag update (versionCode 34, experimental)

The race was never losing on aim. Both sides of it are three-instruction
read-modify-writes of `sk_flags`, verified in the Dec 7 kernel image:

```
sock_get_timestampns  0xffffff8008d429ac   ldr ... orr #0x80     str   (3 insns)
udp_lib_get_port      0xffffff8008e3312c   ldr ... orr #0x1000000 str   (3 insns)
```

That is a ~2 ns window. Sweeping a microsecond-jittered syscall at 2 ns
granularity cannot land inside it, which is why 82,000 attempts produced
nothing.

- **A lost update needs preemption**, not precision: if the racer is
  descheduled between its load and its store, the gap becomes a scheduling
  quantum. `CONFIG_PREEMPT=y` makes that reachable.
- **`-x <n>` adds spinner threads** on the ioctl and bind CPUs that yield
  constantly, so CFS rotates the racers instead of letting them finish the
  sequence uninterrupted. The app launches with `-x 2`.
- Rate drops as a result. That is the trade: fewer attempts, each with a real
  chance, instead of many with none.

Still experimental. If it misses, the answer is a different primitive, not more
tuning.

## v1.3.2 — short runs, full groom (versionCode 33)

The 1.3.1 run proved the rate fix worked and the race still did not land: 33,792
attempts in 25 minutes at 22/s, zero wins. What the log also showed is that the
run degraded as it went.

- **Attempt quality collapses over a long sweep.** Rate fell 45/s → 22/s, `gr`
  climbed 14 ms → 45–74 ms, and closer releases failed in bursts (six in four
  seconds at 21:32:14). The payload was built for ~2-minute runs; a 25-minute
  one spends most of its attempts in the degraded regime.
- **Groom is not just setup cost.** It shapes the slab the freed socket is
  reclaimed into, so cutting it 512 → 256 bought ~40% setup time and an unknown
  amount of per-attempt reliability. Only the park filter stays trimmed
  (`-f 1023`).
- **Defaults now `-a 8000 -n 512 -f 1023`, window 12 min.** Short run, reboot
  between runs, instead of one long degraded one.
- Reboot before every retry; the parked parent still holds the zombie.

Not a verified win. This is the next experiment, stated as one.

## v1.3.1 — Mochi! the race was starved, not lost (versionCode 32)

The 2.10 run on `52371960023100150` ended at 8,704 of 20,000 attempts when the
8-minute watch window expired. The race itself was healthy — tracefs leak,
`kbase`, `commit_creds`/`init_cred`/`tasklet` all resolved, `ctl=-1 cerr=104`
on the designed reclaim path, and `rel` inside the 56 µs train almost every
attempt. The loss was throughput:

- **Per-attempt setup owned the budget.** `gr=40,000–90,000µs` — the 512-socket
  groom, the 2047-insn park filter and the control-buffer setup cost 40–90 ms
  against a 56 µs window, capping the loop at 18–20/s. 20,000 attempts at that
  rate is ~17.7 minutes; the window was 8.
- **Groom and filter halved** (`-n 256 -f 1023`) for roughly double the rate.
- **Attempt budget raised** to `-a 40000`, several full passes of the retuned
  8 ns bind sweep.
- **Preflight now runs with the same sizes** as the race, so the fd budget and
  park filter are validated against what actually executes.
- **Watch window 8 → 25 min, flow timeout 15 → 30 min.** The old pair could
  never accommodate the budget it was configured with.
- **Tuning is logged** (`Mochi tuning: -a 40000 -n 256 -f 1023`) so a run can be
  compared against the parameters it used.

Kernel note: 98276 is still live on this build — `sock_get_timestamp` updates
`sk_flags` with a plain `ldr`/`orr`/`str` and takes no socket lock; the 5.10 fix
(`net: lock the socket in sock_gettstamp()`) never reached 4.19.

## v1.3.0 — bind sweep aimed from the live race (versionCode 31, unreleased)

The 1.2.9 hardware log proved the sweep could not win at any attempt:

- Standalone calibration read `bind=6770ns ts=1927ns`, but the race measured
  `bt=23958–39687ns` and `tt=8541–10416ns`. The fresh socket takes the
  empty-queue ioctl path and the uncontended bind, so `base = bind − ts` put
  the ioctl ~5 µs after the bind and every bind store landed ~15–30 µs
  *after* the ioctl had returned. Zero possible wins, regardless of attempts.
- The 8 µs span was also three times too narrow: it covered only the
  startup transient, not the 20–40 µs bind duration.
- **Sweep re-aimed from live data.** After attempts 1–9 the base becomes
  `bt_min − tt_min/2` and the span `(bt_max − bt_min) + tt_min`, clamped to
  12–60 µs. The store sits at the end of `bind`, so the ioctl starts about
  one bind-minus-half-ioctl later; that is the offset the sweep walks.
  Attempt 0 is excluded from the minima (it races itself).
- **Two sends can no longer park the loop.** `SO_SNDTIMEO` 20 ms on the tx
  socket and on the ctl sender. The 1.2.9 run went silent at attempt 8 for
  120 s and left a thread blocked in the kernel; a missed burst or closer
  release now costs one timeout, not the run.
- **Cost is visible.** Attempt lines add `se=` (burst errno), `gr=` (groom
  setup, µs) and `cw=` (closer release wait, µs). The 1.2.9 run's `rate=0/s`
  says the loop was already ~2 s/attempt before it hung; these two fields
  say which side owned the time.
- **Watcher no longer loses lines.** It counted a `cat` fragment as a whole
  line, so `seen` desynced and swallowed attempt 2 and the `train=` line.
  It now counts complete non-blank lines only.
- **Stalled runs are killed.** A 120 s silence with no win kills the payload
  instead of leaving it for the next boot.
- **Updater refuses a channel below the installed build.** With every
  published `versionCode` under the install, the old fallback picked `1.35`
  by version string and downloaded 89 MB before a downgrade refusal.

## v1.2.9 — bind window measured clean (versionCode 30, tags 1.2 / 1.2.9)

- **Bind calibration no longer comes from attempt 0.** The first run
  measured `ts=32083ns` inside the race against a `6354–8072ns` steady
  state, so `bind - ts/2` aimed the sweep at the losing half of the cycle:
  the bind started after the ioctl for the first 1576 attempts, and the
  estimated store window sat near attempt 3100.
  - Both syscalls are now measured standalone before the loop: 16 fresh
    sockets, minimum of each. No attempt races itself.
  - The sweep span is four ioctl durations instead of `bind+ioctl`
    (55 µs), so the ~20 ns window is not spread across 55 µs of mostly
    dead offsets. It starts with the bind store landing just after the
    ioctl's RMW and walks earlier.
  - The `start` line now prints the calibrated bind values; the misleading
    `center=`/`delay=` fields are gone.
- **Reclaim errno is logged.** `cerr=` on attempt lines. `ctl=-1` with
  `EPIPE`/`ECONNRESET` is the designed path (send blocks holding the
  20479-byte control buffer, peer shutdown releases it); any other errno
  means the page was never held.
- Version bumped to `1.2.9` / `30`; the 1.1 asset was `1.2.8` / `29`. Published on
  both feeds: `SonaCreator216/Rootbeer-Mochi` tag `1.2` and
  `SonaCreator216/Rootbeer-Updates` tag `1.2.9`.

## v1.2.8 — separate Rootbeer and Mochi OTA channels (versionCode 29, tag 1.2.8)

- **OTA channels split by device line**
  - Quest 2 (`hollywood`) now checks `SonaCreator216/Rootbeer-Mochi`.
  - Quest 3 / 3S (`eureka`, `panther`) now checks `SonaCreator216/Rootbeer-Updates`.
  - The update card names the active channel, so the two feeds can no longer
    offer each other's builds.
- **Release version comes from the release notes**
  - `Updater` reads the declared `versionName` / `versionCode` from a release
    body (`App versionName: 1.35 (versionCode: 25)`), so a tag such as Mochi
    `1.0` that ships a `1.2.7` APK no longer reports the build as ahead.
  - Releases whose declared versionCode is below the installed build are
    skipped as install candidates; the channel's highest version still wins
    when it is installable.
- **Private identifiers removed from the APK**
  - Compiled URLs and labels now point at the public OTA repositories instead
    of the personal `mlsplays` handle. No email address, API key, local path,
    or keystore material is packaged.
- **Mochi race re-timed (same exploit, less waiting)**
  - The datagram train per attempt went from 8 to 32 packets. At 8 the RX
    train ended near 35us while the closer kept sweeping to 120us, so most of
    every sweep could not win: the close landed after the last packet.
  - The close sweep is now sized from the measured train on attempt 0
    (`train=...ns sweep=...ns`) instead of a fixed 0..120us window; `-P`
    still pins a manual period.
  - The 2 ms post-burst root poll is down to a 150 us tail spin plus one
    late check after teardown. That poll was roughly half the cost of an
    attempt and the win lands inline at the end of `sendmmsg` anyway.
  - Attempt lines now carry `rate=<n>/s` so a slow device or a bad groom is
    visible in the log instead of guessed at.
  - The bind side got the same treatment: attempt 0 measures `bind()` and
    `SIOCGSTAMPNS`, then the bind-delay sweep is centered on the gap between
    them (`bind auto: bind=... ts=... center=... span=...`). The old fixed
    0..8us bind sweep never reached the flag store at the tail of the bind
    syscall.
  - Bind and close phases now use independent counters. They previously
    shared `i`, so `i % 4096` and `i % period` locked together and most
    (bind, close) pairs were never tried. Close phases use a golden-ratio
    permutation for even coverage.
  - `-t 1` / `-t 2` are accepted but ignored: `SO_TIMESTAMPNS` takes
    `lock_sock`, which `inet_bind` already holds across `get_port`, so only
    the lock-free `SIOCGSTAMPNS` ioctl can race the bind.
  - Attempt lines also carry `bt=`, `tt=` and `rel=` (close position relative
    to the measured train) for tuning from data instead of guesses.
  - Payload build now strips (`-s`) before sealing, matching the shipped
    artifact size; `tools/seal_mochi.py` re-seals both binaries from
    `MochiSeal.kt`'s own key halves and rewrites the digest constants.
- **Mochi preflight in the app**
  - `RootSession` runs `mochi -p` after the push. The build gate,
    `optmem_max`, the cBPF park filter and the fd budget are checked in under
    a second, and a failure throws the exact reason instead of watching the
    log for eight minutes.

## v1.2.7 — Quest 2 Mochi payload bundled (versionCode 28, tag 1.2.7)

- **Quest 2 Mochi chain (`RootPayload.MOCHI_Q2`, `MochiSeal`, `RootSession.runMochiQuest2`)**
  - Adds the CVE-2026-98276 UDP race for HorizonOS 2.10 builds `52371960021400150`
    and `52371960023100150`, which share the `4.19.325-cip132-st16-g78e749c3966f`
    kernel image.
  - Auto payload selection on `hollywood` picks Mochi at build `52371960021400150`
    and above, Kugel below it, and FuguQuest beneath Kugel's first target.
  - Mochi leaves a uid-0 shell on `127.0.0.1:4444` and runs its su/module layer
    (`mochi_magisk --post-root`) in the init mount namespace, so `/system/bin/su`
    and module overlays come up with the root shell.
  - Both Mochi binaries ship AES-256-GCM sealed under `assets/payload/mochi` and
    `assets/payload/mochi_magisk`; `MochiSeal` decrypts them into app-private
    storage, verifies the SHA-256 digest, pushes, then deletes the plaintext copy.
  - `KernelCompatibility` now recognises the Mochi kernel and refuses a
    `52371960021400150`+ build whose kernel release does not match.
  - Kernel compatibility unit tests updated for both Mochi builds and the
    kernel-mismatch rejection.

## v1.2.6 — Frida Server Doctor, Live System Monitor & 1-Tap Quick Actions (versionCode 27, tag 1.2.6)

- **Frida Server Doctor (`FridaDoctor`, `FridaDoctorScreen`)**
  - Added a live 7-check Frida server health audit: `frida-server` binary/mode/size,
    running PID, `uid 0` check, `CAP_SYS_PTRACE` capability check, SELinux domain
    (`u:r:magisk:s0` vs `shell`) & enforcement mode, TCP listener verification on
    `127.0.0.1:27042` (`/proc/net/tcp` & `tcp6`), and `/data/local/tmp/re.frida.server`
    ownership check.
  - Added **1-Tap Repair & Restart** to stop stale instances, clear wedged
    `re.frida.server` temp dirs, enforce `chmod 755`, reset logs, restart via
    privileged root backend, and verify port `27042`.
  - Added a live **Running target processes** list showing third-party app PIDs and
    RSS memory with tap-to-copy package names for fast Frida attach.
  - Added a direct **Open Frida Server Doctor** button inside `FridaScreen`.
- **Live System Monitor (`SystemMonitorScreen`)**
  - Real-time Quest headset telemetry: battery percentage & charging status, thermal
    temperature (°C), uptime, RAM usage progress bar, and top memory-consuming
    processes.
- **Easier 1-Tap Navigation**
  - Kept the clean 3-tab bottom bar (`Root`, `Rooty`, `Superuser`) and added a
    scrollable **1-Tap Quick Actions Ribbon** right below the top bar for instant
    access to Magisk Doctor, Frida Doctor, System Monitor, Modules, Root Shell,
    Power, CPU, Tools, Mods, Home, and Settings.
  - Added **Frida Server Doctor** and **Live System Monitor** to Home Quick Jump,
    Tools, and the top-bar Quick Jump search dialog.
- **Upfront Kernel & Firmware Compatibility Guidance (`KernelCompatibility`, `RootScreen`)**
  - Displays headset kernel & OS build compatibility directly on the Root screen
    before users even connect ADB or tap Root.
  - Shows a clear, plain-English **Compatibility & Guidance** card whenever a
    headset is on an unsupported kernel, patched HorizonOS build, or unsupported
    device — comparing detected vs. supported versions, explaining why Lantern
    refuses unverified kernels to prevent crashes, and offering 1-tap **Copy
    device info**, **Check app updates**, and an in-app **Compatibility Guide**
    dialog.
  - Moves root error banners above the log output so failures are immediately
    visible without scrolling.
  - Added unit test coverage in `KernelCompatibilityTest`.
- **Rooty Voice & Text Actions**
  - Added `FRIDA_DOCTOR` and `SYSTEM_MONITOR` actions (33 total actions), with
    matching unit test coverage in `FridaDoctorTest` and `RootyParserTest`.

## v1.2.4 — 1.2.3 navigation + 1.35 features (versionCode 26, tag 1.2.4)

- Keeps the 1.2.3 root-first navigation: three fixed bottom tabs (Root, Rooty,
  Superuser apps), the Lantern root screen with Wireless ADB controls on the
  first page, and Back always returning to Root.
- Fixed top-bar ROOTED and ADB shortcuts (and Home's root action) opening a
  sub-page instead of the Root tab, which left the bottom bar unselected.
- Rooty's "Restart Magisk Manager" now checks the ADB shell exit code and
  reports failure instead of always claiming success.
- Includes the 1.31/1.35 source: Magisk Doctor & 1-tap repair, Magisk Modules,
  root settings, Rooty overhaul, Frida log tools, and silent root/ADB OTA
  installs.
- OTA now points at `mlsplays/ROOTBEER-Lantern`, the same repo this release is
  published on; the stale `SonaCreator216/Rootbeer-Updates` labels in the Root
  and Tools update cards were corrected too.
- Fixed the updater picking an old release: GitHub's `/releases/latest` is
  sticky and still returned `1.12.2.2` after newer releases were published, so
  the app kept offering that older build as an update. It now scans the release
  list and uses the most recently published release that has an APK.
- The updater now refuses in-place downgrades. Previously a release with a
  lower versionCode (for example the old `1.12.2.2` tag, which sorts above
  `1.2.4`) could be silently installed over a newer build with `pm install -d`.
- The published 1.31 and 1.35 APKs were debug-signed, so they cannot update in
  place. Uninstall the old 1.31/1.35 build once, then install 1.2.4.
- Note: the `1.2.4` tag sorts below `1.35`, so 1.35 installs are not offered
  this build by the updater and need a manual install.

## v1.35 — Magisk Doctor, Magisk Modules, 8 new Root Settings, Rooty overhaul & Frida log tools

- **Magisk Doctor & 1-Tap Repair (`MagiskDoctor`, `MagiskDoctorScreen`)**
  - Added a live 10-point Root & Magisk health audit checking SELinux mode,
    `rb_daemon`, `magiskd`, `librootbeer_su.so` shim, `/system/bin/su` inode
    match against running `magiskd`, `magisk.db` writeability, Magisk Manager
    staleness vs `magiskd`, app-UID `su`, `/data/local/tmp/su`, and `guard.sh`.
  - Added 1-tap **Repair Root & Magisk** to automatically fix `magisk.db`
    permissions (`0600`), re-stage `/debug_ramdisk/stub.apk`, restart wedged or
    unshimmed `magiskd`, rebuild stale `/system/bin/su` mirrors via `submount`,
    seed Allow policies + global mount namespace, reset stale Magisk Manager,
    and re-arm `guard.sh` without re-running the kernel exploit.
  - Added a direct **Zygisk toggle** inside Magisk Doctor that reads and writes
    `settings.zygisk` cleanly in `magisk.db`.
- **Magisk Modules Manager (`MagiskModulesScreen`)**
  - Lists installed modules from `/data/adb/modules/*` with `module.prop`
    metadata, enable/disable Switches (`disable`), and mark/cancel removal
    (`remove`).
- **8 New Root Settings (`SettingsStore`, `SettingsScreen`, `RootSession`, `session.sh`)**
  - **Auto-reset Magisk Manager UI** (`RB_RESET_MAGISK_UI`)
  - **Root supervisor (`guard.sh`) toggle + `6h`/`12h`/`24h` duration picker** (`RB_ENABLE_GUARD`, `RB_GUARD_HOURS`)
  - **Publish `/data/local/tmp/su` symlink** (`RB_PUBLISH_TMP_SU`)
  - **Relax headset LED permissions** (`RB_RELAX_LEDS`)
  - **Wait for cold-boot settle (75s)** (`waitForBootSettle`)
  - **Auto-warm & retry tracefs** (`autoRetryTracefs`)
  - **Default policy for unlisted apps** (`Deny (VR safe)` vs `Leave default`, `RB_SEED_DENY`)
  - Root sessions now record start/success/failure events in `ActivityLog` for
    Operation History.
- **Rooty AI Fixes & 6 New Actions (`Rooty.kt`, `AiScreen.kt`, `AiClient.kt`)**
  - Fixed `RootyListener` infinite restart loops on `ERROR_RECOGNIZER_BUSY` /
    `ERROR_CLIENT` by clearing pending callbacks and recreating wedged
    `SpeechRecognizer` instances.
  - Fixed `AiScreen` resurrecting cleared/deleted chats during streaming, fixed
    `rootyStatus()` ignoring `RootSession.state.rooted`, and injected live
    headset/ADB/root context into Rooty's system prompt.
  - Added 6 new local Rooty actions (31 total): `open magisk doctor`,
    `open magisk modules`, `open root shell`, `open power controls`,
    `restart magisk`, and `open magisk`.
  - Improved HTTP 429 rate-limit guidance in `AiClient`.
- **Frida Service Log Improvements (`FridaScreen`, `FridaManager`)**
  - Added a **Clear** button for `/data/local/tmp/frida-server.log`, a filter
    toggle to hide `[log] access blocked:` root-hiding noise, and an info note
    clarifying that those lines come from a patched `frida-server` binary.
- **Unit Tests**
  - Added `MagiskDoctorTest` and expanded `RootyParserTest` for all 31 actions.

## v1.2.3 — root-first navigation, 3 tabs (versionCode 24, tag 1.2.3)

- Easy navigation is now fixed: the bottom bar has exactly three tabs — Root,
  Rooty, and Superuser apps — and never switches to a rail.
- The Root tab opens the actual Lantern root page, so the wireless ADB
  connect / pair / disconnect controls are always on the first screen. The old
  Root hub that hid them behind a second tap is gone from the tab.
- Root is the start destination and the back button always returns to it.
- Other screens (Mods, Tools, Developer, Settings, Home) stay reachable from
  Quick Jump and the always-visible top-bar menu.
- Built on the 1.30 source, so the silent root/ADB OTA installer, downgrade
  handling, and `RELEASE_TAG` tracking are included.
- The updater compares `BuildConfig.RELEASE_TAG` (`1.2.3`), so the display name
  `1.2.3` does not cause a perpetual update prompt. Note that the `1.2.3` tag
  sorts below the older `1.12.2.2` tag, so existing installs have to update
  manually rather than through the in-app updater.

## v1.30 — resilient OTA updater & silent root/ADB installs (versionCode 23)

- **OTA Updater & PackageManager downgrade protection**
  - Added `RootInstaller` (`pm install -r -d --user 0`) for silent OTA installs
    whenever root (`rb_su` / Magisk `su`) or wireless ADB is connected, so
    updates install without a prompt and can cross `versionCode` jumps cleanly
    instead of being denied by Android's `PackageManager`.
  - Added explicit `longVersionCode` verification in `Updater.verifyPackage()`
    so non-rooted headsets get a clear, actionable message whenever an incoming
    APK has a lower `versionCode` than the installed build.
  - Kept `BuildConfig.RELEASE_TAG` comparison in `Updater.currentRelease()` so
    display `versionName` and GitHub release tags never drift and re-offer the
    same build.
  - Updated `UpdateUi` to show live silent-install progress (`Installing` /
    `Installed`) and fallback details if silent install is unavailable.
  - Bumped to `versionName` 1.30 / `versionCode` 23 and added `UpdaterTest`.

## v1.2.9 — release-signed rebuild of 1.29 (versionCode 22, tag 1.29.1)

- Rebuilt the 1.29 source with the Rootbeer release key. The published 1.29 APK
  was signed with the Android debug key, so installs from the release lineage
  (1.12, 1.12.1, 1.12.2, 1.2.2.1, 1.2.2.2) failed with
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
- Display version is `1.2.9`; the GitHub release tag is `1.29.1` so both the
  1.29 and 1.12.2.x installs compare as older and are offered the update.
- The updater compares `BuildConfig.RELEASE_TAG` (`1.29.1`) rather than the
  display name, so a 1.2.9 build does not keep offering itself.
- Includes all 1.29 root/Magisk stability fixes, Frida Magisk backend, Quick
  Jump navigation, Root Shell, and Power & Magisk controls.

## v1.29 — root & Magisk stability fixes, easier navigation & new root tools (versionCode 21)

- **New features & easier navigation**
  - Added a **Quick Jump** search palette in the top bar for 1-tap access to
    every screen and sub-screen (Lantern Root, Root Shell, Power & Magisk, Root
    Apps, CPU Governor, Mods, Tools, Rooty AI, Developer Hub, Settings).
  - Made the top-bar `ROOTED` / `LANTERN` badge and `ADB` / `offline` status
    indicator clickable shortcuts straight to Lantern Root (auto-connecting ADB
    when offline).
  - Moved the **Quick jump** grid to the top of Home with direct 1-tap tiles for
    Lantern Root, Root Shell, Power & Magisk, Root Apps, Mods, CPU Tuning,
    Tools, Rooty AI, Developer, and Settings.
  - Added an interactive **Root Shell** screen supporting both root (`su` /
    daemon) and ADB shell modes with 1-tap Quest preset chips, exit-code pills,
    and copyable output.
  - Added a **Power & Magisk Controls** screen with 1-tap **Restart Magisk
    Manager**, **Soft reboot (restart zygote)**, **Full reboot**, and live
    **Root Supervisor (`guard.sh`)** status & log viewer.
- **Root & Magisk stability**
  - Fixed Magisk Manager showing Superuser and Modules greyed out after rooting:
    if Magisk Manager was already running before `magiskd` started, it cached a
    not-rooted state for the life of that process. `session.sh` and the post-root
    launcher now `am force-stop` Magisk Manager so it cold-starts against the
    live `magiskd`.
  - Fixed `session.sh` aborting under `set -u` (`APPUID: parameter not set`) on
    SELinux-enforcing / daemon-only headsets (Quest 3S), which previously skipped
    `guard.sh`, `rootbeer_result`, `system_server` recovery, and `SESSION_DONE`.
  - Fixed `singularity_magisk.sh` misparsing `magisk --sqlite` (`value=1` vs `1`),
    which silently disabled Zygisk on every root session.
  - Re-staged `/debug_ramdisk/stub.apk` before restarting `magiskd` in both
    `singularity_magisk.sh` and `guard.sh`, preventing Magisk Manager from
    self-uninstalling after a daemon restart.
  - Restored `$INTLROOT/config` and `0777` worker partition directories on
    `--post-fs-data` retries in `singularity_magisk.sh`.
  - Fixed `guard.sh` `start_magiskd()` to repair `magisk.db` permissions before
    launch, upgraded `magisk_healthy()` to verify DB writability, reduced
    `BOOTSTRAP_GRACE` from 180s to 30s so soft-reboot recovery isn't blocked,
    and added `-k 2` to all `timeout` calls across `guard.sh`, `session.sh`,
    `RootSession.kt`, and `RootOps.kt`.
  - Made `AdbController.shell()` cancellable with real exit codes and quoted
    remote paths; fixed `discoverPorts()` concurrent modification, `refresh()`
    disconnect race, and `AdbKeyStore` stream leak.
  - Re-read `softReboot` / `openMagisk` settings at decision time in
    `RootSession`, prevented duplicate zygote restarts, guarded post-root Magisk
    launches, added stalled-epilogue settlement, and made log timestamps
    thread-safe.
- **App bug fixes**
  - Fixed `CpuManager.apply()` reading `echo` instead of `cat` and inverted
    min/max frequency write order.
  - Fixed `ApkInstaller` split-APK restore ignoring `STATUS_PENDING_USER_ACTION`
    and leaking abandoned sessions.
  - Fixed `FridaManager` preferring `rb_daemon` (`u:r:shell:s0`) over Magisk
    `su` (`u:r:magisk:s0`), cleaned stale `/data/local/tmp/re.frida.server` on
    start, wrapped ADB calls to prevent disconnect crashes, streamed SHA-256
    digests instead of loading full binaries into RAM, quoted binary paths, and
    fixed `${arch.label}` formatting.
  - Fixed `ModManager` null `sourceDir` handling, partial backup cleanup, and
    APK label resolution.
  - Fixed `Updater.download()` HTTP status check, `available.size` fallback,
    immediate downloading state, and missing-cache-file check.
  - Fixed `RootScreen` unreachable ADB state messages, `PairDialog` snackbar
    cancellation / port validation / post-pair root probe, `Run again` button
    enabled state, and `MainActivity` / `HomeScreen` root status refresh.
  - Fixed `AiClient` `optString` returning literal `"null"` on reasoning models,
    socket disconnect on stream cancel, `AiScreen` main-thread state updates and
    stuck `"Speaking…"` banner, `Shell.run()` thread safety, and `DiagnosticReport`
    chooser URI permissions.

## v1.28 — native root-tool compatibility (versionCode 20)

- Rootbeer now publishes `/data/local/tmp/su` as a symlink to the verified
  `/system/bin/su` when Magisk is the backend and the mirror answers Rootbeer's
  own app UID, and the root supervisor restores it at start or after a mirror
  rebuild if it is missing. Quest Tools and several native patchers look for that
  exact path; when it is absent they run file operations as their own app UID,
  so copying another app's private `/data/app/.../lib/<abi>/*.so` fails with
  `cp: ...: Permission denied` even on a rooted headset. The link is not
  created for a daemon-only session. A `su` staged by another tool is left
  untouched; only a byte-identical copy of Magisk's su (which Magisk rejects for
  app UIDs) is moved to `/data/local/tmp/su.rootbeer-bak` and replaced with the
  inode-identical link. It still uses Magisk's per-app policy, so the tool needs
  an Allow row.
- Bumped to `versionName` 1.28 / `versionCode` 20. Build, unit tests and lint
  pass; the path was not exercised against Quest Tools (closed-source and
  discontinued) or another native tool on a headset in this change.

## v1.27 — steadier runtime root and a working Frida backend (versionCode 19)

- Added a 12-hour detached root supervisor (`scripts/guard.sh`). A runtime-only
  root used to stay broken until the next exploit run when `magiskd` died or
  when it restarted at a new inode: the in-memory `/system/bin/su` mirror kept
  pointing at the old `magisk64`, so every app's `su` failed Magisk's
  `is_client()` check even though root `su` still worked. The guard restarts
  `magiskd` (permissive boots, after the bootstrap window), rebuilds the mirror
  only while `magiskd` is alive, and re-seeds newly installed apps as Deny so
  their first `su` cannot block on the VR prompt that never renders. It never
  writes a partition and never restarts zygote. Entering the root flow on an
  already-rooted boot now pushes and arms the supervisor too, so upgrading the
  app does not have to wait for the next reboot.
- The root flow now refuses to launch a second exploit while a `timer` process
  from an earlier attempt is still parked. That process deliberately holds a
  failed-plant zombie; re-running the exploit in the same boot can drive the
  stale erase into live memory and panic the kernel. The error tells the user to
  reboot instead.
- Fixed frida-server being started, stopped and removed as the adb shell user.
  A shell-owned server cannot attach to other apps and cannot be signalled by
  the shell (so Stop silently left it running). Start now uses a root backend
  and verifies the real uid and capability set. The app probes `CapEff` rather
  than assuming a backend: on the attached Quest 3 both the Rootbeer daemon and
  a Magisk-launched server kept `CAP_SYS_PTRACE`, so the daemon is preferred for
  its no-prompt path and is the fallback where Magisk is limited. The screen
  shows the backend and a ROOT + PTRACE / LIMITED badge, and **Restart as root**
  relaunches a limited server on the best backend.
- Bumped to `versionName` 1.27 / `versionCode` 19; added capability unit tests.
  The new guard and Frida launcher are build- and unit-checked but not yet run
  on a headset.

## v1.26 — easier navigation and spoken Rooty replies (versionCode 18)

- Navigation labels are always visible. The phone bottom bar now keeps the five
  primary destinations and its top-bar menu opens all seven screens, while the
  wide-screen rail keeps every destination labelled. Home links Developer Hub
  and Settings directly.
- Rooty reads answers aloud by default for typed and spoken questions. The
  speaker button beside the Rooty chip now controls all voice output: it mutes
  answers and action confirmations and stops the sentence already playing.
- Text-to-speech now detects a disabled or missing system engine. Some Meta
  headsets disable TTS by device configuration; the UI reports that clearly and
  releases the hands-free listener instead of staying on "Speaking…".

## v1.25 — Current 2.10 kernel, reliable fallback, resilient Magisk (versionCode 17)

- Added the current 2.10 OTA kernel `5.10.252-g5f77d6a0d7d3` as a calibrated
  profile for both headsets. The image was extracted from the public
  `4183210021300610` (Quest 3S) and `53145330033300520` (Quest 3) payloads; its
  `do_timer_create`, `selinux_state` and `sysctl_perf_event_paranoid` addresses
  are identical to the previously verified `5.10.252-g6deb404545b9` image. The
  old `KERNEL_MISMATCH` refusal on current firmware is gone; unverified kernels
  are still refused.
- Fixed the uid-0 fallback daemon disappearing on enforcing builds. `session.sh`
  forced `RB_SOCK=@rootbeer_daemon`, which made `rb_daemon` try only the abstract
  socket; when SELinux denied that bind the daemon exited and no backend was
  left. The daemon now treats `RB_SOCK` as a preference and always falls through
  to `/data/local/tmp`, `/data/local/tmp/rb` and `/dev`, and the session clears
  stale daemons/sockets and retries the writable path once.
- Kept the fallback alive longer and made it start even when the first probe is
  slow: the detached guard now runs for 30 minutes and retries the same bind
  paths without forcing the abstract socket.
- Stopped reporting root from a live `magiskd` alone. The app now requires a real
  `su -c 'id -u'` result of 0 (or the uid-0 daemon), so a dead su prompt or a
  stale mirror no longer shows a false success that breaks on the first root
  action.
- Made Magisk bootstrap idempotent and self-healing: it verifies the daemon,
  tmpfs, DB, manager and prompt shim before trusting an existing install;
  otherwise it kills the stale daemon and repairs. `post-fs-data` is retried
  once, daemon starts wait asynchronously, and a daemon that dies after the boot
  stages is restarted instead of being reported as up.
- The session makes one last `su`/daemon probe before falling back and records
  `daemon_guard`; it also tries `setenforce 0` when the caps path could not clear
  the SELinux flag. If a stale `magiskd` was still alive when the session
  checked `/data/adb`, the payload now repeats the write test after stopping it
  and mounts the private tmpfs there, so the reported `cannot mkdir
  /data/adb/magisk` path cannot recur through that race.
- Magisk's health check now proves a write to its settings table, not just a
  `SELECT`, so a read-only `magisk.db` is repaired instead of being reported as
  healthy. The UI also reuses one root probe per screen, and `daemon_sock=`
  reports the socket the daemon actually chose.
- Fixed the app-UID verification hang found on hardware: the unrenderable VR su
  prompt blocked `asuid <app> su -c 'id -u'` even though magiskd was healthy.
  The session now writes Rootbeer's own UID as Allow before that check and uses
  `timeout -k` for prompt-capable calls, so the session reaches `SESSION_DONE`.
- Verified on the attached Quest 3 (`53145330026600520`, kernel
  `5.10.252-g6deb404545b9`): `payload_rc=0`, `SESSION_DONE`, SELinux permissive,
  `magiskd` up, `root_backend=magisk`, app-UID `su -c 'id -u'` = 0, and the uid-0
  spare daemon answered. The 5f77 Quest 3 image and Quest 3S still need the same
  hardware run; their symbols and gate are verified but no 5f77 device was
  attached.
- Bumped to `versionName` 1.25 / `versionCode` 17. Payload binaries and scripts
  rebuilt/normalized; 42 JVM tests and lint are run in the build check.

## v1.24 — Latest builds and typed Rooty actions (versionCode 16)

- Root payloads now gate on `ro.product.device` plus the kernel release
  (`5.10.252-g6deb404545b9`) instead of the OS incremental. The OS build is
  logged but is not the gate. The Quest 3S reference is updated to
  `4183210021300610`; newer system builds with the calibrated kernel are
  accepted, and a different kernel is refused with `KERNEL_MISMATCH` before
  tracefs.
- Fixed the CRLF payload scripts. `session.sh` shipped a
  `#!/system/bin/sh\r` shebang, so the exploit's root child (already uid 0)
  failed with ENOENT and no session ran. The scripts are LF in the repository,
  `.gitattributes` keeps them LF, and staging strips CR from `.sh` assets so
  an APK built from a CRLF checkout still works.
- Rooty's 25 actions now work from typed chat as well as voice: "open settings"
  or "Hey Rooty, open settings" executes locally instead of being sent to the
  model, and "stop" works while an answer is streaming. Questions are still
  answered by the model, which now receives the action list and is told it
  cannot execute any of them.
- Verified on the attached Quest 3: the rebuilt payload passes the kernel gate,
  `ids` discovery completes, and the normalized `session.sh` passes
  `sh -n` with a valid shebang. Full root was not rerun because the previous
  run left parked timer processes; reboot before the next attempt. The Quest 3S
  gate could not be run (no 3S attached).

## v1.23 — Rooty voice assistant (versionCode 15)

- Added **Rooty**, the assistant's name and optional voice mode. Turn on the
  Rooty chip in Chat and say "Hey Rooty, <action>"; replies are spoken with the
  system text-to-speech voice, and Stop speaking ends a long answer.
- 25 actions: open Home, Mods, Root, Tools, Developer Hub, Settings or Rooty;
  new / clear conversation; stop; copy, read or repeat the last answer; connect
  / disconnect ADB; check root; open / cancel the root flow; open root apps;
  open the CPU governor; export diagnostics; check for updates; open wireless
  settings; read device status; and help. Common phrasings such as "open the
  settings", "go to root" and "show me the status" are accepted.
- Unrecognised speech after the wake phrase becomes a normal assistant question,
  and "how do I open root?" is a question rather than a command. The parser is
  unit-tested for the wake phrase, longest-alias precedence, natural phrasings
  and all 25 actions.
- Voice is app-level only and has no privileged channel: "open the root flow"
  only navigates, so the flow's connected gate and Start button still decide
  whether rooting begins, and no spoken text is executed. Listening is limited
  to the open AI screen with the microphone permission granted; it pauses while
  Rooty speaks, on app background, and stops when the screen closes.
- Uses the device's `SpeechRecognizer` and text-to-speech services. If the
  headset has no recognition service the UI reports it and typed chat is
  unaffected.
- The microphone permission and a `RecognitionService` package-visibility query
  were added. This build was not verified on a headset (none attached), so
  speech recognition and playback remain on-device checks.

## v1.22 — Payload selection and free-model assistant (versionCode 14)

- Renamed the two root payloads: `Lantern-3` (Quest 3 / `eureka`) and
  `Lantern-3s` (Quest 3S / `panther`). Same source, same per-device addresses.
- Added a root payload selector (Auto / Lantern-3 / Lantern-3s) to Root →
  Supported root settings and Settings → Root behaviour. Auto keeps reading
  `ro.product.device`; an explicit choice that contradicts it fails before the
  push, and the binary still refuses a wrong device or build itself.
- The root flow streams the exploit's own output and logs a heartbeat every
  45 s, so a long run no longer looks frozen. A process that disappears without
  `SESSION_DONE` is reported immediately instead of after the four-minute
  window, and the Root card gains a Cancel action that never kills the
  detached exploit.
- The assistant now uses OpenRouter only (`https://openrouter.ai/api/v1`).
  OpenAI, Groq, Ollama and custom-endpoint presets were removed, and existing
  installs migrate their endpoint and model once.
- Added a catalogue of free OpenRouter models sorted by context window
  (Nemotron 3 Ultra, Particle-1, Nemotron 3.5 Super VL, Nemotron 3.5 Lightning,
  Flint, Gemma 4 31B, the free router), with a runtime refresh from `/models`.
- Reasoning tokens are surfaced in the chat bubble, and the HTTP timeouts were
  raised for slow reasoning models.
- A key can be baked in from the untracked `local.properties` entry
  `openrouter.key`; a key saved in Setup overrides it. The key is never written
  to the repository or to diagnostic reports.
- Nothing was verified on a headset in this build (no Quest 3 or Quest 3S was
  attached); payload selection, the streamed log and the AI request were
  compile-checked only.

## v1.21 — Device-specific root payloads (versionCode 13)

- Split the Lantern payload into two builds from one source:
  `timer-eureka` for the Quest 3 and `timer-panther` for the Quest 3S.
- Quest 3 addresses are unchanged from the verified 1.20 artifact. Quest 3S
  addresses come from its own vmlinux: allocation site `0xffffffc0082bc730`,
  `selinux_state` `0xffffffc00a9431d8`, `sysctl_perf_event_paranoid`
  `0xffffffc00a6ea208`.
- Both payloads check `ro.product.device` before tracing. A mismatched payload
  exits with `TARGET_MISMATCH` without tracing, spraying or writing.
- A device build other than the one the addresses and slab geometry were
  calibrated for logs `BUILD_MISMATCH` and exits 5 before tracefs. It does not
  run with an uncalibrated image, so no write goes to a guessed address.
- The app reads the connected device's `ro.product.device`, pushes only the
  matching asset as `/data/local/tmp/timer`, and fails clearly on an unsupported
  codename instead of running the Quest 3 payload everywhere.
- `build.sh` and `build.ps1` produce both binaries; `bin/timer` remains a Quest 3
  alias for existing scripts.
- Quest 3S runtime is **not** device-verified in this build (no Quest 3S was
  attached); its payload is compiled and gated but untested on hardware.

## v1.20 — The ecosystem update (versionCode 12)

### Design and navigation

- New Lantern design system: `#27C45A` accent, `#101410` background, `#17231A`
  cards, with the same tokens used on phones and Quest.
- Seven primary destinations: Home, Mods, Root, Tools, AI Assistant, Developer
  Hub and Settings.
- Responsive shell: bottom navigation below 600 dp, navigation rail at or above
  720 dp, content capped at 980 dp for headsets.

### Home

- Live device dashboard: manufacturer/model, Android release and API, build ID,
  primary ABI, RAM, internal storage, ROOTBEER version.
- Detected root state, ADB state and bundled components.
- Recent operations from the durable activity log.
- Update notification with the existing GitHub release channel.

### Root

- Dedicated Root hub that re-probes `su` at open time. A device without root is
  reported as unsupported; no success is synthesised.
- Root implementation, uid, SELinux mode and discovered `su` paths.
- Capability list for privileged operations, with the limitations spelled out.
- Operation history, error guidance and a link to the existing Lantern root flow
  and su policy screens.
- Diagnostic report export for staff.

### CPU

- Reads `/sys/devices/system/cpu/cpufreq/policy*` only; no other paths are ever
  written.
- Shows clusters, current frequency, hardware range, current limits, available
  governors and advertised frequencies.
- Changes are validated against the policy's own governor list and frequency
  table, applied through ADB `su`, read back, and refused if the kernel did not
  accept them.
- One-tap restore of the pre-change snapshot for the current boot.
- Thermal limits, cooling devices and regulators are never touched.

### Mods

- Installed-package list with search, category filter, signer digest, version,
  SDK levels, ABIs and APK size.
- Local APK inspection: trust classification (Verified / Community /
  Experimental), compatibility items and blocking issues.
- Install through Android's installer, package backup and restore, uninstall
  and enable/disable where the platform permits it.
- Optional `assets/rootbeer/mod.json` `developer` credit, shown only when the
  archive declares it.
- Backups are copied to app-private storage and listed with restore/delete.

### Frida

- Status, version, device ABI, running PID and service log.
- Installs a user-supplied binary only: ELF header architecture check, SHA-256
  computed locally, optional expected-digest comparison, digest re-check on the
  device after the push.
- Explicit authorization switch and a confirmation dialog before installation.
- Start, stop and uninstall the service. No injection, no stealth, no automatic
  download.

### Tools

- Device information, log viewer with filter and copy, package inspector,
  storage overview, backup manager.
- Compatibility checker that runs real per-device checks.
- Diagnostic report writer and Android share sheet.
- Update center with release channel, notes and artifact verification.

### AI assistant

- Chat with persisted conversation history (JSON in app-private storage).
- Streaming SSE responses for OpenAI-compatible endpoints, Markdown rendering
  with fenced code blocks and copy buttons.
- Provider presets, base URL, model, temperature, streaming toggle and system
  instructions.
- API key encrypted with an AES-GCM key held by the Android Keystore; plaintext
  is never written, logged or exported.
- Connection test with the provider's real error text.
- No tools, no device access and no automatic privileged commands.

### Developer Hub

- Architecture and security documentation.
- APK metadata validator with trust classification and compatibility results.
- Mod submission guidelines and issue templates for bugs, features, beta
  feedback and mod submissions.
- Contributor credits and this changelog.

### Community

- Bug, feature, beta and mod-submission forms that open a pre-filled GitHub
  issue with device facts.
- Local list of reports opened from the device; status is read on GitHub.

### Under the hood

- `core/`: `Shell`, `RootOps`, `DeviceInfo`, `ActivityLog`, `DiagnosticReport`.
- `cpu/`: `CpuManager` with pure `CpuRules` covered by unit tests.
- `mods/`: `ModManager` with pure classification/compatibility rules covered by
  unit tests.
- `ai/`: `AiClient`, `AiKeyStore`, `AiConversationStore`, Markdown parser.
- `frida/`: `FridaManager`.
- New unit tests: CPU validation (12), mod rules (7), Markdown (7).
- `versionCode` 12, `versionName` 1.20.

### Verification

- `:app:assembleDebug` and `:app:testDebugUnitTest` pass.
- No Android phone or Meta Quest was attached during this build, so runtime
  behaviour on a device (root probe, cpufreq writes, Frida service, installer
  flows) is **not** verified here. See `README.md` for what to check on hardware.
