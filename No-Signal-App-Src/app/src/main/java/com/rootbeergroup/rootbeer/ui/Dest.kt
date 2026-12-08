package com.rootbeergroup.rootbeer.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.graphics.vector.ImageVector

enum class Dest(val label: String, val shortLabel: String, val icon: ImageVector) {
    HOME("Home", "Home", Icons.Rounded.Home),
    MODS("Mods", "Mods", Icons.Rounded.Extension),
    ROOT("Root", "Root", Icons.Rounded.Security),
    APPS("Superuser apps", "Superuser", Icons.Rounded.Apps),
    TOOLS("Tools", "Tools", Icons.Rounded.Build),
    AI("Rooty", "Rooty", Icons.Rounded.AutoAwesome),
    DEV("Developer Hub", "Dev", Icons.Rounded.DeveloperMode),
    SETTINGS("Settings", "Settings", Icons.Rounded.Settings);

    companion object {
        /**
         * Easy navigation keeps three tabs only: the root page (with the ADB
         * pairing controls inline), Rooty, and the Superuser apps list. Other
         * screens stay reachable from Quick Jump and the top-bar menu.
         */
        val primary: List<Dest> = listOf(ROOT, AI, APPS)
    }
}
