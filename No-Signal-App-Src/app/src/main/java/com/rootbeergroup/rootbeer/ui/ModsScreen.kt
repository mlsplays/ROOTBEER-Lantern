package com.rootbeergroup.rootbeer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.rootbeergroup.rootbeer.RootbeerApp
import com.rootbeergroup.rootbeer.core.DeviceInfo
import com.rootbeergroup.rootbeer.mods.AppCategory
import com.rootbeergroup.rootbeer.mods.ApkInstaller
import com.rootbeergroup.rootbeer.mods.ArchiveInfo
import com.rootbeergroup.rootbeer.mods.ModBackup
import com.rootbeergroup.rootbeer.mods.PackageEntry
import com.rootbeergroup.rootbeer.mods.Severity
import com.rootbeergroup.rootbeer.mods.TrustClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class ModTab(val label: String) {
    INSTALLED("Installed"),
    BACKUPS("Backups"),
    HISTORY("History"),
}

@Composable
fun ModsScreen(
    app: RootbeerApp,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(ModTab.INSTALLED) }
    var packages by remember { mutableStateOf<List<PackageEntry>>(emptyList()) }
    var backups by remember { mutableStateOf<List<ModBackup>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var search by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<AppCategory?>(null) }
    var detail by remember { mutableStateOf<PackageEntry?>(null) }
    var pending by remember { mutableStateOf<ArchiveInfo?>(null) }
    var pendingFile by remember { mutableStateOf<File?>(null) }
    var refreshToken by remember { mutableStateOf(0) }
    val activity by app.activity.state.collectAsState()

    LaunchedEffect(refreshToken) {
        loading = true
        packages = app.mods.installed(includeSystem = false)
        backups = app.mods.backups()
        loading = false
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.cacheDir, "mods").apply { mkdirs() }
                    val target = File(dir, "picked-${System.currentTimeMillis()}.apk")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    target
                }.getOrNull()
            }
            if (file == null) {
                snackbarHostState.showSnackbar("Could not read that file.")
                return@launch
            }
            val info = app.mods.inspect(file)
            pendingFile = file
            pending = info
        }
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Mod manager",
                subtitle = "Installed packages, local backups and package inspection.",
                icon = Icons.Rounded.Extension,
                trailing = {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { refreshToken++ }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh packages",
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModTab.entries.forEach { entry ->
                    FilterChip(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        label = { Text(entry.label) },
                    )
                }
            }
            OutlinedButton(
                onClick = {
                    picker.launch(
                        arrayOf(
                            "application/vnd.android.package-archive",
                            "application/octet-stream",
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Install a package…")
            }
            Text(
                text = "Android's installer always shows its own confirmation. ROOTBEER never " +
                    "installs anything silently and never runs a package automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when (tab) {
            ModTab.INSTALLED -> {
                BeerCard {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = { Text("Search by name or package") },
                        singleLine = true,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val present = packages.map { it.category }.distinct().sortedBy { it.ordinal }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = category == null,
                            onClick = { category = null },
                            label = { Text("All") },
                        )
                        present.forEach { item ->
                            FilterChip(
                                selected = category == item,
                                onClick = { category = if (category == item) null else item },
                                label = { Text(item.label) },
                            )
                        }
                    }
                }

                val filtered = packages.filter { entry ->
                    (category == null || entry.category == category) &&
                        (search.isBlank() ||
                            entry.label.contains(search, ignoreCase = true) ||
                            entry.packageName.contains(search, ignoreCase = true))
                }
                if (filtered.isEmpty() && !loading) {
                    BeerCard {
                        EmptyState(
                            icon = Icons.Rounded.Extension,
                            title = "No packages match",
                            body = if (packages.isEmpty()) {
                                "No user-installed packages were returned by the package manager."
                            } else {
                                "Try a different search or category."
                            },
                        )
                    }
                } else {
                    if (filtered.size > 60) {
                        Text(
                            "Showing 60 of ${filtered.size}. Refine the search to see more.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    filtered.take(60).forEach { entry ->
                        BeerCard(onClick = { detail = entry }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PackageBadge(entry.label)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        entry.label,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                    Text(
                                        entry.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(entry.versionLabel, style = MaterialTheme.typography.labelMedium)
                                    Text(
                                        DeviceInfo.formatBytes(entry.apkBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            ModTab.BACKUPS -> {
                if (backups.isEmpty()) {
                    BeerCard {
                        EmptyState(
                            icon = Icons.Rounded.Archive,
                            title = "No backups",
                            body = "Open an installed package and tap Backup to keep its APK " +
                                "and split files on this device.",
                        )
                    }
                } else {
                    backups.forEach { backup ->
                        BeerCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PackageBadge(backup.label)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(backup.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        text = "${backup.packageName} · v${backup.versionName} " +
                                            "(${backup.versionCode}) · ${backup.apks.size} APK(s)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${formatEpoch(backup.createdAt)} · " +
                                            DeviceInfo.formatBytes(backup.bytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val ok = restoreBackup(context, backup)
                                            snackbarHostState.showSnackbar(
                                                if (ok) "Opened the installer for ${backup.label}"
                                                else "No installer could start for ${backup.label}"
                                            )
                                        }
                                    },
                                ) { Text("Restore") }
                                TextButton(
                                    onClick = {
                                        if (app.mods.deleteBackup(backup)) {
                                            backups = app.mods.backups()
                                            scope.launch {
                                                snackbarHostState.showSnackbar("Backup deleted")
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Delete")
                                }
                            }
                        }
                    }
                }
            }

            ModTab.HISTORY -> {
                BeerCard {
                    CardHeader(
                        title = "Installation history",
                        subtitle = "Actions ROOTBEER performed or handed to the installer.",
                        icon = Icons.Rounded.History,
                    )
                    val events = activity.filter { it.category == "MODS" }
                    if (events.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.History,
                            title = "No mod activity yet",
                            body = "Backups and installs are recorded here.",
                        )
                    } else {
                        events.forEach { event ->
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
                                            event.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Text(
                                    formatEpoch(event.at),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.size(16.dp))
    }

    val entry = detail
    if (entry != null) {
        PackageDetailDialog(
            entry = entry,
            onDismiss = { detail = null },
            onBackup = {
                detail = null
                scope.launch {
                    val backup = app.mods.backup(entry)
                    snackbarHostState.showSnackbar(
                        if (backup != null) {
                            "Backed up ${entry.label} (${backup.apks.size} APK(s))"
                        } else {
                            "Could not read the APK files for ${entry.label}"
                        }
                    )
                    backups = app.mods.backups()
                }
            },
            onUninstall = {
                detail = null
                val opened = runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_DELETE, Uri.parse("package:${entry.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.isSuccess
                if (opened) {
                    app.activity.record(
                        "MODS",
                        "Opened uninstaller for ${entry.label}",
                        entry.packageName,
                    )
                }
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (opened) "Opened the uninstaller for ${entry.label}"
                        else "No uninstaller could start for ${entry.label}"
                    )
                }
            },
            onOpen = {
                detail = null
                val intent = context.packageManager
                    .getLaunchIntentForPackage(entry.packageName)
                if (intent != null) {
                    runCatching {
                        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } else {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            "${entry.label} has no launchable activity"
                        )
                    }
                }
            },
        )
    }

    val archive = pending
    if (archive != null) {
        ArchiveDialog(
            info = archive,
            onDismiss = {
                pending = null
                pendingFile = null
            },
            onInstall = {
                val file = pendingFile
                pending = null
                pendingFile = null
                if (file != null) {
                    val opened = installApk(context, file)
                    if (opened) {
                        app.activity.record(
                            "MODS",
                            "Opened installer for ${archive.label}",
                            "${archive.packageName} v${archive.versionName} · " +
                                archive.classification.label,
                        )
                    }
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (opened) "Opened the system installer for ${archive.label}"
                            else "No installer app can open this APK"
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun PackageBadge(label: String) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .padding(0.dp),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.size(40.dp)) {
            drawCircle(color = BeerGreen.copy(alpha = 0.16f))
        }
        Text(
            text = label.take(1).uppercase(),
            style = MaterialTheme.typography.titleMedium,
            color = BeerGreen,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun PackageDetailDialog(
    entry: PackageEntry,
    onDismiss: () -> Unit,
    onBackup: () -> Unit,
    onUninstall: () -> Unit,
    onOpen: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KeyValueRow("Package", entry.packageName, mono = true)
                KeyValueRow("Version", "${entry.versionLabel} (${entry.versionCode})")
                KeyValueRow("Min / target SDK", "${entry.minSdk} / ${entry.targetSdk}")
                KeyValueRow("Category", entry.category.label)
                KeyValueRow("APK size", DeviceInfo.formatBytes(entry.apkBytes))
                KeyValueRow("Split APKs", entry.splitApks.size.toString())
                KeyValueRow("Installer", entry.installer ?: "unknown")
                KeyValueRow("Signer", entry.signer.ifBlank { "unknown" }, mono = true)
                KeyValueRow("ABIs", entry.abis.joinToString(", ").ifBlank { "—" }, mono = true)
                KeyValueRow("Installed", formatEpoch(entry.installTime))
                KeyValueRow("Updated", formatEpoch(entry.updateTime))
                KeyValueRow("APK path", entry.apkPath, mono = true)
            }
        },
        confirmButton = { TextButton(onClick = onOpen) { Text("Open") } },
        dismissButton = {
            Row {
                TextButton(onClick = onBackup) { Text("Backup") }
                TextButton(onClick = onUninstall) { Text("Uninstall") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
private fun ArchiveDialog(
    info: ArchiveInfo,
    onDismiss: () -> Unit,
    onInstall: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(info.label.ifBlank { "Package" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (info.parseError != null) {
                    NoteBanner(info.parseError, NoteTone.ERROR)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusPill(
                            text = info.classification.label.uppercase(),
                            color = when (info.classification) {
                                TrustClass.VERIFIED -> BeerGreen
                                TrustClass.COMMUNITY -> BeerBlue
                                TrustClass.EXPERIMENTAL -> BeerAmber
                            },
                        )
                        if (info.isUpdate) {
                            StatusPill(text = "UPDATE", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Text(
                        text = info.classificationReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThinDivider()
                    KeyValueRow("Package", info.packageName, mono = true)
                    KeyValueRow("Version", "${info.versionName} (${info.versionCode})")
                    KeyValueRow(
                        "Developer",
                        info.developer.ifBlank { "not declared in the APK" },
                    )
                    if (info.installedVersionCode != null) {
                        KeyValueRow("Installed", info.installedVersionCode.toString())
                    }
                    KeyValueRow("Min / target SDK", "${info.minSdk} / ${info.targetSdk}")
                    KeyValueRow("ABIs", info.abis.joinToString(", ").ifBlank { "none" }, mono = true)
                    KeyValueRow("Size", DeviceInfo.formatBytes(info.bytes))
                    KeyValueRow("Signer", info.signer.ifBlank { "unreadable" }, mono = true)
                    ThinDivider()
                    info.compatibility.forEach { item ->
                        Row(verticalAlignment = Alignment.Top) {
                            StatusDot(
                                color = when (item.severity) {
                                    Severity.OK -> BeerGreen
                                    Severity.WARN -> BeerAmber
                                    Severity.BLOCKER -> BeerRed
                                },
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    item.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    item.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onInstall,
                enabled = info.parseError == null && !info.hasBlockingIssue,
            ) { Text("Install") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal suspend fun restoreBackup(context: Context, backup: ModBackup): Boolean =
    if (backup.apks.size > 1) ApkInstaller.installSplits(context, backup.apks)
    else installApk(context, backup.apks.first())

internal fun installApk(context: Context, file: File): Boolean = runCatching {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    context.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    )
    true
}.getOrDefault(false)
