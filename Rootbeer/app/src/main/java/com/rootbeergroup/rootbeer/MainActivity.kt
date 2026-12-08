package com.rootbeergroup.rootbeer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.ai.RootyAction
import com.rootbeergroup.rootbeer.core.DeviceInfo
import com.rootbeergroup.rootbeer.core.DiagnosticReport
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.ui.AiScreen
import com.rootbeergroup.rootbeer.ui.AppsScreen
import com.rootbeergroup.rootbeer.ui.CpuScreen
import com.rootbeergroup.rootbeer.ui.Dest
import com.rootbeergroup.rootbeer.ui.DeveloperScreen
import com.rootbeergroup.rootbeer.ui.HomeScreen
import com.rootbeergroup.rootbeer.ui.ModsScreen
import com.rootbeergroup.rootbeer.ui.OkGreen
import com.rootbeergroup.rootbeer.ui.PowerControlsScreen
import com.rootbeergroup.rootbeer.ui.RootHubScreen
import com.rootbeergroup.rootbeer.ui.RootScreen
import com.rootbeergroup.rootbeer.ui.RootShellScreen
import com.rootbeergroup.rootbeer.ui.RootbeerTheme
import com.rootbeergroup.rootbeer.ui.SettingsScreen
import com.rootbeergroup.rootbeer.ui.StatusDot
import com.rootbeergroup.rootbeer.ui.ToolsScreen
import com.rootbeergroup.rootbeer.ui.openWirelessSettings
import com.rootbeergroup.rootbeer.update.Updater
import kotlinx.coroutines.launch

/** A sub-page opened from Root or Tools; the rail keeps the primary destination. */
private enum class Sub(val title: String) {
    ROOT_FLOW("Lantern Root"),
    ROOT_APPS("Root apps"),
    CPU("CPU governor"),
    ROOT_SHELL("Root shell"),
    POWER("Power & Magisk"),
}

