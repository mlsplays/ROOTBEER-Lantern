package com.rootbeergroup.rootbeer.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import com.rootbeergroup.rootbeer.core.ActivityEvent
import com.rootbeergroup.rootbeer.core.DeviceInfo
import com.rootbeergroup.rootbeer.core.DeviceSnapshot
import com.rootbeergroup.rootbeer.mods.ArchiveInfo
import com.rootbeergroup.rootbeer.mods.Severity
import com.rootbeergroup.rootbeer.mods.TrustClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder

private enum class DevTab(val label: String) { DOCS("Docs"), VALIDATOR("Validator"), COMMUNITY("Community"), CHANGELOG("Changelog") }

@Composable
fun DeveloperScreen(
    app: RootbeerApp,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(DevTab.DOCS) }
    var archive by remember { mutableStateOf<ArchiveInfo?>(null) }
    var reportTitle by remember { mutableStateOf("") }
    var reportBody by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<DeviceSnapshot?>(null) }
    val reports by app.activity.state.collectAsState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.cacheDir, "mods").apply { mkdirs() }
                    val target = File(dir, "validate-${System.currentTimeMillis()}.apk")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    target
                }.getOrNull()
            }
            archive = if (file != null) app.mods.inspect(file) else null
            importing = false
        }
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Developer Hub",
                subtitle = "How ROOTBEER works, what it validates, and where to report issues.",
                icon = Icons.Rounded.DeveloperMode,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DevTab.entries.forEach { entry ->
                    FilterChip(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        label = { Text(entry.label) },
                    )
                }
            }
        }

        when (tab) {
            DevTab.DOCS -> DocsTab()
            DevTab.VALIDATOR -> ValidatorTab(
                app = app,
                archive = archive,
                importing = importing,
                onPick = {
                    picker.launch(
                        arrayOf(
                            "application/vnd.android.package-archive",
                            "application/octet-stream",
                            "*/*",
                        )
                    )
                },
            )
            DevTab.COMMUNITY -> CommunityTab(
                title = reportTitle,
                body = reportBody,
                onTitle = { reportTitle = it },
                onBody = { reportBody = it },
                device = snapshot,
                reports = reports.filter { it.category == "COMMUNITY" }.take(6),
                onOpenIssue = { kind, title, bodyText ->
                    val url = issueUrl(kind, title, bodyText)
                    val opened = runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.isSuccess
                    if (opened) {
                        app.activity.record(
                            "COMMUNITY",
                            "$kind report opened in GitHub",
                            title,
                        )
                    }
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (opened) "Opened the GitHub issue form"
                            else "No browser is available to open GitHub"
                        )
                    }
                },
            )
            DevTab.CHANGELOG -> ChangelogTab()
        }

        androidx.compose.runtime.LaunchedEffect(Unit) {
            snapshot = DeviceInfo.snapshot(context, adb = app.adb)
        }

        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun DocsTab() {
    BeerCard {
        CardHeader(
            "Architecture",
            "One Compose activity, engines kept out of the UI",
            icon = Icons.AutoMirrored.Rounded.MenuBook,
        )
        DocLine("core", "DeviceSnapshot, RootOps, Shell and ActivityLog. Read-only device facts " +
            "and the durable operation history.")
        DocLine("root", "RootSession drives the ADB pairing and payload session. It reports the " +
            "stage that failed; it never claims success without a uid-0 probe.")
        DocLine("cpu", "CpuManager reads /sys/devices/system/cpu/cpufreq/policy*. Every write is " +
            "validated against the governor list and the hardware range, then read back.")
        DocLine("mods", "ModManager uses PackageManager and the APK zip directory. Backups copy " +
            "the base APK and split APKs into private storage.")
        DocLine("ai", "AiClient speaks the OpenAI chat-completions protocol. The key lives in an " +
            "Android Keystore AES-GCM envelope.")
        DocLine("tools", "Logs, packages, storage, compatibility and diagnostics. Each check is " +
            "a real read of this device.")
    }
    BeerCard {
        CardHeader("Security model", "What the app refuses to do", icon = Icons.Rounded.Code)
        Bullet("No silent installs: every package goes through Android's installer.")
        Bullet("No automatic execution of a submitted package.")
        Bullet("No AI tool access, no AI-initiated commands, no AI device access.")
        Bullet("No CPU writes outside the cpufreq policy directory; thermal limits are untouched.")
        Bullet("No fabricated root state: a failed su probe is reported as unavailable.")
        Bullet("No diagnostic report ever contains the API key.")
    }
    BeerCard {
        CardHeader("Local API and file formats", null, icon = Icons.Rounded.Code)
        DocLine(
            "AI endpoint",
            "POST {baseUrl}/chat/completions with model, messages, temperature and stream. " +
                "Bearer key in the Authorization header. Streaming responses are SSE " +
                "data: lines terminated by [DONE].",
        )
        DocLine(
            "activity.json",
            "Array of {id, at, category, title, detail, ok} in filesDir. Capped at 200 " +
                "events; never contains the AI key.",
        )
        DocLine(
            "ai_conversations.json",
            "Array of {id, title, updatedAt, messages:[{role, content}]} in filesDir. " +
                "Capped at 30 threads.",
        )
        DocLine(
            "Backups",
            "filesDir/backups/<package>/<versionCode>/ containing the base APK, split APKs " +
                "and meta.json.",
        )
        DocLine(
            "Mod metadata",
            "Optional assets/rootbeer/mod.json with a developer string. ROOTBEER shows it " +
                "verbatim and never derives credits from the signer.",
        )
        DocLine(
            "Diagnostic report",
            "externalFilesDir/diagnostics/rootbeer-report-<timestamp>.txt, shared through " +
                "the FileProvider authority <package>.updates.",
        )
    }
    BeerCard {
        CardHeader("Built with", null, icon = Icons.Rounded.Code)
        Bullet("Kotlin 2.2 · Jetpack Compose Material 3 · AGP 9 · minSdk 30 / targetSdk 34")
        Bullet("libadb-android for the wireless ADB client")
        Bullet("BouncyCastle + Conscrypt for ADB pairing TLS")
        Bullet("org.json for local persistence (no network schema changes)")
    }
}

