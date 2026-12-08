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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.core.DeviceInfo
import com.rootbeergroup.rootbeer.core.DeviceSnapshot
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.update.Updater
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    app: RootbeerApp,
    adbState: AdbState,
    rootState: RootSession.UiState,
    updateState: Updater.State,
    onConnectAdb: () -> Unit,
    onPairAdb: () -> Unit,
    onDisconnectAdb: () -> Unit,
    onNavigate: (Dest) -> Unit,
    onOpenSettings: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenReleases: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity by app.activity.state.collectAsState()
    var snapshot by remember { mutableStateOf<DeviceSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshToken by remember { mutableStateOf(0) }

    LaunchedEffect(refreshToken) {
        loading = true
        snapshot = DeviceInfo.snapshot(context, adb = app.adb)
        loading = false
    }

    PageColumn {
        BeerCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ROOTBEER",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "Android & Meta Quest development toolkit",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    IconButton(onClick = { refreshToken++ }) {
                        Icon(
                            imageVector = Icons.Rounded.Smartphone,
                            contentDescription = "Refresh device information",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                StatusPill(
                    text = "v${app.updater.currentVersion()}",
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        val device = snapshot
        BeerCard {
            CardHeader(
                title = device?.model?.ifBlank { "This device" } ?: "Reading device…",
                subtitle = device?.let {
                    "${it.platformLabel} · Android ${it.androidRelease} · API ${it.sdkInt}"
                },
                icon = Icons.Rounded.Smartphone,
            )
            when {
                device == null -> Text(
                    text = "Collecting device information…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusPill(
                            text = if (device.root.available) "ROOT AVAILABLE" else "NO ROOT",
                            color = if (device.root.available) BeerGreen else BeerAmber,
                        )
                        StatusPill(
                            text = device.abis.firstOrNull() ?: "unknown ABI",
                            color = BeerBlue,
                        )
                        StatusPill(
                            text = if (device.selinuxEnforcing == true) "ENFORCING"
                            else if (device.selinuxEnforcing == false) "PERMISSIVE" else "SELINUX ?",
                            color = if (device.selinuxEnforcing == true) BeerBlue else BeerAmber,
                        )
                    }
                    KeyValueRow("Model", "${device.manufacturer} ${device.model}".trim())
                    KeyValueRow("Codename", device.device.ifBlank { "—" }, mono = true)
                    KeyValueRow("Build", device.buildId.ifBlank { "—" }, mono = true)
                    KeyValueRow("Security patch", device.securityPatch.ifBlank { "—" })
                    KeyValueRow("Kernel", device.kernel.ifBlank { "—" }, mono = true)
                    val internal = device.storage.firstOrNull()
                    if (internal != null && internal.totalBytes > 0) {
                        ThinDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Storage",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = "${DeviceInfo.formatBytes(internal.usedBytes)} used of " +
                                        DeviceInfo.formatBytes(internal.totalBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            StatTile(
                                value = DeviceInfo.formatBytes(internal.freeBytes),
                                label = "free",
                            )
                        }
                        LinearProgressIndicator(
                            progress = { internal.usedFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            color = if (internal.usedFraction > 0.92f) BeerRed
                            else MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatTile(
                            value = DeviceInfo.formatBytes(device.totalRamBytes),
                            label = "RAM",
                            modifier = Modifier.weight(1f),
                        )
                        StatTile(
                            value = DeviceInfo.formatUptime(device.uptimeMillis),
                            label = "uptime",
                            modifier = Modifier.weight(1f),
                        )
                        StatTile(
                            value = "${device.storage.size}",
                            label = "volumes",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        BeerCard {
            CardHeader(
                title = "Wireless ADB",
                subtitle = when (adbState) {
                    is AdbState.Connected -> "Connected over ${adbState.via}."
                    AdbState.Connecting -> "Looking for adbd — approve any prompt in the headset."
                    AdbState.NeedsPairing, AdbState.Unauthorized ->
                        "Pair once with the headset's 6-digit code."
                    else -> "Pair once; Rootbeer reconnects automatically after that."
                },
                icon = Icons.Rounded.Wifi,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    text = if (adbState is AdbState.Connected) "CONNECTED" else "OFFLINE",
                    color = if (adbState is AdbState.Connected) BeerGreen else BeerAmber,
                )
                if (adbState is AdbState.Connected) {
                    Text(
                        text = "shell uid ${adbState.shellUid}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (adbState is AdbState.Connected) {
                    OutlinedButton(onClick = onConnectAdb) { Text("Reconnect") }
                    OutlinedButton(onClick = onDisconnectAdb) { Text("Disconnect") }
                } else {
                    Button(
                        onClick = onConnectAdb,
                        enabled = adbState !is AdbState.Connecting,
                    ) {
                        Text("Connect")
                    }
                    OutlinedButton(
                        onClick = onPairAdb,
                        enabled = adbState !is AdbState.Connecting,
                    ) {
                        Text("Pair")
                    }
                }
            }
            if (adbState is AdbState.Error) {
                Text(
                    text = adbState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = BeerRed,
                )
            } else if (adbState !is AdbState.Connected) {
                Text(
                    text = "Headset: Settings → Developer → Wireless debugging → Pair device " +
                        "with pairing code.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        BeerCard {
            CardHeader(
                title = "Jump back in",
                subtitle = "Every section is one tap away from here."
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickTile(
                    title = "Root",
                    subtitle = if (rootState.rooted) "active" else "manage",
                    icon = Icons.Rounded.Security,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Dest.ROOT) },
                )
                QuickTile(
                    title = "Mods",
                    subtitle = "install & backup",
                    icon = Icons.Rounded.Extension,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Dest.MODS) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickTile(
                    title = "Tools",
                    subtitle = "frida & logs",
                    icon = Icons.Rounded.Build,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Dest.TOOLS) },
                )
                QuickTile(
                    title = "Settings",
                    subtitle = "ADB & appearance",
                    icon = Icons.Rounded.Settings,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSettings,
                )
            }
        }

        BeerCard {
            CardHeader(
                title = "Components",
                subtitle = "Live status of what this build can use right now.",
            )
            ComponentRow(
                name = "Wireless ADB",
                detail = if (adbState is AdbState.Connected) "connected" else "offline",
                ok = adbState is AdbState.Connected,
            )
            ComponentRow(
                name = "Root access",
                detail = snapshot?.root?.implementation?.takeIf { snapshot?.root?.available == true }
                    ?: "not available",
                ok = snapshot?.root?.available == true,
            )
            ComponentRow(
                name = "Update channel",
                detail = "v${app.updater.currentVersion()} installed",
                ok = updateState !is Updater.State.Error,
            )
        }

        when (updateState) {
            is Updater.State.Available, is Updater.State.Ready, is Updater.State.Downloading -> {
                BeerCard {
                    CardHeader(
                        title = "Update",
                        subtitle = "A newer ROOTBEER release is ready.",
                        icon = Icons.Rounded.SystemUpdate,
                    )
                    UpdateStatus(
                        state = updateState,
                        currentVersion = app.updater.currentVersion(),
                        onCheck = onCheckUpdate,
                        onDownload = onDownloadUpdate,
                        onInstall = onInstallUpdate,
                        onOpenReleases = onOpenReleases,
                    )
                }
            }
            else -> Unit
        }

        BeerCard {
            CardHeader(
                title = "Recent activity",
                subtitle = "Operations this app actually performed.",
                icon = Icons.Rounded.History,
            )
            val recent = activity.take(5)
            if (recent.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.History,
                    title = "Nothing yet",
                    body = "Root runs, CPU changes, installs and Frida operations are recorded here.",
                )
            } else {
                recent.forEach { event ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            text = event.category,
                            color = if (event.ok) BeerGreen else BeerRed,
                        )
                        Spacer(Modifier.width(10.dp))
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
        }

        Spacer(Modifier.size(18.dp))
    }
}

@Composable
private fun QuickTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    BeerCard(modifier = modifier, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ComponentRow(name: String, detail: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color = if (ok) BeerGreen else MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(10.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

