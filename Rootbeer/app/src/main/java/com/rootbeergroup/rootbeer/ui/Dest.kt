package com.rootbeergroup.rootbeer.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Security
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Primary destinations in the bottom bar / navigation rail. Settings is not a
 * tab: it stays one tap away in the top bar.
 */
enum class Dest(val label: String, val shortLabel: String, val icon: ImageVector) {
    HOME("Home", "Home", Icons.Rounded.Home),
    MODS("Mods", "Mods", Icons.Rounded.Extension),
    ROOT("Root", "Root", Icons.Rounded.Security),
    TOOLS("Tools", "Tools", Icons.Rounded.Build);

    companion object {
        val primary: List<Dest> = listOf(HOME, MODS, ROOT, TOOLS)
    }
}
