package com.rootbeergroup.rootbeer.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.rootbeergroup.rootbeer.data.Accent
import com.rootbeergroup.rootbeer.data.ThemeMode

// ROOTBEER v1.20 brand palette. Exposed so screens can use the exact values
// without copying hex strings around.
val BeerGreen = Color(0xFF27C45A)
val BeerGreenDim = Color(0xFF1B8F41)
val BeerGreenSoft = Color(0xFF123A22)
val BeerBackground = Color(0xFF101410)
val BeerCard = Color(0xFF17231A)
val BeerCardHigh = Color(0xFF1E2C22)
val BeerOutline = Color(0xFF2A3A2F)
val BeerText = Color(0xFFE6EFE8)
val BeerTextDim = Color(0xFFA7B8AC)
val BeerAmber = Color(0xFFF0B85A)
val BeerRed = Color(0xFFE4675F)
val BeerBlue = Color(0xFF6FB3E0)

private val DarkBackground = BeerBackground
private val DarkSurface = Color(0xFF121A15)
private val DarkSurfaceLow = BeerCard
private val DarkSurfaceHigh = BeerCardHigh
private val DarkOutline = BeerOutline
private val DarkOnSurface = BeerText
private val DarkOnVariant = BeerTextDim

private data class AccentColors(
    val darkPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
    val lightPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
)

private fun accentColors(accent: Accent): AccentColors = when (accent) {
    Accent.GREEN -> AccentColors(
        darkPrimary = BeerGreen,
        darkContainer = BeerGreenSoft,
        darkOnContainer = Color(0xFFC9F6D9),
        lightPrimary = Color(0xFF146B34),
        lightContainer = Color(0xFFC9F6D9),
        lightOnContainer = Color(0xFF00210F),
    )
    Accent.MAGENTA -> AccentColors(
        darkPrimary = Color(0xFFFF6FB5),
        darkContainer = Color(0xFF5C1139),
        darkOnContainer = Color(0xFFFFD9E8),
        lightPrimary = Color(0xFFB0005B),
        lightContainer = Color(0xFFFFD9E8),
        lightOnContainer = Color(0xFF3A0022),
    )
    Accent.BLUE -> AccentColors(
        darkPrimary = Color(0xFF8CC7FF),
        darkContainer = Color(0xFF004C71),
        darkOnContainer = Color(0xFFCDE5FF),
        lightPrimary = Color(0xFF00639B),
        lightContainer = Color(0xFFCDE5FF),
        lightOnContainer = Color(0xFF001D31),
    )
    Accent.ORANGE -> AccentColors(
        darkPrimary = Color(0xFFFFB066),
        darkContainer = Color(0xFF6A3200),
        darkOnContainer = Color(0xFFFFDCC2),
        lightPrimary = Color(0xFFA34F00),
        lightContainer = Color(0xFFFFDCC2),
        lightOnContainer = Color(0xFF351000),
    )
    Accent.DYNAMIC -> accentColors(Accent.GREEN)
}

@Composable
fun RootbeerTheme(
    mode: ThemeMode,
    accent: Accent,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val context = LocalContext.current
    val scheme = if (accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        val a = accentColors(accent)
        if (dark) {
            darkColorScheme(
                primary = a.darkPrimary,
                onPrimary = Color(0xFF04150A),
                primaryContainer = a.darkContainer,
                onPrimaryContainer = a.darkOnContainer,
                secondary = a.darkPrimary.copy(alpha = 0.80f),
                onSecondary = Color(0xFF04150A),
                secondaryContainer = DarkSurfaceHigh,
                onSecondaryContainer = DarkOnSurface,
                tertiary = BeerAmber,
                background = DarkBackground,
                onBackground = DarkOnSurface,
                surface = DarkSurface,
                onSurface = DarkOnSurface,
                surfaceVariant = DarkSurfaceHigh,
                onSurfaceVariant = DarkOnVariant,
                surfaceContainerLowest = Color(0xFF0B0F0C),
                surfaceContainerLow = DarkSurfaceLow,
                surfaceContainer = Color(0xFF1A271E),
                surfaceContainerHigh = DarkSurfaceHigh,
                surfaceContainerHighest = Color(0xFF27372C),
                outline = Color(0xFF4A5C4F),
                outlineVariant = DarkOutline,
                error = BeerRed,
                onError = Color(0xFF2A0A08),
            )
        } else {
            lightColorScheme(
                primary = a.lightPrimary,
                onPrimary = Color.White,
                primaryContainer = a.lightContainer,
                onPrimaryContainer = a.lightOnContainer,
                secondary = a.lightPrimary,
                tertiary = Color(0xFF7A5200),
                background = Color(0xFFF4F8F4),
                onBackground = Color(0xFF111812),
                surface = Color(0xFFFAFCFA),
                onSurface = Color(0xFF111812),
                surfaceVariant = Color(0xFFE2EBE4),
                onSurfaceVariant = Color(0xFF46564B),
                surfaceContainerLow = Color(0xFFEDF4EE),
                surfaceContainerHigh = Color(0xFFE4EDE6),
                outline = Color(0xFF718277),
                outlineVariant = Color(0xFFC6D3C9),
                error = Color(0xFFB3261E),
            )
        }
    }

    MaterialTheme(colorScheme = scheme, content = content)
}
