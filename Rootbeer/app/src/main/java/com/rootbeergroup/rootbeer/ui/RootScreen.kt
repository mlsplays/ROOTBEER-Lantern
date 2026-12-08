package com.rootbeergroup.rootbeer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.data.AppSettings
import com.rootbeergroup.rootbeer.data.RootMethod
import com.rootbeergroup.rootbeer.root.DeviceCheck
import com.rootbeergroup.rootbeer.root.DeviceGate
import com.rootbeergroup.rootbeer.root.QuestModel
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.update.Updater
import kotlinx.coroutines.launch

@Composable
fun RootScreen(
    app: RootbeerApp,
    settings: AppSettings,
    adbState: AdbState,
    rootState: RootSession.UiState,
    snackbarHostState: SnackbarHostState,
    updateState: Updater.State,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenApps: () -> Unit,
    onConnectAdb: () -> Unit,
    onPairAdb: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    val connected = adbState is AdbState.Connected
    val rooting = rootState.phase == RootSession.Phase.ROOTING

    var showKernelWarning by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(!settings.simpleMode) }
    val check = DeviceGate.check(settings.questModel)

    fun startRoot(allowUnverifiedKernel: Boolean = false) {
        if (!check.ok) return
        if (!check.kernelVerified && !allowUnverifiedKernel) {
            showKernelWarning = true
        } else {
            app.rootSession.start(allowUnverifiedKernel = allowUnverifiedKernel)
        }
    }

    DisposableEffect(rootState.phase, settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn && rooting
        onDispose { view.keepScreenOn = false }
    }

    fun copyLogs() {
        val text = rootState.logs.joinToString("\n") { "${it.time} [${it.tag}] ${it.message}" }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Rootbeer log", text))
        scope.launch { snackbarHostState.showSnackbar("Log copied") }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RootCard(
            adbState = adbState,
            rootState = rootState,
            check = check,
            selectedModel = settings.questModel,
            onSelectModel = { model ->
                app.settings.update { it.copy(questModel = model) }
            },
            selectedMethod = settings.rootMethod,
            onSelectMethod = { method ->
                app.settings.update { it.copy(rootMethod = method) }
            },
            connected = connected,
            rooting = rooting,
            onRoot = { startRoot() },
            onRetry = {
                app.rootSession.reset()
                startRoot()
            },
            onStopWaiting = { scope.launch { app.rootSession.stopWaiting() } },
            onConnect = onConnectAdb,
            onPair = onPairAdb,
            onOpenMagisk = { openMagiskApp(context) },
        )

        if (updateState.shouldShowOnRoot()) {
            SectionCard(
                title = "App update",
                subtitle = "Downloaded from github.com/mlsplays/ROOTBEER-Lantern.",
            ) {
                UpdateStatus(
                    state = updateState,
                    currentVersion = app.updater.currentVersion(),
                    onCheck = onCheckUpdate,
                    onDownload = onDownloadUpdate,
                    onInstall = onInstallUpdate,
                    onOpenReleases = { app.updater.openReleases() },
                )
            }
        }

        AdbCard(
            settings = settings,
            adbState = adbState,
            connected = connected,
            onPair = onPairAdb,
            onConnect = onConnectAdb,
            onDisconnect = { scope.launch { app.adb.disconnect() } },
            onOpenSettings = { openWirelessSettings(context) },
        )

        SectionCard(
            title = "Root apps",
            subtitle = "See every installed app and grant or revoke su access. Search by name or package.",
        ) {
            Button(
                onClick = onOpenApps,
                shape = CircleShape,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Apps,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Manage root apps", style = MaterialTheme.typography.labelLarge)
            }
        }

        val logVisible = !settings.simpleMode || showDetails
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = if (settings.simpleMode) "Technical log" else "Log output",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (settings.simpleMode) {
                    Text(
                        text = "Hidden to keep the screen simple. Open it only if root fails.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row {
                if (settings.simpleMode && rootState.logs.isNotEmpty()) {
                    TextButton(onClick = { showDetails = logVisible.not() }) {
                        Text(
                            text = if (logVisible) "Hide" else "Details",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                if (logVisible) {
                    TextButton(onClick = { copyLogs() }, enabled = rootState.logs.isNotEmpty()) {
                        Text("Copy", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        if (logVisible) {
            LogTerminal(
                lines = rootState.logs,
                modifier = Modifier.height(if (settings.simpleMode) 150.dp else 200.dp),
                onCopy = { copyLogs() },
            )
        }

        if (rootState.error != null && !rooting) {
            Text(
                text = rootState.error,
                style = MaterialTheme.typography.bodySmall,
                color = ErrRed,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Contributors:",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "No signal",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Eclipse",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Jammantech",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            text = "Rootbeer Group · runtime-only root · no system partition is written",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 18.dp),
        )
    }

    if (showKernelWarning) {
        AlertDialog(
            onDismissRequest = { showKernelWarning = false },
            title = { Text("Unverified kernel") },
            text = {
                Text(
                    "This headset runs kernel " +
                        "${check.kernel.ifBlank { "unknown" }}, which Rootbeer has not " +
                        "calibrated. The exploit can fail or reboot the headset. " +
                        "Continue anyway?",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showKernelWarning = false
                        app.rootSession.start(allowUnverifiedKernel = true)
                    },
                ) {
                    Text("Continue anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { showKernelWarning = false }) { Text("Cancel") }
            },
        )
    }
}

private fun deviceLabel(): String {
    val device = Build.DEVICE.trim()
    val product = Build.PRODUCT.trim()
    val model = Build.MODEL.trim()
    return when {
        product.length > device.length && product.startsWith(device, ignoreCase = true) -> product
        model.isNotBlank() && !model.equals(device, ignoreCase = true) -> "$model ($device)"
        device.isNotBlank() -> device
        else -> "unknown"
    }
}

@Composable
private fun RootCard(
    adbState: AdbState,
    rootState: RootSession.UiState,
    check: DeviceCheck,
    selectedModel: QuestModel,
    onSelectModel: (QuestModel) -> Unit,
    selectedMethod: RootMethod,
    onSelectMethod: (RootMethod) -> Unit,
    connected: Boolean,
    rooting: Boolean,
    onRoot: () -> Unit,
    onRetry: () -> Unit,
    onStopWaiting: () -> Unit,
    onConnect: () -> Unit,
    onPair: () -> Unit,
    onOpenMagisk: () -> Unit,
) {
    val phase = rootState.phase
    val done = phase == RootSession.Phase.DONE && rootState.rooted
    val failed = phase == RootSession.Phase.FAILED

    val warnCircle = Color(0xFFFFF0D9)
    val warnTriangle = Color(0xFFEF6C00)
    val successGreen = Color(0xFF1E8E3E)
    val successContainer = Color(0xFFD7F5DF)

    val circleColor by animateColorAsState(
        targetValue = when {
            done -> successContainer
            failed -> Color(0xFFFFE2E2)
            rooting -> MaterialTheme.colorScheme.primaryContainer
            else -> warnCircle
        },
        label = "rootCircle",
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .background(circleColor),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    done -> Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Rooted",
                        modifier = Modifier.size(42.dp),
                        tint = successGreen,
                    )
                    failed -> Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = "Root failed",
                        modifier = Modifier.size(42.dp),
                        tint = ErrRed,
                    )
                    rooting -> CircularProgressIndicator(
                        modifier = Modifier.size(38.dp),
                        strokeWidth = 4.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    else -> WarningTriangle(
                        triangleColor = warnTriangle,
                        cutoutColor = warnCircle,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }

            Text(
                text = deviceLabel(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Text(
                text = when {
                    done -> "Rooted"
                    failed -> "Root failed"
                    rooting -> "Rooting…"
                    else -> "Not rooted"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )

            if (rootState.detail.isNotBlank() && done) {
                Text(
                    text = rootState.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = OkGreen,
                    textAlign = TextAlign.Center,
                )
            } else if (rootState.progress.isNotBlank()) {
                Text(
                    text = rootState.progress,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            // Root method tabs.  Lantern is the shipping engine; the row is
            // kept as tabs so a second method can be added without moving the
            // Root button.
            if (!done) {
                Text(
                    text = "Root method",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RootMethod.entries.forEach { method ->
                        FilterChip(
                            selected = selectedMethod == method,
                            onClick = { onSelectMethod(method) },
                            enabled = !rooting,
                            label = { Text(method.label) },
                        )
                    }
                }
                Text(
                    text = selectedMethod.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = "Headset",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuestModel.values().forEach { model ->
                        FilterChip(
                            selected = selectedModel == model,
                            onClick = { onSelectModel(model) },
                            enabled = !rooting,
                            label = { Text(model.label) },
                        )
                    }
                }
                Text(
                    text = "${check.device.ifBlank { "unknown" }} · build ${check.buildLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(2.dp))

            when {
                done -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = onOpenMagisk,
                            modifier = Modifier
                                .widthIn(min = 142.dp)
                                .height(42.dp),
                            contentPadding = PaddingValues(horizontal = 22.dp),
                            shape = CircleShape,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Open Magisk", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = onRoot,
                            enabled = check.ok,
                            modifier = Modifier.height(42.dp),
                            shape = CircleShape,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Run again",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
                failed -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRetry,
                            enabled = connected && check.ok,
                            modifier = Modifier
                                .widthIn(min = 132.dp)
                                .height(42.dp),
                            contentPadding = PaddingValues(horizontal = 24.dp),
                            shape = CircleShape,
                        ) {
                            Text("Retry", style = MaterialTheme.typography.labelLarge)
                        }
                        if (!connected) {
                            OutlinedButton(onClick = onPair, shape = CircleShape) {
                                Text("Pair ADB")
                            }
                        }
                    }
                }
                else -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Button(
                            onClick = onRoot,
                            enabled = connected && !rooting && check.ok,
                            modifier = Modifier
                                .widthIn(min = 156.dp)
                                .height(42.dp),
                            contentPadding = PaddingValues(horizontal = 28.dp),
                            shape = CircleShape,
                        ) {
                            if (rooting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Rooting…", style = MaterialTheme.typography.labelLarge)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PowerSettingsNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text("Root", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        if (rooting) {
                            // Always give the user a way out of a slow ADB wait.
                            // This only stops monitoring; a parked exploit runs on.
                            TextButton(onClick = onStopWaiting) {
                                Text(
                                    text = "Stop waiting",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }

            if (check.problem != null && !rooting) {
                Text(
                    text = check.problem,
                    style = MaterialTheme.typography.bodySmall,
                    color = ErrRed,
                    textAlign = TextAlign.Center,
                )
            } else if (!check.kernelVerified && !rooting) {
                Text(
                    text = "Kernel ${check.kernel.ifBlank { "unreadable" }} is not " +
                        "calibrated. You will be asked to confirm before rooting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                    textAlign = TextAlign.Center,
                )
            }

            if (!connected && !rooting) {
                Text(
                    text = "Pair Wireless Debugging to enable root",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                TextButton(onClick = onPair) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Pair wireless ADB")
                }
            } else if (adbState is AdbState.Connecting) {
                Text(
                    text = "Looking for adbd — approve any prompt in the headset…",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                    textAlign = TextAlign.Center,
                )
            } else if (adbState is AdbState.Unauthorized) {
                Text(
                    text = "Waiting for authorization — accept the prompt, then reconnect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                    textAlign = TextAlign.Center,
                )
            } else if (adbState is AdbState.NeedsPairing) {
                Text(
                    text = "This app must be paired with Wireless debugging.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun AdbCard(
    settings: AppSettings,
    adbState: AdbState,
    connected: Boolean,
    onPair: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val (dot, status) = when (adbState) {
        AdbState.Disconnected -> Color(0xFF8B91A0) to "Not paired"
        AdbState.Connecting -> WarnAmber to "Connecting…"
        AdbState.Unauthorized -> WarnAmber to "Pairing / authorization required"
        AdbState.NeedsPairing -> WarnAmber to "Pairing required"
        is AdbState.Connected -> OkGreen to "Connected"
        is AdbState.Error -> ErrRed to "Not paired"
    }

    SectionCard(
        title = "Wireless ADB",
        subtitle = "Pair with the headset's Wireless Debugging, then the exploit runs as the shell user (uid 2000).",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(color = dot)
            Column(modifier = Modifier.weight(1f)) {
                Text(text = status, style = MaterialTheme.typography.bodyMedium)
                if (adbState is AdbState.Connected) {
                    Text(
                        text = "shell uid ${adbState.shellUid} · ${adbState.via}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (adbState is AdbState.Error) {
                    Text(
                        text = adbState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrRed,
                    )
                } else if (adbState is AdbState.NeedsPairing) {
                    Text(
                        text = "Use the 6-digit code from the headset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (adbState is AdbState.Connecting) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (connected) {
                OutlinedButton(onClick = onDisconnect, shape = CircleShape) {
                    Text("Disconnect")
                }
                OutlinedButton(onClick = onConnect, shape = CircleShape) {
                    Text("Reconnect")
                }
            } else {
                Button(
                    onClick = onPair,
                    enabled = adbState !is AdbState.Connecting,
                    shape = CircleShape,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Pair")
                }
                OutlinedButton(
                    onClick = onConnect,
                    enabled = adbState !is AdbState.Connecting,
                    shape = CircleShape,
                ) {
                    Text("Connect")
                }
            }
            TextButton(onClick = onOpenSettings) {
                Text("Wireless settings", fontFamily = FontFamily.Default)
            }
        }

        Text(
            text = "Headset: Settings → Developer → Wireless debugging → Pair device with pairing code. " +
                "Rootbeer finds the pairing port automatically. If mDNS is unavailable, set the host/port in Settings " +
                "and use `adb tcpip 5555` as a fallback (host ${settings.adbHost}, port ${settings.adbPort}).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}


