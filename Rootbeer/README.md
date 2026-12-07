# ROOTBEER v1.21

ROOTBEER is an Android and Meta Quest toolkit: root management, reversible CPU
control, authorised Frida debugging, package and mod management, diagnostics,
developer tooling and an integrated AI assistant.

This document covers the app in `Rootbeer/`. The repository root README covers
the Lantern root payload itself.

- Version: `1.21` (`versionCode` 13)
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

The phone layout uses a bottom navigation bar; screens 720 dp wide or more
(Quest, tablets) switch to a navigation rail. Pages share one spacing scale and
a 980 dp content cap so text stays readable in a headset.

## Navigation

1. **Home** — live device dashboard, component status, recent operations.
2. **Mods** — installed packages, APK inspection, backups.
3. **Root** — root capability report, recovery guidance, CPU and root-app
   sub-pages.
4. **Tools** — device info, logs, packages, storage, backups, compatibility,
   diagnostics, Frida, updates.
5. **AI Assistant** — chat and provider configuration.
6. **Developer Hub** — docs, APK validator, guidelines, changelog, community.
7. **Settings** — theme, ADB pairing, update channel and su policy.

## Feature notes and honest limits

### Device information

Read from `Build`, `ActivityManager`, `StatFs` and the kernel at call time. No
model name, path or version is hard-coded.

### Root

`RootOps` probes the `su` binary and runs `id`. A device without root is
reported as **not available**; the app never claims a privileged operation it
did not perform. The Root hub lists which operations are possible right now.

The existing Lantern flow (wireless ADB pairing plus payload) lives behind
**Open the root flow**, and the su policy manager behind **Root apps**.

Two payloads ship in `assets/payload`: `timer-eureka` for the Quest 3 and
`timer-panther` for the Quest 3S. The session asks the connected device for
`ro.product.device`, pushes only the matching binary as `/data/local/tmp/timer`,
and the binary itself refuses to run on the other headset (`TARGET_MISMATCH`).
A build other than the one its addresses and slab geometry were calibrated for
is refused with `BUILD_MISMATCH` before tracefs; it does not run an exploit
against an uncalibrated image.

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

### AI assistant

- OpenAI-compatible `POST {baseUrl}/chat/completions`, JSON or SSE.
- Provider presets (OpenAI, OpenRouter, Groq, Together, local Ollama/llama.cpp).
- Streaming toggle, model, temperature, system instructions.
- The key is encrypted with AES-GCM under a non-exportable Android Keystore key.
  There is no plaintext fallback: if the Keystore refuses, the save fails and the
  UI says so.
- Conversation history is JSON in app-private storage, capped at 30 threads.
- The assistant has no tools, no root channel and no way to issue a command.
  Device changes always go through a separate screen with its own confirmation.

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

They do not replace device testing.

## What still needs a device

No phone or headset was attached during this release build, so these are **not
verified**:

- the `su` probe on a rooted Quest and on an unrooted phone;
- the Quest 3S payload end to end (the panther addresses are extracted from its
  vmlinux, but no Quest 3S was attached during this build);
- real cpufreq reads and a governor change plus restore;
- the Frida push, digest re-check, start/stop and log tail;
- Android installer, backup and restore flows;
- the AI connection against a real provider key;
- layout on a headset at Quest resolution.

## Changelog

See [CHANGELOG.md](CHANGELOG.md).
