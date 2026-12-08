package com.rootbeergroup.rootbeer.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.core.DeviceInfo
import com.rootbeergroup.rootbeer.frida.ElfArch
import com.rootbeergroup.rootbeer.frida.FridaStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun FridaScreen(
    app: RootbeerApp,
    adbState: AdbState,
    snackbarHostState: SnackbarHostState,
    onOpenDoctor: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<FridaStatus?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf<String?>(null) }
    var authorized by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<File?>(null) }
    var pickedName by remember { mutableStateOf("") }
    var pickedDigest by remember { mutableStateOf("") }
    var pickedArch by remember { mutableStateOf(ElfArch.UNKNOWN) }
    var expected by remember { mutableStateOf("") }
    var confirmInstall by remember { mutableStateOf(false) }
    var hideCloakLogs by remember { mutableStateOf(true) }

    suspend fun refresh() {
        loading = true
        status = app.frida.status()
        loading = false
    }

    LaunchedEffect(Unit) { refresh() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.cacheDir, "frida").apply { mkdirs() }
                    val target = File(dir, "frida-server")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    target
                }.getOrNull()
            }
            if (file == null) {
                snackbarHostState.showSnackbar("Could not read the selected file")
                return@launch
            }
            picked = file
            pickedName = uri.lastPathSegment?.substringAfterLast('/') ?: "frida-server"
            pickedDigest = app.frida.digestOf(file)
            pickedArch = app.frida.archOf(file)
            confirmInstall = false
        }
    }

    val connected = adbState is AdbState.Connected
    val current = status

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Frida server",
                subtitle = "Authorized debugging only. ROOTBEER does not download or inject anything.",
                icon = Icons.Rounded.BugReport,
                trailing = {
                    if (loading) CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    ) else IconButton(onClick = { scope.launch { refresh() } }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status")
                    }
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(
                    if (connected) "ADB CONNECTED" else "ADB OFFLINE",
                    if (connected) BeerGreen else MaterialTheme.colorScheme.outline,
                )
                StatusPill(
                    if (current?.installed == true) "INSTALLED" else "ABSENT",
                    if (current?.installed == true) BeerGreen else BeerAmber,
                )
                StatusPill(
                    if (current?.running == true) "RUNNING" else "STOPPED",
                    if (current?.running == true) BeerGreen else MaterialTheme.colorScheme.outline,
                )
                if (current?.running == true) {
                    StatusPill(
                        if (current.privileged) "ROOT + PTRACE" else "LIMITED",
                        if (current.privileged) BeerGreen else BeerAmber,
                    )
                }
            }
            KeyValueRow("Device ABI", current?.deviceAbi ?: "—", mono = true)
            KeyValueRow("Binary", current?.binaryPath.orEmpty().ifBlank { "not installed" }, mono = true)
            KeyValueRow("Version", current?.version.orEmpty().ifBlank { "not reported" })
            KeyValueRow("PID", current?.pid.orEmpty().ifBlank { "—" }, mono = true)
            if (current?.running == true) {
                KeyValueRow(
                    "Running as",
                    "uid ${current.serverUid.ifBlank { "?" }}" +
                        (if (current.backend.isNotBlank()) " · ${current.backend}" else ""),
                    mono = true,
                )
            }
            NoteBanner(current?.detail ?: "Reading the device…", NoteTone.INFO)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        busy = "start"
                        scope.launch {
                            val launch = app.frida.start()
                            refresh()
                            busy = null
                            snackbarHostState.showSnackbar(launch.detail)
                        }
                    },
                    enabled = connected && current?.installed == true &&
                        (current?.running != true || current?.privileged != true) &&
                        busy == null && authorized,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (current?.running == true) "Restart as root" else "Start"
                    )
                }
                OutlinedButton(
                    onClick = {
                        busy = "stop"
                        scope.launch {
                            val result = app.frida.stop()
                            refresh()
                            busy = null
                            snackbarHostState.showSnackbar(
                                if (result.output.contains("stopped")) "frida-server stopped"
                                else "frida-server is still running: ${result.output.trim().take(100)}"
                            )
                        }
                    },
                    enabled = connected && current?.running == true && busy == null,
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop")
                }
                OutlinedButton(
                    onClick = {
                        busy = "uninstall"
                        scope.launch {
                            val gone = app.frida.uninstall()
                            refresh()
                            busy = null
                            snackbarHostState.showSnackbar(
                                if (gone) "frida-server removed" else "Removal incomplete"
                            )
                        }
                    },
                    enabled = connected && current?.installed == true && busy == null,
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Uninstall")
                }
                if (busy != null) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
            if (onOpenDoctor != null) {
                OutlinedButton(onClick = onOpenDoctor) {
                    Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Frida Server Doctor")
                }
            }
        }

        BeerCard {
            CardHeader(
                title = "Install a server build",
                subtitle = "Use a release from frida/frida on GitHub that matches this device ABI.",
                icon = Icons.Rounded.Upload,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = authorized, onCheckedChange = { authorized = it })
                Spacer(Modifier.width(10.dp))
                Text(
                    "I own or am authorized to test this device, and I obtained this binary " +
                        "from Frida's official releases.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(
                onClick = {
                    picker.launch(arrayOf("application/octet-stream", "*/*"))
                },
                enabled = authorized,
            ) {
                Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Choose a frida-server binary")
            }
            picked?.let { file ->
                KeyValueRow("File", pickedName, mono = true)
                KeyValueRow("Size", DeviceInfo.formatBytes(file.length()))
                KeyValueRow("ELF architecture", pickedArch.label, mono = true)
                KeyValueRow("SHA-256", pickedDigest, mono = true)
                OutlinedTextField(
                    value = expected,
                    onValueChange = { expected = it },
                    label = { Text("Expected SHA-256 (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                NoteBanner(
                    "Compare this digest with the SHA-256 published for the release you " +
                        "downloaded. If you paste it above, ROOTBEER refuses to install a " +
                        "mismatch. The copy is written to /data/local/tmp and its digest is " +
                        "checked again on the device.",
                    NoteTone.INFO,
                )
                OutlinedButton(
                    onClick = { confirmInstall = true },
                    enabled = authorized && busy == null && connected,
                ) {
                    if (busy == "install") {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (busy == "install") "Installing…" else "Install to device")
                }
                if (!connected) {
                    NoteBanner("Connect wireless ADB in Settings first.", NoteTone.WARN)
                }
            }
        }

        BeerCard {
            CardHeader(
                title = "Service log",
                subtitle = "Last lines written by frida-server on the device.",
                trailing = {
                    if (connected && !current?.logTail.isNullOrBlank()) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    app.frida.clearLog()
                                    refresh()
                                    snackbarHostState.showSnackbar("Frida log cleared")
                                }
                            },
                        ) {
                            Text("Clear")
                        }
                    }
                },
            )
            val rawLog = current?.logTail.orEmpty()
            val hasCloakLines = rawLog.contains("[log] access blocked:")
            if (hasCloakLines) {
                NoteBanner(
                    "“[log] access blocked:” lines come from a patched frida-server hiding " +
                        "su/Magisk/Frida paths from target apps — this is normal root-hiding " +
                        "output, not a Rootbeer error.",
                    NoteTone.INFO,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = hideCloakLogs, onCheckedChange = { hideCloakLogs = it })
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Hide “[log] access blocked:” lines",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            val displayLog = if (hideCloakLogs && hasCloakLines) {
                rawLog.lineSequence()
                    .filterNot { it.trimStart().startsWith("[log] access blocked:") }
                    .joinToString("\n")
                    .trim()
            } else {
                rawLog
            }
            if (rawLog.isBlank()) {
                EmptyState(
                    Icons.Rounded.BugReport,
                    "No log yet",
                    "The server writes to /data/local/tmp/frida-server.log when started.",
                )
            } else if (displayLog.isBlank()) {
                Text(
                    text = "Only root-hiding “[log] access blocked:” lines were logged. Toggle off the filter above to view them.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = displayLog,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        BeerCard {
            CardHeader("Scope and limits", null)
            CapabilityNote("Start and stop a Frida server you supplied", true)
            CapabilityNote("Verify architecture and SHA-256 before and after the copy", true)
            CapabilityNote("Remove the binary and its log", true)
            CapabilityNote("Inject into a target process for you", false)
            CapabilityNote("Bypass anti-tamper or hide Frida from an app", false)
            NoteBanner(
                "Use Frida only on applications and devices you own or are authorized to " +
                    "test. ROOTBEER provides no injection, stealth or protection-bypass " +
                    "features, and it never downloads a binary on your behalf.",
                NoteTone.WARN,
            )
        }

        Spacer(Modifier.size(16.dp))
    }

    if (confirmInstall) {
        val file = picked
        AlertDialog(
            onDismissRequest = { confirmInstall = false },
            title = { Text("Install frida-server?") },
            text = {
                Text(
                    "This copies ${file?.name ?: "the binary"} (${pickedArch.label}) to " +
                        "/data/local/tmp/frida-server and makes it executable. It does not " +
                        "start it. No injection happens."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmInstall = false
                    if (file == null) return@TextButton
                    busy = "install"
                    scope.launch {
                        val result = app.frida.install(file, expected.ifBlank { null }) { }
                        refresh()
                        busy = null
                        snackbarHostState.showSnackbar(
                            result.fold(
                                onSuccess = { "Installed $it" },
                                onFailure = { it.message ?: "Install failed" },
                            )
                        )
                    }
                }) { Text("Install") }
            },
            dismissButton = {
                TextButton(onClick = { confirmInstall = false }) { Text("Cancel") }
            },
        )
    }
}
