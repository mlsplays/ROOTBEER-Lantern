package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.core.DeviceInfo
import com.rootbeergroup.rootbeer.core.DeviceSnapshot
import com.rootbeergroup.rootbeer.core.RootStatus
import com.rootbeergroup.rootbeer.data.AppSettings
import com.rootbeergroup.rootbeer.root.RootSession
import kotlinx.coroutines.launch

@Composable
fun RootHubScreen(
    app: RootbeerApp,
    settings: AppSettings,
    adbState: AdbState,
    rootState: RootSession.UiState,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onOpenRootFlow: () -> Unit,
    onOpenCpu: () -> Unit,
    onOpenApps: () -> Unit,
    onExportReport: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity by app.activity.state.collectAsState()
    var status by remember { mutableStateOf<RootStatus?>(null) }
    var device by remember { mutableStateOf<DeviceSnapshot?>(null) }
    var checking by remember { mutableStateOf(true) }
    var refreshToken by remember { mutableStateOf(0) }

    LaunchedEffect(refreshToken, rootState.rooted) {
        checking = true
        // DeviceInfo already performs the root probe; reuse its result instead
        // of running a second 6-second su/daemon probe and risking a
        // contradictory pair of answers.
        val snapshot = DeviceInfo.snapshot(context, adb = app.adb)
        device = snapshot
        status = snapshot.root
        checking = false
    }

    val resolved = status
    // The probe is the source of truth once it has run, with one exception:
    // without ADB the app cannot reach the uid-0 daemon at all, so the last
    // session result stands instead of flipping the card to "no root".
    val available = when {
        resolved == null -> rootState.rooted
        resolved.available -> true
        adbState !is AdbState.Connected -> rootState.rooted
        else -> false
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Root management",
                subtitle = "Detected from the kernel and the su daemon, never assumed.",
                icon = Icons.Rounded.Security,
                trailing = {
                    if (checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        IconButton(onClick = { refreshToken++ }) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = "Check root again",
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(
                    text = if (available) "ROOT AVAILABLE" else "NO ROOT",
                    color = if (available) BeerGreen else BeerAmber,
                )
                StatusPill(
                    text = if (adbState is AdbState.Connected) "ADB CONNECTED" else "ADB OFFLINE",
                    color = if (adbState is AdbState.Connected) BeerGreen else MaterialTheme.colorScheme.outline,
                )
            }
            KeyValueRow("Implementation", resolved?.implementation ?: "checking…")
            KeyValueRow("su uid", resolved?.uid?.ifBlank { "—" } ?: "—", mono = true)
            KeyValueRow(
                "SELinux",
                when (resolved?.selinuxEnforcing) {
                    true -> "Enforcing"
                    false -> "Permissive"
                    null -> "Unknown"
                },
            )
            KeyValueRow(
                "su binaries",
                resolved?.suPaths?.joinToString(", ").orEmpty().ifBlank { "none found" },
                mono = true,
            )
            KeyValueRow("Checked", formatEpoch(resolved?.checkedAt ?: 0))
            NoteBanner(
                text = if (available && resolved?.available != true &&
                    adbState !is AdbState.Connected
                ) {
                    "Last session reported root; reconnect ADB to verify it again."
                } else {
                    resolved?.detail ?: "Checking the su daemon…"
                },
                tone = if (available) NoteTone.INFO else NoteTone.WARN,
            )
        }

        BeerCard {
            CardHeader(
                title = "Privileged operations",
                subtitle = "What this device can actually do right now.",
            )
            CapabilityRow("Run commands as uid 0", available)
            CapabilityRow("Change CPU governor", available)
            if (!available) {
                NoteBanner(
                    text = "Every operation above needs root. Without it ROOTBEER stays " +
                        "read-only: it still shows device information, packages, logs of its " +
                        "own process, and diagnostics, but it will not pretend a privileged " +
                        "action succeeded.",
                    tone = NoteTone.WARN,
                )
            }
        }

        BeerCard {
            CardHeader(
                title = "Root a device",
                subtitle = "Wireless ADB pairing, then the verified Lantern payload.",
                icon = Icons.Rounded.AdminPanelSettings,
            )
            ActionRow(
                title = if (rootState.rooted) "Root is active" else "Open the root flow",
                subtitle = if (rootState.phase == RootSession.Phase.ROOTING) {
                    "A session is running now"
                } else {
                    "Pair, stage and run the payload with a live log"
                },
                icon = Icons.Rounded.Security,
                onClick = onOpenRootFlow,
            )
            ActionRow(
                title = "Root apps",
                subtitle = if (resolved?.viaDaemon == true) {
                    "Unavailable: Magisk is not running on this boot (daemon backend)"
                } else {
                    "Review and change the su policy for installed apps"
                },
                icon = Icons.Rounded.Apps,
                onClick = onOpenApps,
                enabled = resolved?.viaDaemon != true,
            )
            ActionRow(
                title = "CPU governor",
                subtitle = "Clusters, frequencies and a reversible change",
                icon = Icons.Rounded.Speed,
                onClick = onOpenCpu,
            )
        }

        BeerCard {
            CardHeader(
                title = "Supported root settings",
                subtitle = "These only affect the root flow, not the kernel.",
            )
            Text(
                text = "Root payload",
                style = MaterialTheme.typography.bodyMedium,
            )
            RootPayloadPicker(
                selected = settings.rootPayload,
                onSelect = { payload -> onUpdate { it.copy(rootPayload = payload) } },
            )
            SettingRow(
                title = "Soft reboot after root",
                description = "Restart zygote so the headset UI reloads, then open Magisk.",
            ) {
                Switch(
                    checked = settings.softReboot,
                    onCheckedChange = { checked -> onUpdate { it.copy(softReboot = checked) } },
                )
            }
            SettingRow(
                title = "Open Magisk",
                description = "Launch the manager after the session finishes.",
            ) {
                Switch(
                    checked = settings.openMagisk,
                    onCheckedChange = { checked -> onUpdate { it.copy(openMagisk = checked) } },
                )
            }
            SettingRow(
                title = "Keep the screen on",
                description = "Stops the headset sleeping during the exploit.",
            ) {
                Switch(
                    checked = settings.keepScreenOn,
                    onCheckedChange = { checked -> onUpdate { it.copy(keepScreenOn = checked) } },
                )
            }
        }

        BeerCard {
            CardHeader(
                title = "Recovery guidance",
                subtitle = "What to do when root is not there.",
                icon = Icons.Rounded.RestartAlt,
            )
            GuidanceStep(
                "1",
                "Check ADB first",
                "Root is delivered over wireless ADB. If the ADB dot in the top bar is " +
                    "grey, pair the headset again before retrying.",
            )
            GuidanceStep(
                "2",
                "Reboot, then retry once",
                "The exploit needs a clean tracefs state. A reboot clears a parked " +
                    "process from an earlier attempt.",
            )
            GuidanceStep(
                "3",
                "Read the session log",
                "The root flow prints every stage. The last error line names the stage " +
                    "that failed; the diagnostic report includes it.",
            )
            GuidanceStep(
                "4",
                "Do not stack attempts",
                "If a root session failed after spawning a child, reboot instead of " +
                    "launching a second exploit.",
            )
        }

        BeerCard {
            CardHeader(
                title = "Operation history",
                subtitle = "Root, CPU and package operations from this install.",
                icon = Icons.Rounded.History,
            )
            val relevant = activity.filter { it.category in setOf("ROOT", "CPU", "MODS") }.take(12)
            if (relevant.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.History,
                    title = "No operations recorded",
                    body = "Run a root session or apply a CPU setting and it will appear here.",
                )
            } else {
                relevant.forEach { event ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(color = if (event.ok) BeerGreen else BeerRed)
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(event.title, style = MaterialTheme.typography.bodyMedium)
                            if (event.detail.isNotBlank()) {
                                Text(
                                    text = event.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = formatEpoch(event.at),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
            ActionRow(
                title = "Export a diagnostic report",
                subtitle = "Device, root status, permissions and the latest failures",
                icon = Icons.Rounded.BugReport,
                onClick = onExportReport,
            )
        }

        val deviceInfo = device
        if (deviceInfo != null) {
            BeerCard {
                CardHeader(
                    title = "Device information",
                    subtitle = "${deviceInfo.manufacturer} ${deviceInfo.model}",
                )
                KeyValueRow("Codename", deviceInfo.device.ifBlank { "—" }, mono = true)
                KeyValueRow("Android", "${deviceInfo.androidRelease} (API ${deviceInfo.sdkInt})")
                KeyValueRow("Build", deviceInfo.buildId.ifBlank { "—" }, mono = true)
                KeyValueRow("Hardware", deviceInfo.hardware.ifBlank { "—" }, mono = true)
                KeyValueRow("Architecture", deviceInfo.abis.joinToString(", ").ifBlank { "—" }, mono = true)
                KeyValueRow("Kernel", deviceInfo.kernel.ifBlank { "—" }, mono = true)
            }
        }

        val lastError = activity.firstOrNull { !it.ok }
        if (lastError != null) {
            BeerCard {
                CardHeader(
                    title = "Last reported error",
                    subtitle = "From ${lastError.category} at ${formatEpoch(lastError.at)}",
                    icon = Icons.Rounded.BugReport,
                )
                Text(lastError.title, style = MaterialTheme.typography.bodyMedium)
                if (lastError.detail.isNotBlank()) {
                    Text(
                        text = lastError.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                NoteBanner(
                    text = "Include this text when you report the problem. The diagnostic " +
                        "report adds the full device and component state.",
                    tone = NoteTone.INFO,
                )
            }
        }

        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun CapabilityRow(label: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color = if (ok) BeerGreen else MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            text = if (ok) "supported" else "unavailable",
            style = MaterialTheme.typography.labelSmall,
            color = if (ok) BeerGreen else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun GuidanceStep(number: String, title: String, body: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = number,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
