package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.data.Accent
import com.rootbeergroup.rootbeer.data.AppSettings
import com.rootbeergroup.rootbeer.data.DefaultSuPolicy
import com.rootbeergroup.rootbeer.data.ThemeMode
import com.rootbeergroup.rootbeer.update.Updater

@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onOpenWirelessSettings: () -> Unit,
    onForgetKey: () -> Unit,
    updateState: Updater.State,
    currentVersion: String,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenReleases: () -> Unit,
) {
    var showForgetDialog by remember { mutableStateOf(false) }
    var hostText by remember(settings.adbHost) { mutableStateOf(settings.adbHost) }
    var portText by remember(settings.adbPort) { mutableStateOf(settings.adbPort.toString()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionCard(
            title = "Appearance",
            subtitle = "Theme and accent colour are stored on this device.",
        ) {
            Text(
                text = "Theme",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { onUpdate { it.copy(themeMode = mode) } },
                        label = { Text(mode.label) },
                        leadingIcon = if (settings.themeMode == mode) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else null,
                    )
                }
            }

            Text(
                text = "Accent",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Accent.entries.forEach { accent ->
                    AccentSwatch(
                        accent = accent,
                        selected = settings.accent == accent,
                        onClick = { onUpdate { it.copy(accent = accent) } },
                    )
                }
            }
        }

        SectionCard(
            title = "Wireless ADB",
            subtitle = "adbd listens on localhost. The app authenticates with its own RSA key.",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = hostText,
                    onValueChange = { value ->
                        hostText = value
                        if (value.isNotBlank()) {
                            onUpdate { it.copy(adbHost = value.trim()) }
                        }
                    },
                    label = { Text("Host") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { value ->
                        if (value.length <= 5 && value.all { it.isDigit() }) {
                            portText = value
                            value.toIntOrNull()?.let { port ->
                                if (port in 1..65535) onUpdate { it.copy(adbPort = port) }
                            }
                        }
                    },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(110.dp),
                )
            }

            SettingRow(
                title = "Discover with mDNS",
                description = "Find the Wireless Debugging port automatically (recommended).",
            ) {
                Switch(
                    checked = settings.useMdns,
                    onCheckedChange = { checked -> onUpdate { it.copy(useMdns = checked) } },
                )
            }

            SettingRow(
                title = "Auto-connect on launch",
                description = "Reconnect with the paired key when the app opens.",
            ) {
                Switch(
                    checked = settings.autoConnect,
                    onCheckedChange = { checked -> onUpdate { it.copy(autoConnect = checked) } },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenWirelessSettings, shape = CircleShape) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Wireless settings")
                }
                TextButton(onClick = { showForgetDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Forget ADB key")
                }
            }

            Text(
                text = "Pair from the Root screen: enable Wireless debugging in the headset, tap " +
                    "“Pair device with pairing code”, then enter the 6-digit code. The host/port above " +
                    "are only a fallback for `adb tcpip 5555`.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(
            title = "Root behaviour",
            subtitle = "The exploit itself is unchanged from the verified Lantern build.",
        ) {
            Text(
                text = "Root payload",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RootPayloadPicker(
                selected = settings.rootPayload,
                onSelect = { payload -> onUpdate { it.copy(rootPayload = payload) } },
            )
            SettingRow(
                title = "Soft reboot after root",
                description = "Restarts zygote so the headset UI reloads, then opens Magisk. " +
                    "V1.11 starts and verifies a uid-0 daemon first, so root survives even if " +
                    "Magisk does not come back.",
            ) {
                Switch(
                    checked = settings.softReboot,
                    onCheckedChange = { checked -> onUpdate { it.copy(softReboot = checked) } },
                )
            }
            SettingRow(
                title = "Open Magisk",
                description = "Launch the Magisk manager after root (and after the soft reboot).",
            ) {
                Switch(
                    checked = settings.openMagisk,
                    onCheckedChange = { checked -> onUpdate { it.copy(openMagisk = checked) } },
                )
            }
            SettingRow(
                title = "Keep screen on while rooting",
                description = "Prevents the headset from sleeping during the exploit.",
            ) {
                Switch(
                    checked = settings.keepScreenOn,
                    onCheckedChange = { checked -> onUpdate { it.copy(keepScreenOn = checked) } },
                )
            }
            SettingRow(
                title = "Auto-reset Magisk Manager UI",
                description = "Force-stops any pre-root Magisk Manager process after rooting so Superuser & Modules are never greyed out.",
            ) {
                Switch(
                    checked = settings.autoResetMagiskUi,
                    onCheckedChange = { checked -> onUpdate { it.copy(autoResetMagiskUi = checked) } },
                )
            }
            SettingRow(
                title = "Root supervisor (guard.sh)",
                description = "Runs in the background to auto-repair magiskd, /system/bin/su mirror, and app policies.",
            ) {
                Switch(
                    checked = settings.enableSupervisor,
                    onCheckedChange = { checked -> onUpdate { it.copy(enableSupervisor = checked) } },
                )
            }
            if (settings.enableSupervisor) {
                Text(
                    text = "Supervisor duration",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(6, 12, 24).forEach { hours ->
                        FilterChip(
                            selected = settings.supervisorHours == hours,
                            onClick = { onUpdate { it.copy(supervisorHours = hours) } },
                            label = { Text("${hours}h") },
                        )
                    }
                }
            }
            SettingRow(
                title = "Publish /data/local/tmp/su symlink",
                description = "Links /data/local/tmp/su to /system/bin/su for native Quest patchers and root tools.",
            ) {
                Switch(
                    checked = settings.publishTmpSuLink,
                    onCheckedChange = { checked -> onUpdate { it.copy(publishTmpSuLink = checked) } },
                )
            }
            SettingRow(
                title = "Relax headset LED permissions",
                description = "Opens /sys/class/leds/{red,green,blue}/brightness so LED mods work without CAP_DAC_OVERRIDE.",
            ) {
                Switch(
                    checked = settings.relaxLedPerms,
                    onCheckedChange = { checked -> onUpdate { it.copy(relaxLedPerms = checked) } },
                )
            }
            SettingRow(
                title = "Wait for cold-boot settle (75s)",
                description = "Waits for Android to settle after a cold boot before running the exploit so system_server stays stable.",
            ) {
                Switch(
                    checked = settings.waitForBootSettle,
                    onCheckedChange = { checked -> onUpdate { it.copy(waitForBootSettle = checked) } },
                )
            }
            SettingRow(
                title = "Auto-warm & retry tracefs",
                description = "Primes tracefs with a read-only probe and retries once if pre-plant discovery fails.",
            ) {
                Switch(
                    checked = settings.autoRetryTracefs,
                    onCheckedChange = { checked -> onUpdate { it.copy(autoRetryTracefs = checked) } },
                )
            }
            Text(
                text = "Default policy for unlisted apps",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DefaultSuPolicy.entries.forEach { policy ->
                    FilterChip(
                        selected = settings.defaultSuPolicy == policy,
                        onClick = { onUpdate { it.copy(defaultSuPolicy = policy) } },
                        label = {
                            Text(if (policy == DefaultSuPolicy.DENY_SAFE) "Deny (VR safe)" else "Leave default")
                        },
                    )
                }
            }
            Text(
                text = settings.defaultSuPolicy.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(
            title = "Updates",
            subtitle = "Rootbeer checks GitHub on launch. This button checks again now.",
        ) {
            UpdateStatus(
                state = updateState,
                currentVersion = currentVersion,
                onCheck = onCheckUpdate,
                onDownload = onDownloadUpdate,
                onInstall = onInstallUpdate,
                onOpenReleases = onOpenReleases,
            )
        }

        SectionCard(
            title = "About",
            subtitle = "Rootbeer · com.rootbeergroup.rootbeer · V$currentVersion",
        ) {
            Text(
                text = "CVE-2026-98260 · Quest 3 / Quest 3S · HorizonOS 2.10",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Root is runtime-only. The payload never writes to /system, /vendor, " +
                    "/product, /system_ext or /odm and never touches a block device. The " +
                    "/system/bin/su entry is a tmpfs bind mount that disappears on reboot.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Credits: No signal · Eclipse · Jammantech · Rootbeer Group",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.size(10.dp))
    }

    if (showForgetDialog) {
        AlertDialog(
            onDismissRequest = { showForgetDialog = false },
            title = { Text("Forget ADB key?") },
            text = {
                Text(
                    "The app will disconnect and generate a new ADB identity. " +
                        "The next connection will ask you to allow debugging in the headset again."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetDialog = false
                        onForgetKey()
                    }
                ) { Text("Forget") }
            },
            dismissButton = {
                TextButton(onClick = { showForgetDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun AccentSwatch(
    accent: Accent,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val color = when (accent) {
        Accent.DYNAMIC -> Color(0xFF7C4DFF)
        Accent.MAGENTA -> Color(0xFFFF6FB5)
        Accent.BLUE -> Color(0xFF8CC7FF)
        Accent.GREEN -> Color(0xFF76E0A1)
        Accent.ORANGE -> Color(0xFFFFB066)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(74.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(
                    if (accent == Accent.DYNAMIC) {
                        Brush.sweepGradient(
                            listOf(
                                Color(0xFF7C4DFF),
                                Color(0xFFFF6FB5),
                                Color(0xFFFFB066),
                                Color(0xFF76E0A1),
                                Color(0xFF8CC7FF),
                                Color(0xFF7C4DFF),
                            )
                        )
                    } else {
                        Brush.linearGradient(listOf(color, color))
                    }
                )
                .then(
                    if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color(0xFF121419),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.size(5.dp))
        Text(
            text = accent.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
