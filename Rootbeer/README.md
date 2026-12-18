# ROOTBEER v1.2.4

ROOTBEER is an Android and Meta Quest toolkit: root management, reversible CPU
control, authorised Frida debugging, package and mod management, diagnostics,
developer tooling and an integrated AI assistant.

This document covers the app in `Rootbeer/`. The repository root README covers
the Lantern root payload itself.

- Version: `1.2.4` (`versionCode` 26)
- Package: `com.rootbeergroup.rootbeer`
- minSdk 30, targetSdk 34, compileSdk 34
- Kotlin 2.2, Jetpack Compose (Material 3), AGP 9

## Design

| Token | Value |
|---|---|
| Accent | `#27C45A` |
| Background | `#101410` |
| Card | `#17231A` |
| Error | `#E4675F` |
| Warning | `#F0B85A` |

The bottom bar is fixed to three destinations (Root, Rooty and Superuser apps)
on every screen size; Root is the start page and opens the Lantern root screen
with the Wireless ADB controls inline. The top-bar menu and Quick Jump open the
remaining screens (Home, Mods, Tools, Developer Hub, Settings). Pages share one
spacing scale and a 980 dp content cap so text stays readable in a headset.

## Navigation

1. **Home** — live device dashboard, component status, recent operations.
2. **Mods** — installed packages, APK inspection, backups.
3. **Root** — root capability report, recovery guidance, CPU and root-app
   sub-pages.
4. **Tools** — device info, logs, packages, storage, backups, compatibility,
   diagnostics, Frida, updates.
5. **Rooty** — the AI assistant: chat, free-model setup and voice commands.
6. **Developer Hub** — docs, APK validator, guidelines, changelog, community.
7. **Settings** — theme, ADB pairing, update channel and su policy.

## Feature notes and honest limits

### Device information

Read from `Build`, `ActivityManager`, `StatFs` and the kernel at call time. No
model name, path or version is hard-coded.

### Root

`RootOps` probes `su -c id -u` and, when Magisk is unavailable, the uid-0
Rootbeer daemon through the ADB shell. A device without either is reported as
**not available**; the app never claims a privileged operation it did not
perform. The Root hub lists which operations are possible right now and says
when only the daemon backend is active.

The existing Lantern flow (wireless ADB pairing plus payload) lives behind
**Open the root flow**, and the su policy manager behind **Root apps**. The
session log now includes `daemon_guard=`; if it reports `missing`, the payload
asset was not staged and root will not self-repair until the next run.

Two payloads ship in `assets/payload`: `Lantern-3` for the Quest 3 and
`Lantern-3s` for the Quest 3S. The root flow asks the connected device for
`ro.product.device` and pushes only the matching binary as
`/data/local/tmp/timer`. Root → Supported root settings (also Settings → Root
behaviour) exposes Auto / Lantern-3 / Lantern-3s; a manual choice that
contradicts the reported codename is rejected before anything is pushed, and
the binary itself refuses to run on the other headset (`TARGET_MISMATCH`).
The gate is the kernel release, not the OS incremental. Three calibrated
profiles are accepted: `5.10.252-g6deb404545b9`, `5.10.252-g5f77d6a0d7d3`
and `5.10.252-g3da587732ff5`. All were read from their own vmlinux; the three
image addresses are identical, so one payload per device covers all of them.
On `5.10.252-g3da587732ff5` (Quest 3S build `4183210024500610`) the timer bug
is fixed, so `Lantern-3s` runs its CVE-2026-52910 reuseport chain instead. The
OS builds seen in the field (`53145330026600520` and `53145330033300520` for
Quest 3, `4183210021300610` and `4183210024500610` for Quest 3S) are logged
but not required. Any other kernel is refused with `KERNEL_MISMATCH` before
tracefs, so it never runs against an uncalibrated image.

#### Stability after root

Runtime root has no boot patch to fall back on, so a later `magiskd` death or a
restarted Magisk (new `magisk64` inode) used to break every app's `su` until the
next exploit run. `session.sh` now starts a detached supervisor
(`scripts/guard.sh`) that runs for 12 hours and repairs the three failures that
were making root intermittent:

