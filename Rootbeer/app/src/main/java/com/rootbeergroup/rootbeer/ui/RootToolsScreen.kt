package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.core.RootOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SHELL_PRESETS = listOf(
    "id" to "id",
    "SELinux" to "getenforce",
    "Magisk ver" to "magisk -v",
    "magiskd PID" to "pidof magiskd",
    "su link" to "ls -la /system/bin/su /data/local/tmp/su",
    "Root result" to "cat /data/local/tmp/rootbeer_result",
    "Guard log" to "tail -n 30 /data/local/tmp/rootbeer_guard.log",
    "User apps" to "pm list packages -3",
)

@Composable
fun RootShellScreen(
    app: RootbeerApp,
    adbState: AdbState,
    rootAvailable: Boolean,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var command by remember { mutableStateOf("id") }
    var asRoot by remember { mutableStateOf(true) }
    var running by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf("") }
    var exitCode by remember { mutableStateOf<Int?>(null) }
    var lastRan by remember { mutableStateOf("") }

    fun execute(cmd: String) {
        val trimmed = cmd.trim()
        if (trimmed.isEmpty() || running) return
        command = trimmed
        running = true
        lastRan = trimmed
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (asRoot) {
                    val r = RootOps.runAsRoot(trimmed, timeoutMs = 15_000, adb = app.adb)
                    if (r == null) {
                        Pair("Root is not available. Root the headset or switch to ADB Shell.", -1)
                    } else {
                        Pair(r.output.ifBlank { "(no output)" }, r.exitCode)
                    }
                } else {
                    if (adbState !is AdbState.Connected) {
                        Pair("Wireless ADB is not connected.", -1)
                    } else {
                        runCatching {
                            val r = app.adb.shell(trimmed, timeoutMs = 15_000)
                            Pair(r.output.trim().ifBlank { "(no output)" }, r.exitCode)
                        }.getOrElse { err ->
                            Pair(err.message ?: err.javaClass.simpleName, -1)
                        }
                    }
                }
            }
            output = result.first
            exitCode = result.second
            running = false
        }
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Root Shell",
                subtitle = "Run quick commands as root (Magisk or daemon) or over ADB shell.",
                icon = Icons.Rounded.Terminal,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = asRoot,
                    onClick = { asRoot = true },
                    label = { Text("Root (uid 0)") },
                )
                FilterChip(
                    selected = !asRoot,
                    onClick = { asRoot = false },
                    label = { Text("ADB Shell") },
                )
                Spacer(Modifier.weight(1f))
                StatusPill(
                    text = if (asRoot) {
                        if (rootAvailable) "ROOT READY" else "NO ROOT"
                    } else {
                        if (adbState is AdbState.Connected) "ADB READY" else "ADB OFFLINE"
                    },
                    color = if ((asRoot && rootAvailable) || (!asRoot && adbState is AdbState.Connected)) {
                        BeerGreen
                    } else {
                        BeerAmber
                    },
                )
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SHELL_PRESETS.forEach { (label, preset) ->
                    SuggestionChip(
                        onClick = { execute(preset) },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                label = { Text(if (asRoot) "Root command" else "ADB shell command") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { execute(command) },
                    enabled = !running && command.isNotBlank(),
                ) {
                    if (running) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Running…")
                    } else {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Run")
                    }
                }
                if (output.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(output))
                            scope.launch { snackbarHostState.showSnackbar("Output copied") }
                        },
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy")
                    }
                    IconButton(onClick = { output = ""; exitCode = null; lastRan = "" }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear output")
                    }
                }
            }
        }

        if (output.isNotEmpty()) {
            BeerCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$ $lastRan",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    exitCode?.let { code ->
                        StatusPill(
                            text = "exit $code",
                            color = if (code == 0) BeerGreen else BeerRed,
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            text = output,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp, max = 380.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
fun PowerControlsScreen(
    app: RootbeerApp,
    adbState: AdbState,
    rootAvailable: Boolean,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var confirmAction by remember { mutableStateOf<String?>(null) }
    var guardPid by remember { mutableStateOf("") }
    var guardLog by remember { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick, adbState, rootAvailable) {
        val status = withContext(Dispatchers.IO) {
            val pid = runCatching {
                app.adb.shell(
                    "cat /data/local/tmp/rootbeer_guard.pid 2>/dev/null"
                ).output.trim()
            }.getOrDefault("")
            val log = runCatching {
                app.adb.shell(
                    "tail -n 18 /data/local/tmp/rootbeer_guard.log 2>/dev/null"
                ).output.trim()
            }.getOrDefault("")
            pid to log
        }
        guardPid = status.first
        guardLog = status.second
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Magisk & Power Controls",
                subtitle = "Quick recovery actions for Magisk Manager, the root supervisor, and headset reboots.",
                icon = Icons.Rounded.PowerSettingsNew,
            )
            ActionRow(
                title = "Restart Magisk Manager",
                subtitle = "Force-stops and reopens Magisk so Superuser & Modules refresh against live magiskd.",
                icon = Icons.Rounded.Refresh,
                onClick = {
                    if (busy != null) return@ActionRow
                    busy = "magisk"
                    scope.launch {
                        val pkg = withContext(Dispatchers.IO) {
                            val listed = runCatching {
                                app.adb.shell("pm list packages 2>/dev/null").output
                            }.getOrDefault("")
                            val found = listed.lineSequence()
                                .map { it.removePrefix("package:").trim() }
                                .filter { it.contains("magisk", ignoreCase = true) }
                                .toList()
                            listOf("com.singularity.magisk", "com.topjohnwu.magisk")
                                .firstOrNull { it in found }
                                ?: found.firstOrNull()
                        }
                        if (pkg != null) {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    app.adb.shell(
                                        "am force-stop '$pkg'; sleep 1; " +
                                            "monkey -p '$pkg' -c android.intent.category.LAUNCHER 1"
                                    )
                                }
                            }
                            snackbarHostState.showSnackbar("Restarted $pkg")
                        } else if (!openMagiskApp(context)) {
                            snackbarHostState.showSnackbar("Magisk app is not installed.")
                        }
                        busy = null
                    }
                },
            )
            ActionRow(
                title = "Soft reboot (restart zygote)",
                subtitle = "Reloads the VR UI and framework while keeping runtime root active.",
                icon = Icons.Rounded.RestartAlt,
                onClick = { confirmAction = "soft_reboot" },
            )
            ActionRow(
                title = "Full reboot headset",
                subtitle = "Cleanly restarts the headset (clears runtime root until next session).",
                icon = Icons.Rounded.PowerSettingsNew,
                onClick = { confirmAction = "reboot" },
            )
        }

        BeerCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Root Supervisor (guard.sh)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (guardPid.isNotBlank()) "PID $guardPid · watching magiskd & su mirror"
                        else "Not running or ADB disconnected",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { refreshTick++ }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh supervisor status")
                }
            }
            if (guardLog.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = guardLog,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                    )
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }

    val pending = confirmAction
    if (pending != null) {
        val isFull = pending == "reboot"
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            title = { Text(if (isFull) "Reboot headset?" else "Soft reboot (restart zygote)?") },
            text = {
                Text(
                    if (isFull) {
                        "This performs a full headset reboot. Runtime root will need to be re-run after startup."
                    } else {
                        "This restarts Android's zygote process. The VR UI will reload for ~20–40 seconds."
                    }
                )
            },
            confirmButton = {
                Button(
                    colors = if (isFull) {
                        ButtonDefaults.buttonColors(containerColor = ErrRed)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    onClick = {
                        confirmAction = null
                        scope.launch {
                            val cmd = if (isFull) "svc power reboot || reboot" else "setprop ctl.restart zygote"
                            val res = RootOps.runAsRoot(cmd, timeoutMs = 10_000, adb = app.adb)
                            if (res == null) {
                                snackbarHostState.showSnackbar("Root is required for this action.")
                            } else {
                                snackbarHostState.showSnackbar(
                                    if (isFull) "Reboot requested" else "Soft reboot requested"
                                )
                            }
                        }
                    },
                ) {
                    Text(if (isFull) "Reboot" else "Soft reboot")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAction = null }) { Text("Cancel") }
            },
        )
    }
}