class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as RootbeerApp

        setContent {
            val settings by app.settings.state.collectAsState()
            val adbState by app.adb.state.collectAsState()
            val rootState by app.rootSession.state.collectAsState()
            val updateState by app.updater.state.collectAsState()
            val rootProbe by app.rootStatus.collectAsState()

            RootbeerTheme(mode = settings.themeMode, accent = settings.accent) {
                val context = LocalContext.current
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                var dest by rememberSaveable { mutableStateOf(Dest.HOME) }
                var sub by rememberSaveable { mutableStateOf<Sub?>(null) }
                var navMenuOpen by remember { mutableStateOf(false) }
                var quickJumpOpen by remember { mutableStateOf(false) }
                var pendingApps by remember {
                    mutableStateOf(intent?.getBooleanExtra("apps", false) == true)
                }

                val rootAvailable = rootState.rooted || rootProbe?.available == true

                LaunchedEffect(Unit) {
                    app.rootSession.recoverOrphaned()
                    app.probeRoot()
                    // Check the GitHub release channel on every app open.
                    app.updater.check()
                    if (pendingApps) {
                        pendingApps = false
                        dest = Dest.ROOT
                        sub = Sub.ROOT_APPS
                    }
                }

                LaunchedEffect(settings.autoConnect) {
                    // Connect on open (and when the switch is turned on) so the
                    // cards show live status without a tap. The paired key is
                    // reused; a missing pairing still updates the state and the
                    // UI then asks for the code.
                    if (settings.autoConnect &&
                        app.adb.state.value !is AdbState.Connected &&
                        app.adb.state.value !is AdbState.Connecting
                    ) {
                        if (app.adb.connect() is AdbState.Connected) {
                            app.rootSession.checkRootStatus()
                        }
                    }
                }

                LaunchedEffect(rootState.rooted) { app.probeRoot() }

                LaunchedEffect(dest, sub) {
                    if ((dest == Dest.ROOT || dest == Dest.HOME) &&
                        adbState is AdbState.Connected &&
                        rootState.phase != RootSession.Phase.ROOTING
                    ) {
                        app.adb.refresh()
                    }
                }

                BackHandler(enabled = sub != null || dest != Dest.HOME) {
                    if (sub != null) sub = null else dest = Dest.HOME
                }

                val installUpdate: () -> Unit = {
                    if (app.updater.install() == Updater.InstallResult.NEEDS_PERMISSION) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                "Allow Rootbeer to install apps, then tap Install again"
                            )
                        }
                    }
                }

                val exportReport: () -> Unit = {
                    scope.launch {
                        val snapshot = DeviceInfo.snapshot(context, adb = app.adb)
                        val policies = app.cpu.snapshot().policies
                        val file = DiagnosticReport.write(
                            context = context,
                            version = app.updater.currentVersion(),
                            device = snapshot,
                            settings = settings,
                            adbState = adbState,
                            rooted = rootAvailable,
                            activity = app.activity.state.value,
                            policies = policies,
                            aiKeyPresent = app.aiKeys.hasKey(),
                        )
                        if (file != null) {
                            DiagnosticReport.share(context, file)
                            snackbarHostState.showSnackbar("Diagnostic report created")
                        } else {
                            snackbarHostState.showSnackbar("Could not create the report")
                        }
                    }
                }

                val openDestination: (Dest) -> Unit = { target ->
                    dest = target
                    sub = null
                }

                BoxWithConstraints {
                    val wide = maxWidth >= 720.dp
                    Scaffold(
                        containerColor = MaterialTheme.colorScheme.background,
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        topBar = {
                            TopAppBar(
                                title = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Text(
                                            text = sub?.title ?: dest.label,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.clickable {
                                                dest = Dest.ROOT
                                                sub = Sub.ROOT_FLOW
                                            },
                                        ) {
                                            Text(
                                                text = when {
                                                    rootAvailable -> "ROOTED"
                                                    rootState.phase == RootSession.Phase.ROOTING ->
                                                        "ROOTING"
                                                    else -> "LANTERN"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (rootAvailable) OkGreen
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(
                                                    horizontal = 8.dp,
                                                    vertical = 3.dp,
                                                ),
                                            )
                                        }
                                    }
                                },
                                navigationIcon = {
                                    if (sub != null || dest != Dest.HOME) {
                                        IconButton(onClick = {
                                            if (sub != null) sub = null else dest = Dest.HOME
                                        }) {
                                            Icon(
                                                Icons.Rounded.ArrowBack,
                                                contentDescription = "Back",
                                            )
                                        }
                                    }
                                },
                                actions = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .clickable {
                                                dest = Dest.ROOT
                                                sub = Sub.ROOT_FLOW
                                                if (adbState !is AdbState.Connected) {
                                                    scope.launch { app.adb.connect() }
                                                }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                    ) {
                                        StatusDot(
                                            color = if (adbState is AdbState.Connected) OkGreen else
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                                    .copy(alpha = 0.55f),
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        Text(
                                            text = if (adbState is AdbState.Connected) "ADB"
                                            else "offline",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(end = 2.dp),
                                        )
                                    }
                                    IconButton(onClick = { quickJumpOpen = true }) {
                                        Icon(
                                            Icons.Rounded.Search,
                                            contentDescription = "Quick jump",
                                        )
                                    }
                                    if (!wide) {
                                        Box {
                                            IconButton(onClick = { navMenuOpen = true }) {
                                                Icon(
                                                    Icons.Rounded.Menu,
                                                    contentDescription = "All screens",
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = navMenuOpen,
                                                onDismissRequest = { navMenuOpen = false },
                                            ) {
                                                Dest.entries.forEach { entry ->
                                                    DropdownMenuItem(
                                                        text = { Text(entry.label) },
                                                        leadingIcon = {
                                                            Icon(entry.icon, contentDescription = null)
                                                        },
                                                        onClick = {
                                                            navMenuOpen = false
                                                            openDestination(entry)
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (dest != Dest.SETTINGS) {
                                        IconButton(onClick = { openDestination(Dest.SETTINGS) }) {
                                            Icon(
                                                Icons.Rounded.Settings,
                                                contentDescription = "Settings",
                                            )
                                        }
                                    }
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = MaterialTheme.colorScheme.background,
                                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                                ),
                            )
                        },
                        bottomBar = {
                            if (!wide) {
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Dest.primary.forEach { entry ->
                                        NavigationBarItem(
                                            selected = dest == entry && sub == null,
                                            onClick = { openDestination(entry) },
                                            icon = {
                                                Icon(entry.icon, contentDescription = entry.label)
                                            },
                                            label = { Text(entry.shortLabel) },
                                            alwaysShowLabel = true,
                                        )
                                    }
                                }
                            }
                        },
                    ) { padding ->
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding),
                        ) {
                            if (wide) {
                                NavigationRail(
                                    containerColor = MaterialTheme.colorScheme.background,
                                    header = {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primary
                                                .copy(alpha = 0.14f),
                                        ) {
                                            Text(
                                                "RB",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(9.dp),
                                            )
                                        }
                                    },
                                ) {
                                    Spacer(Modifier.weight(0.3f))
                                    Dest.entries.forEach { entry ->
                                        NavigationRailItem(
                                            selected = dest == entry && sub == null,
                                            onClick = { openDestination(entry) },
                                            icon = {
                                                Icon(entry.icon, contentDescription = entry.label)
                                            },
                                            label = { Text(entry.shortLabel) },
                                            alwaysShowLabel = true,
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                            Box(modifier = Modifier.fillMaxSize()) {
                                val currentSub = sub
                                if (currentSub != null) {
                                    when (currentSub) {
                                        Sub.ROOT_FLOW -> RootScreen(
                                            app = app,
                                            settings = settings,
                                            adbState = adbState,
                                            rootState = rootState,
                                            snackbarHostState = snackbarHostState,
                                            updateState = updateState,
                                            onCheckUpdate = { app.updater.check() },
                                            onDownloadUpdate = { app.updater.download() },
                                            onInstallUpdate = installUpdate,
                                            onOpenApps = { sub = Sub.ROOT_APPS },
                                        )
                                        Sub.ROOT_APPS -> AppsScreen(
                                            app = app,
                                            snackbarHostState = snackbarHostState,
                                        )
                                        Sub.CPU -> CpuScreen(
                                            app = app,
                                            rootAvailable = rootAvailable,
                                            snackbarHostState = snackbarHostState,
                                        )
                                        Sub.ROOT_SHELL -> RootShellScreen(
                                            app = app,
                                            adbState = adbState,
                                            rootAvailable = rootAvailable,
                                            snackbarHostState = snackbarHostState,
                                        )
                                        Sub.POWER -> PowerControlsScreen(
                                            app = app,
                                            adbState = adbState,
                                            rootAvailable = rootAvailable,
                                            snackbarHostState = snackbarHostState,
                                        )
                                    }
                                } else {
                                    when (dest) {
                                        Dest.HOME -> HomeScreen(
                                            app = app,
                                            settings = settings,
                                            adbState = adbState,
                                            rootState = rootState,
                                            updateState = updateState,
                                            onNavigate = openDestination,
                                            onOpenRootFlow = {
                                                dest = Dest.ROOT
                                                sub = Sub.ROOT_FLOW
                                            },
                                            onOpenShell = {
                                                dest = Dest.TOOLS
                                                sub = Sub.ROOT_SHELL
                                            },
                                            onOpenPower = {
                                                dest = Dest.TOOLS
                                                sub = Sub.POWER
                                            },
                                            onOpenRootApps = {
                                                dest = Dest.ROOT
                                                sub = Sub.ROOT_APPS
                                            },
                                            onOpenCpu = {
                                                dest = Dest.ROOT
                                                sub = Sub.CPU
                                            },
                                            onCheckUpdate = { app.updater.check() },
                                            onDownloadUpdate = { app.updater.download() },
                                            onInstallUpdate = installUpdate,
                                            onOpenReleases = { app.updater.openReleases() },
                                        )
                                        Dest.MODS -> ModsScreen(
                                            app = app,
                                            snackbarHostState = snackbarHostState,
                                        )
                                        Dest.ROOT -> RootHubScreen(
                                            app = app,
                                            settings = settings,
                                            adbState = adbState,
                                            rootState = rootState,
                                            onUpdate = { transform -> app.settings.update(transform) },
                                            onOpenRootFlow = { sub = Sub.ROOT_FLOW },
                                            onOpenCpu = { sub = Sub.CPU },
                                            onOpenApps = { sub = Sub.ROOT_APPS },
                                            onExportReport = exportReport,
                                        )
                                        Dest.TOOLS -> ToolsScreen(
                                            app = app,
                                            settings = settings,
                                            adbState = adbState,
                                            rootStateRooted = rootAvailable,
                                            updateState = updateState,
                                            onOpenShell = { sub = Sub.ROOT_SHELL },
                                            onOpenPower = { sub = Sub.POWER },
                                            onCheckUpdate = { app.updater.check() },
                                            onDownloadUpdate = { app.updater.download() },
                                            onInstallUpdate = installUpdate,
                                            onOpenReleases = { app.updater.openReleases() },
                                            snackbarHostState = snackbarHostState,
                                        )
                                        Dest.AI -> AiScreen(
                                            app = app,
                                            settings = settings,
                                            onUpdate = { transform -> app.settings.update(transform) },
                                            snackbarHostState = snackbarHostState,
                                            onRootyAction = { action ->
                                                when (action) {
                                                    RootyAction.HOME -> {
                                                        dest = Dest.HOME
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.MODS -> {
                                                        dest = Dest.MODS
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.ROOT -> {
                                                        dest = Dest.ROOT
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.TOOLS -> {
                                                        dest = Dest.TOOLS
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.DEVELOPER -> {
                                                        dest = Dest.DEV
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.SETTINGS -> {
                                                        dest = Dest.SETTINGS
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.AI -> {
                                                        dest = Dest.AI
                                                        sub = null
                                                        true
                                                    }
                                                    RootyAction.ROOT_APPS -> {
                                                        dest = Dest.ROOT
                                                        sub = Sub.ROOT_APPS
                                                        true
                                                    }
                                                    RootyAction.CPU -> {
                                                        dest = Dest.ROOT
                                                        sub = Sub.CPU
                                                        true
                                                    }
                                                    RootyAction.START_ROOT -> {
                                                        // Open the flow only. Voice must not
                                                        // bypass the screen's connected gate
                                                        // or its Start button.
                                                        dest = Dest.ROOT
                                                        sub = Sub.ROOT_FLOW
                                                        true
                                                    }
                                                    RootyAction.CANCEL_ROOT -> {
                                                        app.rootSession.cancel()
                                                        true
                                                    }
                                                    RootyAction.CONNECT_ADB -> {
                                                        scope.launch {
                                                            if (app.adb.connect() is AdbState.Connected) {
                                                                app.rootSession.checkRootStatus()
                                                            }
                                                        }
                                                        true
                                                    }
                                                    RootyAction.DISCONNECT_ADB -> {
                                                        scope.launch { app.adb.disconnect() }
                                                        true
                                                    }
                                                    RootyAction.CHECK_ROOT -> {
                                                        scope.launch {
                                                            app.probeRoot()
                                                            app.rootSession.checkRootStatus()
                                                        }
                                                        true
                                                    }
                                                    RootyAction.DIAGNOSTICS -> {
                                                        exportReport()
                                                        true
                                                    }
                                                    RootyAction.CHECK_UPDATES -> {
                                                        app.updater.check()
                                                        true
                                                    }
                                                    RootyAction.WIRELESS_SETTINGS -> {
                                                        openWirelessSettings(context)
                                                        true
                                                    }
                                                    else -> false
                                                }
                                            },
                                        )
                                        Dest.DEV -> DeveloperScreen(
                                            app = app,
                                            snackbarHostState = snackbarHostState,
                                        )
                                        Dest.SETTINGS -> SettingsScreen(
                                            settings = settings,
                                            onUpdate = { transform -> app.settings.update(transform) },
                                            onOpenWirelessSettings = { openWirelessSettings(context) },
                                            onForgetKey = {
                                                scope.launch {
                                                    app.adb.forgetIdentity()
                                                    snackbarHostState.showSnackbar("ADB key forgotten")
                                                }
                                            },
                                            updateState = updateState,
                                            currentVersion = app.updater.currentVersion(),
                                            onCheckUpdate = { app.updater.check() },
                                            onDownloadUpdate = { app.updater.download() },
                                            onInstallUpdate = installUpdate,
                                            onOpenReleases = { app.updater.openReleases() },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (quickJumpOpen) {
                        var query by remember { mutableStateOf("") }
                        val items = remember {
                            listOf(
                                Triple("Lantern Root", "Root exploit & wireless ADB", Icons.Rounded.Security) to {
                                    dest = Dest.ROOT; sub = Sub.ROOT_FLOW
                                },
                                Triple("Root Shell", "Run commands as root or ADB shell", Icons.Rounded.Terminal) to {
                                    dest = Dest.TOOLS; sub = Sub.ROOT_SHELL
                                },
                                Triple("Power & Magisk", "Restart Magisk, soft reboot, supervisor", Icons.Rounded.PowerSettingsNew) to {
                                    dest = Dest.TOOLS; sub = Sub.POWER
                                },
                                Triple("Root Apps", "Manage Magisk superuser policies", Icons.Rounded.AdminPanelSettings) to {
                                    dest = Dest.ROOT; sub = Sub.ROOT_APPS
                                },
                                Triple("CPU Governor", "Tune CPU min/max & governor", Icons.Rounded.Speed) to {
                                    dest = Dest.ROOT; sub = Sub.CPU
                                },
                            ) + Dest.entries.map { entry ->
                                Triple(entry.label, "Open ${entry.label}", entry.icon) to {
                                    openDestination(entry)
                                }
                            }
                        }
                        val filtered = if (query.isBlank()) items else items.filter { (meta, _) ->
                            meta.first.contains(query, ignoreCase = true) ||
                                meta.second.contains(query, ignoreCase = true)
                        }
                        AlertDialog(
                            onDismissRequest = { quickJumpOpen = false },
                            title = { Text("Quick jump") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = query,
                                        onValueChange = { query = it },
                                        placeholder = { Text("Filter screens & tools…") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .heightIn(max = 320.dp)
                                            .verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        filtered.forEach { (meta, action) ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        quickJumpOpen = false
                                                        action()
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Icon(
                                                    meta.third,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        meta.first,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Medium,
                                                    )
                                                    Text(
                                                        meta.second,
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
                                TextButton(onClick = { quickJumpOpen = false }) { Text("Close") }
                            },
                        )
                    }
                }
            }
        }
    }
}