- restarts `magiskd` when it is gone (permissive boots only, after the payload
  bootstrap window);
- rebuilds the in-memory `/system/bin` mirror when `/system/bin/magisk` is no
  longer the running `magiskd` inode;
- re-seeds newly installed apps as `Deny` so their first `su` cannot block on
the VR approval prompt that never renders.

The guard never writes a partition and never restarts zygote. It stops when the
headset reboots; entering the root flow while root is already active pushes and
arms it, so an app upgrade does not wait for the next exploit run. Separately,
the app refuses to start the exploit while a
`timer` process from an earlier attempt is still parked: that process holds a
failed-plant zombie whose stale timer must not be re-erased in the same boot.

#### Root tools that hard-code `/data/local/tmp/su`

Some native root tools (Quest Tools and several game patchers) invoke
`/data/local/tmp/su` directly instead of resolving `su` from `PATH`. When that
path is missing they run their file operations as their own app UID, so a copy
from another app's private `/data/app/.../lib/<abi>/` fails with
`cp: ...: Permission denied` even though the headset is rooted. When Magisk's
`su` is the backend, and only after the mirror answers Rootbeer's own app UID,
the session publishes `/data/local/tmp/su` as a symlink to the verified
`/system/bin/su` and logs `tmp_su=created`; the guard recreates it at start or
after a mirror rebuild if it is missing. A `su` staged by another tool is left
untouched. Only a
byte-identical copy of Magisk's `su` is replaced: a copy fails `is_client()`
for app UIDs, so the patcher still falls back to an unprivileged `cp`. The copy
is moved to `/data/local/tmp/su.rootbeer-bak` and replaced atomically with the
linked, inode-identical su. The link still goes through Magisk's per-app
policy, so the tool must have an Allow row in **Root apps**.

### CPU

Reads and writes only `/sys/devices/system/cpu/cpufreq/policy<N>/`.

- Every write is checked against the policy's own `scaling_available_governors`
  and `scaling_available_frequencies`, and against `cpuinfo_min_freq` /
  `cpuinfo_max_freq`.
- The value is read back; a kernel that ignores the write produces a failure,
  not a success message.
- The pre-change configuration is stored per boot and can be restored with one
  tap.
- Thermal, cooling-device, regulator and other system paths are never touched.

If the kernel does not expose `cpufreq`, the screen says CPU control is
unsupported and offers nothing to press.

### Frida

ROOTBEER does not download Frida and does not inject into processes.

1. The user selects a `frida-server` binary from Frida's official releases.
2. The ELF header is checked against the device ABI.
3. SHA-256 is computed locally; if the user pasted the published digest it must
   match.
4. After the ADB push, the digest is recomputed on the device; a mismatch
   removes the copy.
5. Start, stop and uninstall are separate actions, with a log tail.

