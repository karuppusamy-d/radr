package net.techbuz.ridehud.presentation.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import net.techbuz.ridehud.core.hud.AmbientInk
import net.techbuz.ridehud.core.hud.Black
import net.techbuz.ridehud.core.hud.DangerRed
import net.techbuz.ridehud.core.hud.WarnAmber
import net.techbuz.ridehud.core.hud.White
import net.techbuz.ridehud.core.hud.over
import net.techbuz.ridehud.core.hud.tokenColor
import net.techbuz.ridehud.core.protocol.ThemeTokens

// Builds the Wear M3 scheme from the synced theme tokens; surfaces stay black for OLED power and burn-in safety.
fun rideHudWearColorScheme(tokens: ThemeTokens, ambient: Boolean): ColorScheme {
    val accent = if (ambient) AmbientInk else tokenColor(tokens.hudAccent)
    val container = accent.over(Black, 0.28f)
    val surfaceLow = Color(0xFF0E0F11)
    val surface = Color(0xFF16181B)
    val surfaceHigh = Color(0xFF222529)
    return ColorScheme(
        primary = accent,
        primaryDim = accent.over(Black, 0.78f),
        primaryContainer = container,
        onPrimary = Black,
        onPrimaryContainer = White,
        secondary = accent.over(White, 0.55f),
        secondaryDim = accent.over(White, 0.40f),
        secondaryContainer = surfaceHigh,
        onSecondary = Black,
        onSecondaryContainer = White,
        tertiary = WarnAmber,
        tertiaryDim = WarnAmber.over(Black, 0.78f),
        tertiaryContainer = WarnAmber.over(Black, 0.26f),
        onTertiary = Black,
        onTertiaryContainer = White,
        surfaceContainerLow = surfaceLow,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceHigh,
        onSurface = White,
        onSurfaceVariant = Color(0xFFC4C7CC),
        outline = accent.over(Black, 0.6f),
        outlineVariant = Color(0xFF3A3D42),
        background = Black,
        onBackground = White,
        error = DangerRed,
        errorDim = DangerRed.over(Black, 0.78f),
        errorContainer = DangerRed.over(Black, 0.3f),
        onError = Black,
        onErrorContainer = White,
    )
}

@Composable
fun RideHudWearTheme(
    tokens: ThemeTokens,
    ambient: Boolean,
    content: @Composable () -> Unit,
) {
    val scheme = remember(tokens.hudAccent, ambient) { rideHudWearColorScheme(tokens, ambient) }
    val language = LocalConfiguration.current.locales[0].language
    val typography = remember(language) { rideHudWearTypography(language) }
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
