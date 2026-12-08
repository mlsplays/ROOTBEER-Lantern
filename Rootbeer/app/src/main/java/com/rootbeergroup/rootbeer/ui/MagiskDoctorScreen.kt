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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.root.CheckState
import com.rootbeergroup.rootbeer.root.MagiskHealthReport
import com.rootbeergroup.rootbeer.root.MagiskModule
import kotlinx.coroutines.launch

@Composable
fun MagiskDoctorScreen(
    app: RootbeerApp,
    adbState: AdbState,
    onOpenModules: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<MagiskHealthReport?>(null) }
    var loading by remember { mutableStateOf(true) }
    var repairing by remember { mutableStateOf(false) }
    var togglingZygisk by remember { mutableStateOf(false) }
    var repairSteps by remember { mutableStateOf<List<String>>(emptyList()) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick, adbState is AdbState.Connected) {
        loading = true
        report = app.doctor.inspect()
        loading = false
    }

    val current = report

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Magisk Doctor",
                subtitle = "Live 10-point Root & Magisk health check with 1-tap repair.",
                icon = Icons.Rounded.HealthAndSafety,
                trailing = {
                    if (loading || repairing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { refreshTick++ }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Re-check health")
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
                        text = if (current.allHealthy) "ALL HEALTHY"
                        else "${current.healthyCount}/${current.checks.size} OK",
                        color = when {
                            current.allHealthy -> BeerGreen
                            current.checks.any { it.state == CheckState.FAIL } -> BeerRed
                            else -> BeerAmber
                        },
                    )
                    StatusPill(
                        text = if (current.zygiskEnabled) "ZYGISK ON" else "ZYGISK OFF",
                        color = if (current.zygiskEnabled) BeerBlue else MaterialTheme.colorScheme.outline,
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
                            val result = app.doctor.repairAll { step ->
                                scope.launch { repairSteps = repairSteps + step }
                            }
                            report = app.doctor.inspect()
                            app.probeRoot()
                            repairing = false
                            snackbarHostState.showSnackbar(result.summary)
                        }
                    },
                ) {
                    Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (repairing) "Repairing…" else "Repair Root & Magisk")
                }
                OutlinedButton(
                    onClick = {
                        if (!openMagiskApp(context)) {
                            scope.launch { snackbarHostState.showSnackbar("Magisk app is not installed.") }
                        }
                    },
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Open Magisk")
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
                    title = "Zygisk & Modules",
                    subtitle = "Toggle Zygisk in magisk.db or manage installed modules.",
                    icon = Icons.Rounded.Extension,
                )
                SettingRow(
                    title = "Enable Zygisk",
                    description = "Persists settings.zygisk in magisk.db. Takes effect after a soft reboot or next root session.",
                ) {
                    Switch(
                        checked = current.zygiskEnabled,
                        enabled = !togglingZygisk && adbState is AdbState.Connected,
                        onCheckedChange = { want ->
                            togglingZygisk = true
                            scope.launch {
                                val res = app.doctor.setZygiskEnabled(want)
                                togglingZygisk = false
                                res.onSuccess {
                                    refreshTick++
                                    snackbarHostState.showSnackbar(
                                        if (want) "Zygisk enabled (soft reboot to apply)"
                                        else "Zygisk disabled (soft reboot to apply)"
                                    )
                                }.onFailure { err ->
                                    snackbarHostState.showSnackbar(err.message ?: "Could not update Zygisk")
                                }
                            }
                        },
                    )
                }
                ActionRow(
                    title = "Manage Magisk Modules",
                    subtitle = "Enable, disable, or mark installed modules under /data/adb/modules",
                    icon = Icons.Rounded.Extension,
                    onClick = onOpenModules,
                )
            }

            BeerCard {
                CardHeader(
                    title = "Health checks",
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
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
fun MagiskModulesScreen(
    app: RootbeerApp,
    adbState: AdbState,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    var modules by remember { mutableStateOf<List<MagiskModule>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick, adbState is AdbState.Connected) {
        loading = true
        error = null
        app.doctor.listModules()
            .onSuccess { modules = it }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Magisk Modules",
                subtitle = "Installed modules under /data/adb/modules. Changes apply after a soft reboot.",
                icon = Icons.Rounded.Extension,
                trailing = {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { refreshTick++ }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh modules")
                        }
                    }
                },
            )
            error?.let {
                NoteBanner(it, NoteTone.WARN)
            }
            if (!loading && error == null && modules.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.Extension,
                    title = "No Magisk modules installed",
                    body = "Modules installed via Magisk Manager appear in /data/adb/modules and can be toggled here.",
                )
            } else {
                modules.forEach { mod ->
                    ThinDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = mod.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                StatusPill(
                                    text = mod.version,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (mod.pendingRemove) {
                                    StatusPill(text = "REMOVING", color = BeerRed)
                                }
                            }
                            Text(
                                text = "${mod.id} · by ${mod.author}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (mod.description.isNotBlank()) {
                                Text(
                                    text = mod.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    app.doctor.setModuleRemove(mod.id, !mod.pendingRemove)
                                        .onSuccess {
                                            refreshTick++
                                            snackbarHostState.showSnackbar(
                                                if (!mod.pendingRemove) "${mod.name} marked for removal"
                                                else "Cancelled removal of ${mod.name}"
                                            )
                                        }
                                        .onFailure { err ->
                                            snackbarHostState.showSnackbar(err.message ?: "Failed")
                                        }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (mod.pendingRemove) Icons.Rounded.RestoreFromTrash
                                else Icons.Rounded.DeleteOutline,
                                contentDescription = if (mod.pendingRemove) "Cancel removal" else "Mark for removal",
                                tint = if (mod.pendingRemove) BeerAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = mod.enabled,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    app.doctor.setModuleEnabled(mod.id, enabled)
                                        .onSuccess {
                                            refreshTick++
                                            snackbarHostState.showSnackbar(
                                                "${mod.name} ${if (enabled) "enabled" else "disabled"}"
                                            )
                                        }
                                        .onFailure { err ->
                                            snackbarHostState.showSnackbar(err.message ?: "Failed")
                                        }
                                }
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}