@Composable
private fun DocLine(name: String, body: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Bullet(text: String) {
    Row(modifier = Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text("•", color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ValidatorTab(
    app: RootbeerApp,
    archive: ArchiveInfo?,
    importing: Boolean,
    onPick: () -> Unit,
) {
    BeerCard {
        CardHeader(
            "Package metadata validator",
            "Pick an APK. Android parses it; ROOTBEER reports what it actually contains.",
            icon = Icons.AutoMirrored.Rounded.FactCheck,
        )
        OutlinedButton(onClick = onPick, enabled = !importing) {
            if (importing) {
                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
            } else {
                Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text("Choose an APK")
        }
        if (archive == null && !importing) {
            Text(
                "Nothing selected yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (archive != null) {
        BeerCard {
            if (archive.parseError != null) {
                NoteBanner(archive.parseError, NoteTone.ERROR)
            } else {
                CardHeader(
                    archive.label.ifBlank { "Package" },
                    archive.packageName,
                    icon = Icons.AutoMirrored.Rounded.FactCheck,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        archive.classification.label.uppercase(),
                        when (archive.classification) {
                            TrustClass.VERIFIED -> BeerGreen
                            TrustClass.COMMUNITY -> BeerBlue
                            TrustClass.EXPERIMENTAL -> BeerAmber
                        },
                    )
                    StatusPill(
                        if (archive.isUpdate) "UPDATE" else "NEW",
                        MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    archive.classificationReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KeyValueRow("Version", "${archive.versionName} (${archive.versionCode})")
                KeyValueRow(
                    "Developer",
                    archive.developer.ifBlank { "not declared in the APK" },
                )
                KeyValueRow("Min / target SDK", "${archive.minSdk} / ${archive.targetSdk}")
                KeyValueRow("Native ABIs", archive.abis.joinToString(", ").ifBlank { "none" }, mono = true)
                KeyValueRow("Size", DeviceInfo.formatBytes(archive.bytes))
                KeyValueRow("Signer SHA-256", archive.signer.ifBlank { "unreadable" }, mono = true)
                ThinDivider()
                archive.compatibility.forEach { item ->
                    Row(modifier = Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                        StatusDot(
                            when (item.severity) {
                                Severity.OK -> BeerGreen
                                Severity.WARN -> BeerAmber
                                Severity.BLOCKER -> BeerRed
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(item.label, style = MaterialTheme.typography.labelMedium)
                            Text(
                                item.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                NoteBanner(
                    "ROOTBEER cannot execute or sandbox-test a package here. Behavioural review " +
                        "still needs an isolated test device.",
                    NoteTone.INFO,
                )
            }
        }
    }
}

@Composable
private fun CommunityTab(
    title: String,
    body: String,
    onTitle: (String) -> Unit,
    onBody: (String) -> Unit,
    device: DeviceSnapshot?,
    reports: List<ActivityEvent>,
    onOpenIssue: (String, String, String) -> Unit,
) {
    var guidelinesOpen by remember { mutableStateOf(false) }
    val footer = buildString {
        appendLine()
        appendLine()
        appendLine("---")
        appendLine("ROOTBEER ${device?.let { "on ${it.manufacturer} ${it.model}" } ?: ""}")
        device?.let {
            appendLine("Android ${it.androidRelease} (API ${it.sdkInt}) · build ${it.buildId}")
            appendLine("device=${it.device} · abi=${it.abis.joinToString(",")}")
        }
        appendLine("Report generated from the in-app Community form.")
    }

    BeerCard {
        CardHeader(
            "Report a bug or request a feature",
            "Opens a GitHub issue form with the details below. Nothing is submitted until " +
                "you press Submit on GitHub.",
            icon = Icons.Rounded.BugReport,
        )
        OutlinedTextField(
            value = title,
            onValueChange = onTitle,
            label = { Text("Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = body,
            onValueChange = onBody,
            label = { Text("What happened?") },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 6,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    onOpenIssue(
                        "Bug",
                        title.ifBlank { "Bug report" },
                        body.ifBlank { "Describe the problem." } + footer,
                    )
                },
            ) { Text("Bug report") }
            OutlinedButton(
                onClick = {
                    onOpenIssue(
                        "Feature",
                        title.ifBlank { "Feature request" },
                        body.ifBlank { "Describe the request." } + footer,
                    )
                },
            ) { Text("Feature request") }
        }
    }

    BeerCard {
        CardHeader("Other channels", null, icon = Icons.Rounded.Groups)
        ActionRow(
            "Beta feedback",
            "Same issue tracker, label beta",
            Icons.Rounded.Groups,
            onClick = {
                onOpenIssue(
                    "Beta",
                    title.ifBlank { "Beta feedback" },
                    body.ifBlank { "Describe the beta experience." } + footer,
                )
            },
        )
        ActionRow(
            "Submit a mod",
            "Include the package name, version and how you built it",
            Icons.Rounded.Upload,
            onClick = {
                onOpenIssue(
                    "Mod submission",
                    title.ifBlank { "Mod submission" },
                    (body.ifBlank { "Describe the mod." } +
                        "\n\nPackage:\nVersion:\nBuild steps:\nTested device:" + footer),
                )
            },
        )
        ActionRow(
            "Read the submission guidelines",
            "Versioning, signing and compatibility requirements",
            Icons.AutoMirrored.Rounded.MenuBook,
            onClick = { guidelinesOpen = !guidelinesOpen },
        )
        if (guidelinesOpen) {
            Bullet("One package name per submission; state the version and the exact device " +
                "it was tested on.")
            Bullet("Declare the author in assets/rootbeer/mod.json as {\"developer\": \"…\"} " +
                "so the validator can show it.")
            Bullet("Ship a versionCode higher than the installed copy and sign with the same " +
                "certificate for updates.")
            Bullet("List native ABIs you actually bundle. Do not claim support you did not test.")
            Bullet("No anti-tamper bypass, stealth, or code that targets apps the user does not " +
                "own. Such submissions are rejected.")
        }
        Text(
            "Submissions are reviewed manually. ROOTBEER never downloads or runs a submitted " +
                "package automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (reports.isNotEmpty()) {
        BeerCard {
            CardHeader(
                "Your reports",
                "Forms opened from this device. Their status lives in the GitHub thread.",
                icon = Icons.Rounded.BugReport,
            )
            reports.forEach { event ->
                KeyValueRow(formatEpoch(event.at), event.title)
            }
            NoteBanner(
                "ROOTBEER does not poll GitHub for issue status. Open the thread to see " +
                    "whether it was triaged, fixed or closed.",
                NoteTone.INFO,
            )
        }
    }

    BeerCard {
        CardHeader("Credits", "The people behind the tools", icon = Icons.Rounded.Lightbulb)
        Bullet("No signal · Eclipse · Jammantech · Rootbeer Group")
        Bullet("libadb-android by Muntashir Akon")
        Bullet("BouncyCastle and Conscrypt maintainers")
        Bullet("Frida by Ole André V. Ravnås and contributors")
        Bullet("Every community contributor who filed a reproducible report")
    }
}

@Composable
private fun ChangelogTab() {
    BeerCard {
        CardHeader("v1.20 — The ecosystem update", "Current release", icon = Icons.Rounded.AutoAwesome)
        Bullet("New navigation: Home, Mods, Root, Tools, AI, Developer, Settings.")
        Bullet("Green Lantern design system (#27C45A on #101410).")
        Bullet("Home dashboard with live device, storage, root and component status.")
        Bullet("Root hub: capability checks, recovery guidance, history and error reporting.")
        Bullet("Reversible CPU governor and frequency management with read-back verification.")
        Bullet("Mod manager: search, categories, metadata, signature classification, backups.")
        Bullet("Tools: device info, log viewer, package inspector, storage, compatibility, " +
            "diagnostics export and update center.")
        Bullet("AI assistant with streaming, Markdown, secure key storage and no device access.")
        Bullet("Developer Hub with APK validator, docs, guidelines and community reporting.")
        Bullet("Operation history persisted locally across launches.")
    }
    BeerCard {
        CardHeader("Earlier", null)
        Bullet("v1.11 — ADB pairing hardening, update channel, root apps policies.")
        Bullet("v1.1 — First public release of the Lantern root flow.")
    }
}

private fun issueUrl(kind: String, title: String, body: String): String {
    val label = when (kind) {
        "Bug" -> "bug"
        "Feature" -> "enhancement"
        "Beta" -> "beta"
        "Mod submission" -> "mod-submission"
        else -> "feedback"
    }
    return "https://github.com/mlsplays/ROOTBEER-Lantern/issues/new" +
        "?title=${encode(title)}&body=${encode(body)}&labels=${encode(label)}"
}

private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
