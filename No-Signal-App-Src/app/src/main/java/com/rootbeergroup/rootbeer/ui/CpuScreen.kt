package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.cpu.CpuPolicy
import com.rootbeergroup.rootbeer.cpu.CpuRules
import com.rootbeergroup.rootbeer.cpu.CpuSnapshot
import kotlinx.coroutines.launch

private data class CpuDraft(
    val governor: String,
    val minKhz: Long,
    val maxKhz: Long,
)

@Composable
fun CpuScreen(
    app: RootbeerApp,
    rootAvailable: Boolean,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<CpuSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshToken by remember { mutableStateOf(0) }
    var pending by remember { mutableStateOf<CpuPolicy?>(null) }
    var confirmRestore by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var hasOriginals by remember { mutableStateOf(false) }
    val drafts = remember { mutableStateMapOf<String, CpuDraft>() }

    LaunchedEffect(refreshToken) {
        loading = true
        val fresh = app.cpu.snapshot()
        snapshot = fresh
        hasOriginals = app.cpu.hasOriginals()
        fresh.policies.forEach { policy ->
            drafts[policy.path] = CpuDraft(
                governor = drafts[policy.path]?.governor
                    ?.takeIf { it in policy.governors }
                    ?: policy.governor,
                minKhz = policy.minKhz,
                maxKhz = policy.maxKhz,
            )
        }
        loading = false
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "CPU governor",
                subtitle = "Detected from /sys/devices/system/cpu/cpufreq on this device.",
                icon = Icons.Rounded.Speed,
                trailing = {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { refreshToken++ }) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = "Re-read CPU state",
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
            )
            NoteBanner(
                text = "ROOTBEER only writes scaling_governor, scaling_min_freq and " +
                    "scaling_max_freq inside the policies this kernel exposes. Thermal " +
                    "throttling, cooling devices and hardware safeguards are never changed. " +
                    "Every write is read back, and a reboot restores the kernel defaults.",
                tone = NoteTone.INFO,
            )
            if (!rootAvailable) {
                NoteBanner(
                    text = "Read-only: root is not available, so the values below are shown " +
                        "but cannot be changed. Root the device from the Root screen first.",
                    tone = NoteTone.WARN,
                )
            }
        }

        val current = snapshot
        if (current == null || (loading && current.policies.isEmpty())) {
            BeerCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Reading cpufreq policies…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else if (!current.supported) {
            BeerCard {
                EmptyState(
                    icon = Icons.Rounded.Speed,
                    title = "Not supported on this kernel",
                    body = current.note.ifBlank {
                        "No cpufreq policy directories were found."
                    },
                )
            }
        } else {
            current.policies.forEach { policy ->
                val draft = drafts[policy.path] ?: CpuDraft(
                    policy.governor,
                    policy.minKhz,
                    policy.maxKhz,
                )
                val problem = CpuRules.validate(
                    policy,
                    draft.governor,
                    draft.minKhz,
                    draft.maxKhz,
                )
                val changed = !CpuRules.isUnchanged(
                    policy,
                    draft.governor,
                    draft.minKhz,
                    draft.maxKhz,
                )

                BeerCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = policy.label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Hardware range ${policy.rangeLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = CpuRules.mhz(policy.currentKhz),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                text = "current",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    StatusPill(text = "GOVERNOR ${policy.governor.uppercase()}", color = BeerGreen)

                    Text(
                        text = "Governor",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        policy.governors.forEach { governor ->
                            FilterChip(
                                selected = draft.governor == governor,
                                onClick = {
                                    drafts[policy.path] = draft.copy(governor = governor)
                                },
                                enabled = rootAvailable,
                                label = { Text(governor) },
                            )
                        }
                    }

                    Text(
                        text = "Limits",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FreqPicker(
                            label = "Min",
                            value = draft.minKhz,
                            options = policy.availableKhz.filter { it <= draft.maxKhz },
                            enabled = rootAvailable,
                            onPick = { picked ->
                                drafts[policy.path] = draft.copy(minKhz = picked)
                            },
                        )
                        FreqPicker(
                            label = "Max",
                            value = draft.maxKhz,
                            options = policy.availableKhz.filter { it >= draft.minKhz },
                            enabled = rootAvailable,
                            onPick = { picked ->
                                drafts[policy.path] = draft.copy(maxKhz = picked)
                            },
                        )
                    }

                    KeyValueRow(
                        "Kernel limits",
                        "${CpuRules.mhz(policy.minKhz)} – ${CpuRules.mhz(policy.maxKhz)}",
                    )
                    KeyValueRow(
                        "Selected",
                        "${CpuRules.mhz(draft.minKhz)} – ${CpuRules.mhz(draft.maxKhz)} · " +
                            draft.governor,
                    )

                    if (problem != null) {
                        NoteBanner(text = problem, tone = NoteTone.ERROR)
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { pending = policy },
                            enabled = rootAvailable && problem == null && changed && !busy,
                        ) {
                            Text("Apply…")
                        }
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }
            }

            BeerCard {
                CardHeader(
                    title = "Restore",
                    subtitle = "Writes this boot's original values back and verifies them.",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { confirmRestore = true },
                        enabled = rootAvailable && hasOriginals && !busy,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Restore originals")
                    }
                }
                Text(
                    text = if (hasOriginals) {
                        "A snapshot from this boot is available."
                    } else {
                        "No changes have been made since this device booted, so there is " +
                            "nothing to restore."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.size(16.dp))
    }

    val policy = pending
    if (policy != null) {
        val draft = drafts[policy.path]
        if (draft != null) {
            AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text("Apply to ${policy.label}?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Governor: ${policy.governor} → ${draft.governor}\n" +
                                "Limits: ${CpuRules.mhz(draft.minKhz)} – ${CpuRules.mhz(draft.maxKhz)}"
                        )
                        Text(
                            "A higher minimum or a performance governor raises power draw and " +
                                "heat. The kernel still throttles the SoC; ROOTBEER does not " +
                                "touch thermal limits. Apply only on a device you own.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pending = null
                            scope.launch {
                                busy = true
                                val result = app.cpu.apply(
                                    policy,
                                    draft.governor,
                                    draft.minKhz,
                                    draft.maxKhz,
                                )
                                busy = false
                                snackbarHostState.showSnackbar(result.message)
                                if (result.ok) refreshToken++
                            }
                        },
                    ) { Text("Apply") }
                },
                dismissButton = {
                    TextButton(onClick = { pending = null }) { Text("Cancel") }
                },
            )
        }
    }

    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Restore original CPU settings?") },
            text = {
                Text(
                    "This writes the governor and limits that were read before the first " +
                        "change in this boot, then verifies each value."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRestore = false
                        scope.launch {
                            busy = true
                            val result = app.cpu.restoreOriginals()
                            busy = false
                            snackbarHostState.showSnackbar(result.message)
                            refreshToken++
                        }
                    },
                ) { Text("Restore") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestore = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun FreqPicker(
    label: String,
    value: Long,
    options: List<Long>,
    enabled: Boolean,
    onPick: (Long) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled) {
            Text("$label ${CpuRules.mhz(value)}")
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 280.dp),
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(CpuRules.mhz(option), fontFamily = FontFamily.Monospace) },
                    onClick = {
                        open = false
                        onPick(option)
                    },
                )
            }
        }
    }
}
