package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.frida.FridaHealthReport
import com.rootbeergroup.rootbeer.frida.RunningAppProc
import com.rootbeergroup.rootbeer.frida.SystemMonitorSnapshot
import com.rootbeergroup.rootbeer.root.CheckState
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun FridaDoctorScreen(
    app: RootbeerApp,
    adbState: AdbState,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var report by remember { mutableStateOf<FridaHealthReport?>(null) }
    var procs by remember { mutableStateOf<List<RunningAppProc>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var repairing by remember { mutableStateOf(false) }
    var repairSteps by remember { mutableStateOf<List<String>>(emptyList()) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick, adbState is AdbState.Connected) {
        loading = true
        report = app.fridaDoctor.inspect()
        procs = if (adbState is AdbState.Connected) app.fridaDoctor.listRunningApps() else emptyList()
        loading = false
    }

    val current = report

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Frida Server Doctor",
                subtitle = "Live health check for binary, uid 0, CAP_SYS_PTRACE, SELinux, and port 27042.",
                icon = Icons.Rounded.BugReport,
                trailing = {
                    if (loading || repairing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { refreshTick++ }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Re-check Frida")
                        }
                    }
                },
            )
            if (current != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = if (current.allHealthy) "FRIDA HEALTHY"
                        else "${current.healthyCount}/${current.checks.size} OK",
                        color = when {
                            current.allHealthy -> BeerGreen
                            current.checks.any { it.state == CheckState.FAIL } -> BeerRed
                            else -> BeerAmber
                        },
                    )
                    StatusPill(
                        text = if (current.portListening) "PORT 27042 OPEN" else "PORT CLOSED",
                        color = if (current.portListening) BeerGreen else MaterialTheme.colorScheme.outline,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = !repairing && !loading && adbState is AdbState.Connected,
                    onClick = {
                        repairing = true
                        repairSteps = emptyList()
                        scope.launch {
                            val result = app.fridaDoctor.repairAndRestart { step ->
                                scope.launch { repairSteps = repairSteps + step }
                            }
                            report = app.fridaDoctor.inspect()
                            repairing = false
                            snackbarHostState.showSnackbar(result.summary)
                        }
                    },
                ) {
                    Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (repairing) "Repairing…" else "Repair & Restart Frida")
                }
                if (current?.running == true) {
                    OutlinedButton(
                        enabled = !repairing && adbState is AdbState.Connected,
                        onClick = {
                            scope.launch {
                                app.frida.stop()
                                refreshTick++
                                snackbarHostState.showSnackbar("Stopped frida-server")
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop")
                    }
                }
            }
            if (repairSteps.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        repairSteps.forEach { step ->
                            Text(
                                text = "• $step",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }

        if (current != null) {
            BeerCard {
                CardHeader(
                    title = "Frida health checks",
                    subtitle = "Checked ${formatEpoch(current.checkedAt)}",
                )
                current.checks.forEach { check ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatusDot(
                            color = when (check.state) {
                                CheckState.OK -> BeerGreen
                                CheckState.WARN -> BeerAmber
                                CheckState.FAIL -> BeerRed
                            },
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = check.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = check.value,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = when (check.state) {
                                        CheckState.OK -> BeerGreen
                                        CheckState.WARN -> BeerAmber
                                        CheckState.FAIL -> BeerRed
                                    },
                                )
                            }
                            Text(
                                text = check.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        BeerCard {
            CardHeader(
                title = "Running target processes",
                subtitle = "Tap any row to copy its package name for Frida attach.",
                icon = Icons.Rounded.Apps,
            )
            if (procs.isEmpty()) {
                Text(
                    text = if (adbState is AdbState.Connected) "No third-party app processes found."
                    else "Connect wireless ADB to list running app processes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                procs.forEach { proc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                clipboard.setText(AnnotatedString(proc.name))
                                scope.launch {
                                    snackbarHostState.showSnackbar("Copied ${proc.name} (PID ${proc.pid})")
                                }
                            }
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = proc.pid,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(62.dp),
                        )
                        Text(
                            text = proc.name,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${proc.rssKb / 1024} MB",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
fun SystemMonitorScreen(
    app: RootbeerApp,
    adbState: AdbState,
) {
    var snap by remember { mutableStateOf<SystemMonitorSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick, adbState is AdbState.Connected) {
        loading = true
        snap = app.fridaDoctor.readSystemMonitor()
        loading = false
    }

    val current = snap

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Live System Monitor",
                subtitle = "Real-time headset battery, thermals, RAM, uptime, and top processes.",
                icon = Icons.Rounded.Memory,
                trailing = {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { refreshTick++ }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh monitor")
                        }
                    }
                },
            )
            if (current == null) {
                NoteBanner(
                    text = if (adbState is AdbState.Connected) "Reading system stats…"
                    else "Connect wireless ADB to view live headset stats.",
                    tone = NoteTone.WARN,
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile(
                        value = current.batteryPercent?.let { "$it%" } ?: "—",
                        label = current.batteryStatus,
                        modifier = Modifier.weight(1f),
                    )
                    StatTile(
                        value = current.tempCelsius?.let { String.format(Locale.US, "%.1f°C", it) } ?: "—",
                        label = "thermal",
                        modifier = Modifier.weight(1f),
                    )
                    StatTile(
                        value = current.uptimeLabel,
                        label = "uptime",
                        modifier = Modifier.weight(1f),
                    )
                }
                if (current.ramTotalMb > 0) {
                    val frac = (current.ramUsedMb.toFloat() / current.ramTotalMb.toFloat()).coerceIn(0f, 1f)
                    KeyValueRow("Memory", "${current.ramUsedMb} MB / ${current.ramTotalMb} MB (${(frac * 100).toInt()}%)")
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (frac > 0.88f) BeerRed else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (current.topProcs.isNotEmpty()) {
                    ThinDivider()
                    Text(
                        text = "Top memory processes",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    current.topProcs.forEach { proc ->
                        KeyValueRow(
                            label = "${proc.name} (${proc.pid})",
                            value = "${proc.rssKb / 1024} MB",
                            mono = true,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}