The server is started through a **root backend**, never through the plain adb
shell. A server owned by the adb shell (uid 2000) cannot attach to other apps,
and the shell cannot signal a root-owned process, so Stop used to leave it
running. `frida-server` also needs `CAP_SYS_PTRACE`; whether a given `su` path
keeps it is firmware-dependent, so the app probes `CapEff` and reports the real
result instead of assuming. The Rootbeer uid-0 daemon is preferred when it has
the capability (it avoids Magisk's approval path), with Magisk's `su` as the
fallback. The status card shows the server's real uid, backend and whether
`CAP_SYS_PTRACE` is present; **Restart as root** re-launches a shell-owned or
capability-limited server on the best backend. Stop and Uninstall run through
the same root backend, so a root-owned server can actually be signalled and
removed.

An authorization switch must be enabled before installing or starting.
No stealth, anti-tamper bypass or automatic target injection exists.

### Mods

- Package metadata comes from `PackageManager` and the APK zip directory.
- Classification is local and mechanical: Verified means the archive continues
  the installed signing identity; Community means there is no installed copy to
  compare; Experimental means the SDK/ABI/signature cannot work on this device.
- Installation always goes through Android's installer. Nothing is executed
  automatically.
- Backups copy the base APK and any split APKs the platform exposes, plus
  `meta.json`, into app-private storage.
- A mod may declare `developer` in `assets/rootbeer/mod.json`; the UI shows
  "not declared in the APK" otherwise.

### Diagnostics

`DiagnosticReport` writes a plain-text report containing device facts, root
state, ADB state, storage, CPU policies, component settings and the last 30
operations. It is written to the app's external files directory and shared
through `FileProvider`. The AI key is never included — only whether one exists.

### Rooty (AI assistant)

- OpenRouter only: every other provider preset was removed, so requests go to
  `https://openrouter.ai/api/v1` with one billing relationship.
- The model list contains only free models (`pricing.prompt` and
  `pricing.completion` are both zero) sorted by context window, with
  Nemotron 3 Ultra at the top. "Refresh free models" re-reads OpenRouter's
  `/models` catalogue at runtime.
- Streaming toggle, model, temperature, system instructions. Reasoning tokens
  are surfaced as progress instead of leaving the bubble on "Thinking…".
- The key is encrypted with AES-GCM under a non-exportable Android Keystore key.
  There is no plaintext fallback: if the Keystore refuses, the save fails and the
  UI says so. A key may also be baked in from the untracked
  `local.properties` entry `openrouter.key`; a stored key overrides it. An
  embedded key is extractable from the APK, so such a build is private.
- To bake a key in, add `openrouter.key=<key>` to `Rootbeer/local.properties`
  (gitignored) and rebuild. A fresh clone has no key, so the APK asks for one in
  Setup; the endpoint and free-model list still work without it.
- Conversation history is JSON in app-private storage, capped at 30 threads.
- The assistant has no tools, no root channel and no way to issue a command.
  Device changes always go through a separate screen with its own confirmation.

### Rooty (voice)

- Rooty is the assistant's name and optional voice mode. Turn it on with the
  **Rooty** chip in Chat, grant the microphone permission, and say
  **"Hey Rooty, <action>"**. Listening stops when the AI screen closes, when the
  chip is turned off, when the app goes to the background, and while Rooty is
  speaking. `Stop speaking` (or "Hey Rooty, stop talking") ends a long answer.
- 25 actions are recognised: open Home, Mods, Root, Tools, Developer Hub,
  Settings or Rooty; new / clear conversation; stop; copy, read or repeat the
  last answer; connect or disconnect ADB; check root; open or cancel the root
  flow; open root apps; open the CPU governor; export diagnostics; check for
  updates; open wireless settings; read device status; and help.
- The same 25 actions work when typed in Chat: "open settings" or
  "Hey Rooty, open settings" executes locally, and "stop" works mid-answer.
  Questions still go to the model. The model receives the action list and is
  told it cannot execute them, so it cannot claim to have done so.
- Common phrasings work ("open the settings", "go to root", "show me the
  status", "open the root flow", "stop talking"), but the phrase must start
  with the action. "How do I open root?" is sent to the model instead of
  navigating, and anything else after the wake phrase is a normal question.
- Rooty reads answers aloud by default, whether the question was typed or
  spoken. The speaker icon beside the Rooty chip is the master voice-output
  switch: it also stops the current sentence and mutes action confirmations
  (status, read, repeat).
- Reading uses Android's system text-to-speech. Some Meta headsets ship with
  TTS disabled by device configuration; ROOTBEER detects that within a few
  seconds, shows a clear message instead of hanging on "Speaking…", and keeps
  the written answer available.
- The action catalogue is app-level only. Voice gets exactly the same
  permissions as a tap: "open the root flow" only navigates to the flow, whose
  connected gate and Start button still decide whether rooting begins, and no
  spoken or model-generated text is ever executed as a shell command.
- Rooty uses Android's `SpeechRecognizer`, so it needs a recognition service
  and English support on the device; without one the UI says speech recognition
  is unavailable and the typed chat still works. It is not an always-on hotword
  service: nothing is recorded while the AI screen is closed or the app is in
  the background. Audio handling is performed by the system recognition
  provider, and replies use the system text-to-speech voice.

### Tools

- **Log viewer** — `logcat -d` for this app's own buffer (Android 13+ hides other
  apps' logs from a normal app; the screen says so).
- **Package inspector** — searchable list with manifest, signer and size details.
- **Storage** — volumes plus app data and the largest APKs.
- **Compatibility** — API level, 64-bit ARM, Quest detection, ADB, root, SELinux
  and cpufreq exposure.
- **Update center** — GitHub releases; the APK's package name is verified before
  installation and the platform installer enforces the signing identity.
- **Frida** — see above.

### Developer Hub and Community

The validator parses an APK with `PackageManager` and reports what it actually
contains. Issue forms open `github.com/mlsplays/ROOTBEER-Lantern/issues/new`
with device facts pre-filled; nothing is submitted until the user presses Submit
on GitHub, and ROOTBEER does not poll GitHub for status.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | AI endpoint and GitHub releases |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | mDNS discovery of on-device ADB |
| `QUERY_ALL_PACKAGES` | package inspector and mod manager |
| `REQUEST_INSTALL_PACKAGES` | user-initiated APK installation |

Root is never requested as an Android permission; privileged work goes through
the app's own ADB/`su` session and is only attempted when the device exposes it.

## Build

```sh
cd Rootbeer
export ANDROID_HOME="$HOME/Android/Sdk"        # or C:/Android/Sdk on Windows
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

`gradle.properties` may point at a JDK that is not installed; pass
`-Dorg.gradle.java.home=...` with a JDK 17+ (Android Studio's JBR works).

The debug APK is written to `app/build/outputs/apk/debug/`.

## Tests

JVM unit tests cover the pure rules that decide whether a privileged write is
allowed and how an archive is classified:

- `CpuRulesTest` — 12 tests (path validation, governor membership, frequency
  range and advertised-frequency checks, unchanged detection).
- `ModRulesTest` — 7 tests (signing identity, SDK and ABI compatibility).
- `MarkdownTest` — 7 tests (headings, fences, lists, quotes, unknown syntax).
- `FridaCapsTest` — uid/capability parsing and privilege decisions.
- `PayloadLayoutTest` — 5 tests (payload names, guard ordering, tmp-su rule
  drift, and the no-execution guarantee).

They do not replace device testing.

## Hardware verification

On 2026-12-07 an attached Quest 3 (`eureka`, build `53145330026600520`,
kernel `5.10.252-g6deb404545b9`) was rooted with this build's final payload and
scripts. The session completed (`payload_rc=0`, `SESSION_DONE`), SELinux ended
permissive, `magiskd` stayed up, `root_backend=magisk`, the app UID's
`su -c 'id -u'` returned `0`, and the uid-0 spare daemon also answered. This
run caught and fixed a real hang at the app-UID `su` check: Rootbeer's UID is
now allowed before that check and every prompt-capable `su` call has a kill
timeout.

## What still needs a device

These are **not verified**:

- a repeat of the Quest 3S end-to-end run in this change. The group's field
  report says root works on both Quest 3 and 3S; no 3S or 5f77 device was
  attached here, and the 3S payload is symbol-verified from its own vmlinux;
- real cpufreq reads and a governor change plus restore;
- the Frida push, digest re-check, start/stop and log tail; the new
  capability-aware root launcher and status reporting are build- and
  unit-tested but were not run against a headset in this change;
- the `/data/local/tmp/su` compatibility path against a real native root tool.
  The session/guard create it and `sh -n` accepts the scripts, but Quest Tools
  is closed-source and was not installed for this change;
- Android installer, backup and restore flows;
- the AI connection against OpenRouter's free models;
- Audible Rooty replies on a headset. The attached Quest 3 reports Meta's TTS
  as disabled by device configuration, so the UI's unavailable-voice path was
  verified but no speech was produced; a phone or headset with a working TTS
  engine still needs a listening check. Navigation was checked at the headset's
  500 × 800 panel size.

## Changelog

See [CHANGELOG.md](CHANGELOG.md).
