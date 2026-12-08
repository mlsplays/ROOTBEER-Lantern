package com.rootbeergroup.rootbeer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.rootbeergroup.rootbeer.RootbeerApp
import androidx.compose.material3.SnackbarHostState

/**
 * Tools tab: the Frida server card plus the real operation history.
 *
 * Everything here is something the app can actually do on this device; an
 * unsupported tool is shown as unsupported instead of a dead control.
 */
@Composable
fun ToolsScreen(
    app: RootbeerApp,
    snackbarHostState: SnackbarHostState,
) {
    val activity by app.activity.state.collectAsState()

    PageColumn {
        FridaServerCard(app = app, snackbarHostState = snackbarHostState)

        BeerCard {
            CardHeader(
                title = "Activity",
                subtitle = "Operations this app actually ran, newest first.",
                icon = Icons.Rounded.History,
                trailing = {
                    if (activity.isNotEmpty()) {
                        TextButton(onClick = { app.activity.clear() }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Clear")
                        }
                    }
                },
            )
            if (activity.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.History,
                    title = "Nothing yet",
                    body = "Root runs, installs, backups and Frida operations are recorded here.",
                )
            } else {
                activity.take(40).forEach { event ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            text = event.category,
                            color = if (event.ok) BeerGreen else BeerRed,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(event.title, style = MaterialTheme.typography.bodyMedium)
                            if (event.detail.isNotBlank()) {
                                Text(
                                    text = event.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = formatEpoch(event.at),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        BeerCard {
            CardHeader(
                title = "How Frida is installed",
                subtitle = null,
                icon = Icons.Rounded.Terminal,
            )
            Text(
                text = "Tap Install and Rootbeer asks GitHub for the newest Frida " +
                    "release, picks the frida-server build for this headset's ABI, " +
                    "decompresses it on the device, checks the ELF architecture and " +
                    "the SHA-256 of the pushed copy, then installs it at " +
                    "/data/local/tmp/frida-server.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NoteBanner(
                "frida-server is not injected into any app by Rootbeer. Start exposes " +
                    "a localhost server; your own Frida client attaches to it. " +
                    "Uninstall stops the process before deleting the binary.",
                NoteTone.INFO,
            )
        }

        Spacer(Modifier.size(18.dp))
    }
}
