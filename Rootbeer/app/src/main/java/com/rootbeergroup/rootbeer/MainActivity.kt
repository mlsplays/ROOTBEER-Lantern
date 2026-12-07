package com.rootbeergroup.rootbeer

import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.adb.AdbState
import com.rootbeergroup.rootbeer.root.RootSession
import com.rootbeergroup.rootbeer.ui.AppsScreen
import com.rootbeergroup.rootbeer.ui.OkGreen
import com.rootbeergroup.rootbeer.ui.RootScreen
import com.rootbeergroup.rootbeer.ui.RootbeerTheme
import com.rootbeergroup.rootbeer.ui.SettingsScreen
import com.rootbeergroup.rootbeer.ui.StatusDot
import com.rootbeergroup.rootbeer.ui.openMagiskApp
import com.rootbeergroup.rootbeer.ui.openWirelessSettings
import kotlinx.coroutines.launch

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

            RootbeerTheme(mode = settings.themeMode, accent = settings.accent) {
                val context = LocalContext.current
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                var screen by rememberSaveable {
                    mutableStateOf(if (intent?.getBooleanExtra("apps", false) == true) "apps" else "root")
                }

                LaunchedEffect(Unit) {
                    app.rootSession.recoverOrphaned()
                    // Check the GitHub release channel on every app open.
                    app.updater.check()
                }

                LaunchedEffect(settings.autoConnect) {
                    // Connect on open (and when the switch is turned on) so the
                    // card shows live status without a tap. The paired key is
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

                LaunchedEffect(screen) {
                    if (screen == "root" &&
                        adbState is AdbState.Connected &&
                        rootState.phase != RootSession.Phase.ROOTING
                    ) {
                        app.adb.refresh()
                    }
                }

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
                                        text = when (screen) {
                                            "apps" -> "Root apps"
                                            "settings" -> "Settings"
                                            else -> "Rootbeer"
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
                                if (screen != "root") {
                                    IconButton(onClick = { screen = "root" }) {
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
                                        color = if (adbState is AdbState.Connected) OkGreen else
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    Text(
                                        text = if (adbState is AdbState.Connected) "ADB" else "offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                }
                                if (screen == "root") {
                                    IconButton(onClick = { screen = "apps" }) {
                                        Icon(Icons.Rounded.Apps, contentDescription = "Root apps")
                                    }
                                    IconButton(onClick = { screen = "settings" }) {
                                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                titleContentColor = MaterialTheme.colorScheme.onBackground,
                            ),
                        )
                    },
                ) { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        when (screen) {
                            "settings" -> SettingsScreen(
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
                            "apps" -> AppsScreen(
                                app = app,
                                snackbarHostState = snackbarHostState,
                            )
                            else -> RootScreen(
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
                                onOpenApps = { screen = "apps" },
                            )
                        }
                    }
                }
            }
        }
    }
}
