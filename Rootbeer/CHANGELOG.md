# ROOTBEER changelog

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
