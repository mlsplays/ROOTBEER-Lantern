package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.frida.FridaRelease
import com.rootbeergroup.rootbeer.frida.FridaStatus
import kotlinx.coroutines.launch

/**
 * Frida server card, shared by the Tools tab.
 *
 * The binary always comes from Frida's own latest GitHub release, is
 * decompressed on the device, and is installed at the standard
 * `/data/local/tmp/frida-server` path. Start / stop control the real process;
 * uninstall stops it before deleting the binary, and reinstall downloads the
 * current release again.
 */
@Composable
fun FridaServerCard(
    app: RootbeerApp,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<FridaStatus?>(null) }
    var latest by remember { mutableStateOf<FridaRelease?>(null) }
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        status = app.frida.status()
        if (latest == null) latest = app.frida.latestRelease().getOrNull()
    }

    LaunchedEffect(Unit) { refresh() }

    fun perform(action: suspend () -> String?) {
        if (busy) return
        busy = true
        error = null
        stage = ""
        scope.launch {
            try {
                error = action()
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            } finally {
                runCatching { refresh() }
                busy = false
            }
        }
    }

    fun install() = perform {
        stage = "Contacting GitHub"
        val result = app.frida.installLatest { stage = it }
        stage = ""
        result.fold(
            onSuccess = { detail ->
                scope.launch { snackbarHostState.showSnackbar("Installed frida-server: $detail") }
                null
            },
            onFailure = { failure ->
                failure.message ?: "Frida install failed."
            },
        )
    }

    val current = status
    val installed = current?.installed == true
    val running = current?.running == true

    BeerCard {
        CardHeader(
            title = "Frida server",
            subtitle = "Official frida-server from the latest Frida release, installed to " +
                "/data/local/tmp.",
            icon = Icons.Rounded.BugReport,
            trailing = {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = { perform { runCatching { refresh() }; null } }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh Frida status",
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            },
        )

        when {
            current == null -> Text(
                text = "Reading Frida status…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            !installed -> Text(
                text = "No frida-server is installed. Rootbeer will download Frida " +
                    (latest?.version?.let { "v$it" } ?: "from its latest release") +
                    " for ${current.deviceAbi}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
                StatusPill(
                    text = if (running) "RUNNING" else "STOPPED",
                    color = if (running) {
                        if (current.privileged) BeerGreen else BeerAmber
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                KeyValueRow("Version", current.version.ifBlank { "—" }, mono = true)
                KeyValueRow("Binary", current.binaryPath.ifBlank { "—" }, mono = true)
                KeyValueRow("Device ABI", current.deviceAbi.ifBlank { "—" }, mono = true)
                if (running) {
                    KeyValueRow("PID", current.pid, mono = true)
                    KeyValueRow(
                        "User / caps",
                        "uid ${current.serverUid.ifBlank { "?" }} · " +
                            current.caps.ifBlank { "no CapEff" },
                        mono = true,
                    )
                    KeyValueRow("Backend", current.backend.ifBlank { "—" })
                }
                Text(
                    text = current.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (busy && stage.isNotBlank()) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = stage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!installed) {
                Button(
                    onClick = { install() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (busy) "Installing…" else latest?.let { "Install Frida ${it.version}" }
                            ?: "Install latest Frida"
                    )
                }
            } else if (running) {
                Button(
                    onClick = {
                        perform {
                            val result = app.frida.stop()
                            if (result.output.contains("stopped")) {
                                stage = ""
                                scope.launch { snackbarHostState.showSnackbar("Frida server stopped") }
                                null
                            } else {
                                "frida-server is still running: " +
                                    result.output.trim().take(160)
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stop")
                }
            } else {
                Button(
                    onClick = {
                        perform {
                            val launch = app.frida.start()
                            if (launch.ok) {
                                stage = ""
                                scope.launch {
                                    snackbarHostState.showSnackbar(launch.detail)
                                }
                                null
                            } else {
                                launch.detail
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Start")
                }
            }

            if (installed) {
                OutlinedButton(
                    onClick = { install() },
                    enabled = !busy,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Reinstall")
                }
                TextButton(
                    onClick = {
                        perform {
                            if (app.frida.uninstall()) {
                                stage = ""
                                scope.launch {
                                    snackbarHostState.showSnackbar("frida-server removed")
                                }
                                null
                            } else {
                                "frida-server could not be removed; it may still be running."
                            }
                        }
                    },
                    enabled = !busy,
                ) { Text("Uninstall") }
            }
        }

        error?.let {
            NoteBanner(it, NoteTone.ERROR)
        }

        val log = current?.logTail.orEmpty()
        if (log.isNotBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 160.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            ) {
                Text(
                    text = log,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Text(
            text = "frida-server must run as uid 0 with CAP_SYS_PTRACE to attach to " +
                "other apps. Start uses the Rootbeer daemon first, then Magisk su.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FridaButtonLabel(text: String) {
    Text(text, fontWeight = FontWeight.Medium)
}
