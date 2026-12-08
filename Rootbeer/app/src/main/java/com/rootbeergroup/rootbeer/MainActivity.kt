package com.rootbeergroup.rootbeer

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.ui.AppsScreen
import com.rootbeergroup.rootbeer.ui.Dest
import com.rootbeergroup.rootbeer.ui.HomeScreen
import com.rootbeergroup.rootbeer.ui.ModsScreen
import com.rootbeergroup.rootbeer.ui.OkGreen
import com.rootbeergroup.rootbeer.ui.PairDialog
import com.rootbeergroup.rootbeer.ui.RootScreen
import com.rootbeergroup.rootbeer.ui.RootbeerTheme
import com.rootbeergroup.rootbeer.ui.SettingsScreen
import com.rootbeergroup.rootbeer.ui.StatusDot
import com.rootbeergroup.rootbeer.ui.ToolsScreen
import com.rootbeergroup.rootbeer.ui.openMagiskApp
import com.rootbeergroup.rootbeer.ui.openWirelessSettings
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as RootbeerApp
        val launchedForApps = intent?.getBooleanExtra("apps", false) == true
        val fridaSelfTest = intent?.getBooleanExtra("frida_selftest", false) == true

        setContent {
            val settings by app.settings.state.collectAsState()
            val adbState by app.adb.state.collectAsState()
            val rootState by app.rootSession.state.collectAsState()
            val updateState by app.updater.state.collectAsState()

            RootbeerTheme(mode = settings.themeMode, accent = settings.accent) {
                val context = LocalContext.current
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                var dest by rememberSaveable { mutableStateOf(Dest.HOME) }
                var sub by rememberSaveable { mutableStateOf<String?>(null) }
                var pendingApps by remember { mutableStateOf(launchedForApps) }
                var showPairDialog by remember { mutableStateOf(false) }
                var pairDialogKey by remember { mutableStateOf(0) }

                val connected = adbState is AdbState.Connected

                // One pairing/connect path for every screen. Pairing is only
                // requested when adbd says the key is unknown, so the common
                // case is a single tap that reuses the stored key.
                val connectAdb: () -> Unit = {
                    scope.launch {
                        when (val result = app.adb.connect()) {
                            is AdbState.Error -> snackbarHostState.showSnackbar(result.message)
                            AdbState.NeedsPairing, AdbState.Unauthorized -> {
                                pairDialogKey++
                                showPairDialog = true
                            }
                            is AdbState.Connected -> app.rootSession.checkRootStatus()
                            else -> Unit
                        }
                    }
                }
                val pairAdb: () -> Unit = {
                    pairDialogKey++
                    showPairDialog = true
                }

                LaunchedEffect(Unit) {
                    app.rootSession.recoverOrphaned()
                    // Check the GitHub release channel on every app open.
                    app.updater.check()
                }

                LaunchedEffect(fridaSelfTest) {
                    if (!fridaSelfTest) return@LaunchedEffect
                    val tag = "RootbeerFridaTest"
                    fun log(line: String) = Log.i(tag, line)
                    log("status.initial=${app.frida.status()}")
                    val first = app.frida.installLatest { log("stage=$it") }
                    log("install.first=$first")
                    log("status.installed=${app.frida.status()}")
                    log("start.first=${app.frida.start()}")
                    kotlinx.coroutines.delay(1_500)
                    log("status.started=${app.frida.status()}")
                    log("stop.first=${app.frida.stop().output}")
                    log("status.stopped=${app.frida.status()}")
                    val second = app.frida.installLatest { log("reinstall.stage=$it") }
                    log("install.second=$second")
                    log("start.second=${app.frida.start()}")
                    kotlinx.coroutines.delay(1_500)
                    log("status.secondStarted=${app.frida.status()}")
                    log("uninstall=${app.frida.uninstall()}")
                    log("status.final=${app.frida.status()}")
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

                // A header shortcut ("apps") needs ADB; wait for the automatic
                // connection before opening the root-app policy screen.
                LaunchedEffect(pendingApps, connected) {
                    if (pendingApps && connected) {
                        dest = Dest.ROOT
                        sub = "apps"
                        pendingApps = false
                    }
                }

                LaunchedEffect(dest, connected) {
                    if (dest == Dest.ROOT &&
                        connected &&
                        rootState.phase != RootSession.Phase.ROOTING
                    ) {
                        app.adb.refresh()
                    }
                }

                BackHandler(enabled = sub != null) { sub = null }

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
                                        text = when (sub) {
                                            "apps" -> "Root apps"
                                            "settings" -> "Settings"
                                            else -> dest.label
                                        },
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Text(
                                            text = when {
                                                rootState.rooted -> "ROOTED"
                                                rootState.phase == RootSession.Phase.ROOTING -> "ROOTING"
                                                else -> "LANTERN"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (rootState.rooted) OkGreen
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            },
                            navigationIcon = {
                                if (sub != null) {
                                    IconButton(onClick = { sub = null }) {
                                        Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
                                    }
                                }
                            },
                            actions = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    StatusDot(
                                        color = if (connected) OkGreen else
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    Text(
                                        text = if (connected) "ADB" else "offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                }
                                if (dest == Dest.ROOT && sub == null) {
                                    IconButton(onClick = { sub = "apps" }) {
                                        Icon(Icons.Rounded.Apps, contentDescription = "Root apps")
                                    }
                                }
                                IconButton(onClick = { sub = "settings" }) {
                                    Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                titleContentColor = MaterialTheme.colorScheme.onBackground,
                            ),
                        )
                    },
                    bottomBar = {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Dest.primary.forEach { item ->
                                NavigationBarItem(
                                    selected = sub == null && dest == item,
                                    // Root needs a live ADB link; every other tab
                                    // still renders useful information offline.
                                    enabled = item != Dest.ROOT || connected || dest == Dest.ROOT,
                                    onClick = {
                                        dest = item
                                        sub = null
                                    },
                                    icon = { Icon(item.icon, contentDescription = null) },
                                    label = { Text(item.shortLabel) },
                                )
                            }
                        }
                    },
                ) { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        when {
                            sub == "settings" -> SettingsScreen(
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
                                onInstallUpdate = {
                                    if (app.updater.install() ==
                                        com.rootbeergroup.rootbeer.update.Updater.InstallResult.NEEDS_PERMISSION
                                    ) {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                "Allow Rootbeer to install apps, then tap Install again"
                                            )
                                        }
                                    }
                                },
                                onOpenReleases = { app.updater.openReleases() },
                            )

                            sub == "apps" -> AppsScreen(
                                app = app,
                                snackbarHostState = snackbarHostState,
                            )

                            dest == Dest.HOME -> HomeScreen(
                                app = app,
                                adbState = adbState,
                                rootState = rootState,
                                updateState = updateState,
                                onConnectAdb = connectAdb,
                                onPairAdb = pairAdb,
                                onDisconnectAdb = { scope.launch { app.adb.disconnect() } },
                                onNavigate = { target ->
                                    if (target != Dest.ROOT || connected) {
                                        dest = target
                                        sub = null
                                    } else {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                "Connect wireless ADB before opening Root"
                                            )
                                        }
                                    }
                                },
                                onOpenSettings = { sub = "settings" },
                                onCheckUpdate = { app.updater.check() },
                                onDownloadUpdate = { app.updater.download() },
                                onInstallUpdate = {
                                    if (app.updater.install() ==
                                        com.rootbeergroup.rootbeer.update.Updater.InstallResult.NEEDS_PERMISSION
                                    ) {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                "Allow Rootbeer to install apps, then tap Install again"
                                            )
                                        }
                                    }
                                },
                                onOpenReleases = { app.updater.openReleases() },
                            )

                            dest == Dest.MODS -> ModsScreen(
                                app = app,
                                snackbarHostState = snackbarHostState,
                            )

                            dest == Dest.ROOT -> RootScreen(
                                app = app,
                                settings = settings,
                                adbState = adbState,
                                rootState = rootState,
                                snackbarHostState = snackbarHostState,
                                updateState = updateState,
                                onCheckUpdate = { app.updater.check() },
                                onDownloadUpdate = { app.updater.download() },
                                onInstallUpdate = {
                                    if (app.updater.install() ==
                                        com.rootbeergroup.rootbeer.update.Updater.InstallResult.NEEDS_PERMISSION
                                    ) {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                "Allow Rootbeer to install apps, then tap Install again"
                                            )
                                        }
                                    }
                                },
                                onOpenApps = { sub = "apps" },
                                onConnectAdb = connectAdb,
                                onPairAdb = pairAdb,
                            )

                            else -> ToolsScreen(
                                app = app,
                                snackbarHostState = snackbarHostState,
                            )
                        }
                    }
                }

                if (showPairDialog) {
                    PairDialog(
                        key = pairDialogKey,
                        onDismiss = { showPairDialog = false },
                        onPair = { code, port -> app.adb.pairWithCode(code, port) },
                        snackbarHostState = snackbarHostState,
                    )
                }
            }
        }
    }
}
