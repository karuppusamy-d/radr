package com.radr.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.radr.app.data.settings.AppSeed

// Warn tones are not part of the M3 scheme; off-route and offline banners need them in both modes.
@Immutable
data class RadrExtendedColors(
    val warn: Color,
    val onWarn: Color,
    val warnContainer: Color,
    val onWarnContainer: Color,
    val mapScrim: Color,
)

val LocalRadrColors = staticCompositionLocalOf {
    RadrExtendedColors(Color(0xFFFFB77C), Color(0xFF4C2700), Color(0xFF5C2D00), Color(0xFFFFDCC2), Color(0xCC111318))
}

private data class SeedTones(
    val primary: Long,
    val onPrimary: Long,
    val primaryContainer: Long,
    val onPrimaryContainer: Long,
    val secondaryContainer: Long,
    val onSecondaryContainer: Long,
)

// Tone values transcribed from the approved prototype's CSS custom properties.
private fun darkTones(seed: AppSeed) = when (seed) {
    AppSeed.EMERALD -> SeedTones(0xFF6EE79C, 0xFF00391B, 0xFF0C522A, 0xFFC7F9D7, 0xFF273730, 0xFFC5E8D4)
    AppSeed.CYAN -> SeedTones(0xFF5CE1F6, 0xFF00363E, 0xFF004F59, 0xFFB7F1FF, 0xFF1F353B, 0xFFC2E8F2)
    AppSeed.AMBER -> SeedTones(0xFFFFB77C, 0xFF4C2700, 0xFF6D3A00, 0xFFFFDCC2, 0xFF3D2F24, 0xFFF0D7C4)
    AppSeed.VIOLET -> SeedTones(0xFFD0BCFF, 0xFF381E72, 0xFF4F378B, 0xFFEADDFF, 0xFF332D41, 0xFFE8DEF8)
}

private fun lightTones(seed: AppSeed) = when (seed) {
    AppSeed.EMERALD -> SeedTones(0xFF006C38, 0xFFFFFFFF, 0xFFB8F3C9, 0xFF00210E, 0xFFD3EBDA, 0xFF102B1C)
    AppSeed.CYAN -> SeedTones(0xFF006876, 0xFFFFFFFF, 0xFFA8EEFF, 0xFF001F24, 0xFFCCE8EE, 0xFF0B2429)
    AppSeed.AMBER -> SeedTones(0xFF934B00, 0xFFFFFFFF, 0xFFFFDCC2, 0xFF301400, 0xFFF5DFCE, 0xFF2B1A0E)
    AppSeed.VIOLET -> SeedTones(0xFF6750A4, 0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D, 0xFFE8DEF8, 0xFF1D192B)
}

fun radrColorScheme(dark: Boolean, seed: AppSeed): ColorScheme {
    if (dark) {
        val t = darkTones(seed)
        return darkColorScheme(
            primary = Color(t.primary),
            onPrimary = Color(t.onPrimary),
            primaryContainer = Color(t.primaryContainer),
            onPrimaryContainer = Color(t.onPrimaryContainer),
            secondary = Color(t.onSecondaryContainer),
            onSecondary = Color(t.secondaryContainer),
            secondaryContainer = Color(t.secondaryContainer),
            onSecondaryContainer = Color(t.onSecondaryContainer),
            tertiary = Color(0xFFFFB77C),
            onTertiary = Color(0xFF4C2700),
            tertiaryContainer = Color(0xFF5C2D00),
            onTertiaryContainer = Color(0xFFFFDCC2),
            background = Color(0xFF111318),
            onBackground = Color(0xFFE3E5EC),
            surface = Color(0xFF111318),
            onSurface = Color(0xFFE3E5EC),
            surfaceVariant = Color(0xFF272B33),
            onSurfaceVariant = Color(0xFFA6ADBD),
            surfaceDim = Color(0xFF0C0E12),
            surfaceBright = Color(0xFF323640),
            surfaceContainerLowest = Color(0xFF0C0E12),
            surfaceContainerLow = Color(0xFF171A20),
            surfaceContainer = Color(0xFF1D2027),
            surfaceContainerHigh = Color(0xFF272B33),
            surfaceContainerHighest = Color(0xFF323640),
            outline = Color(0xFF747B8C),
            outlineVariant = Color(0xFF2E3340),
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005),
            errorContainer = Color(0xFF93000A),
            onErrorContainer = Color(0xFFFFDAD6),
            inverseSurface = Color(0xFFE3E5EC),
            inverseOnSurface = Color(0xFF1D2027),
            inversePrimary = Color(lightTones(seed).primary),
            scrim = Color(0xFF000000),
        )
    }
    val t = lightTones(seed)
    return lightColorScheme(
        primary = Color(t.primary),
        onPrimary = Color(t.onPrimary),
        primaryContainer = Color(t.primaryContainer),
        onPrimaryContainer = Color(t.onPrimaryContainer),
        secondary = Color(t.onSecondaryContainer),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(t.secondaryContainer),
        onSecondaryContainer = Color(t.onSecondaryContainer),
        tertiary = Color(0xFF9A4700),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFFFE0C4),
        onTertiaryContainer = Color(0xFF331200),
        background = Color(0xFFF7F9FC),
        onBackground = Color(0xFF181C22),
        surface = Color(0xFFF7F9FC),
        onSurface = Color(0xFF181C22),
        surfaceVariant = Color(0xFFE2E7F0),
        onSurfaceVariant = Color(0xFF464D5C),
        surfaceDim = Color(0xFFD8DFE9),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF1F4F9),
        surfaceContainer = Color(0xFFEAEEF5),
        surfaceContainerHigh = Color(0xFFE2E7F0),
        surfaceContainerHighest = Color(0xFFD8DFE9),
        outline = Color(0xFF747B8C),
        outlineVariant = Color(0xFFCFD6E3),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        inverseSurface = Color(0xFF2D3138),
        inverseOnSurface = Color(0xFFEFF1F7),
        inversePrimary = Color(darkTones(seed).primary),
        scrim = Color(0xFF000000),
    )
}

private fun extendedColors(dark: Boolean) = if (dark) {
    RadrExtendedColors(Color(0xFFFFB77C), Color(0xFF4C2700), Color(0xFF5C2D00), Color(0xFFFFDCC2), Color(0xCC111318))
} else {
    RadrExtendedColors(Color(0xFF9A4700), Color(0xFFFFFFFF), Color(0xFFFFE0C4), Color(0xFF331200), Color(0xCCF7F9FC))
}

@Composable
fun RadrAppTheme(
    dark: Boolean,
    seed: AppSeed,
    content: @Composable () -> Unit,
) {
    val scheme = remember(dark, seed) { radrColorScheme(dark, seed) }
    val extended = remember(dark) { extendedColors(dark) }
    CompositionLocalProvider(LocalRadrColors provides extended) {
        MaterialTheme(colorScheme = scheme, typography = Typography, content = content)
    }
}
