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

private val DarkBackground = Color(0xFF0E0F13)
private val DarkSurface = Color(0xFF121419)
private val DarkSurfaceLow = Color(0xFF171A20)
private val DarkSurfaceHigh = Color(0xFF22262E)
private val DarkOutline = Color(0xFF2E333D)
private val DarkOnSurface = Color(0xFFE4E6EB)
private val DarkOnVariant = Color(0xFFA9AFBC)

private data class AccentColors(
    val darkPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
    val lightPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
)

private fun accentColors(accent: Accent): AccentColors = when (accent) {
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
    Accent.GREEN -> AccentColors(
        darkPrimary = Color(0xFF76E0A1),
        darkContainer = Color(0xFF00522B),
        darkOnContainer = Color(0xFFC8F5D8),
        lightPrimary = Color(0xFF006C3A),
        lightContainer = Color(0xFFC8F5D8),
        lightOnContainer = Color(0xFF002110),
    )
    Accent.ORANGE -> AccentColors(
        darkPrimary = Color(0xFFFFB066),
        darkContainer = Color(0xFF6A3200),
        darkOnContainer = Color(0xFFFFDCC2),
        lightPrimary = Color(0xFFA34F00),
        lightContainer = Color(0xFFFFDCC2),
        lightOnContainer = Color(0xFF351000),
    )
    Accent.DYNAMIC -> accentColors(Accent.MAGENTA)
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
                onPrimary = Color(0xFF1A0010),
                primaryContainer = a.darkContainer,
                onPrimaryContainer = a.darkOnContainer,
                secondary = a.darkPrimary.copy(alpha = 0.78f),
                tertiary = a.darkOnContainer,
                background = DarkBackground,
                onBackground = DarkOnSurface,
                surface = DarkSurface,
                onSurface = DarkOnSurface,
                surfaceVariant = DarkSurfaceHigh,
                onSurfaceVariant = DarkOnVariant,
                surfaceContainerLowest = Color(0xFF0A0B0E),
                surfaceContainerLow = DarkSurfaceLow,
                surfaceContainer = Color(0xFF1B1E25),
                surfaceContainerHigh = DarkSurfaceHigh,
                surfaceContainerHighest = Color(0xFF2A2F39),
                outline = Color(0xFF5A616E),
                outlineVariant = DarkOutline,
            )
        } else {
            lightColorScheme(
                primary = a.lightPrimary,
                primaryContainer = a.lightContainer,
                onPrimaryContainer = a.lightOnContainer,
                secondary = a.lightPrimary,
                tertiary = a.lightPrimary,
            )
        }
    }

    MaterialTheme(colorScheme = scheme, content = content)
}
