package com.radr.app.presentation.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import com.radr.core.hud.AmbientInk
import com.radr.core.hud.Black
import com.radr.core.hud.DangerRed
import com.radr.core.hud.WarnAmber
import com.radr.core.hud.White
import com.radr.core.hud.over
import com.radr.core.hud.tokenColor
import com.radr.core.protocol.ThemeTokens

// Builds the Wear M3 scheme from the synced theme tokens; surfaces stay black for OLED power and burn-in safety.
fun radrWearColorScheme(tokens: ThemeTokens, ambient: Boolean): ColorScheme {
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
fun RadrWearTheme(
    tokens: ThemeTokens,
    ambient: Boolean,
    content: @Composable () -> Unit,
) {
    val scheme = remember(tokens.hudAccent, ambient) { radrWearColorScheme(tokens, ambient) }
    val language = LocalConfiguration.current.locales[0].language
    val typography = remember(language) { radrWearTypography(language) }
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
