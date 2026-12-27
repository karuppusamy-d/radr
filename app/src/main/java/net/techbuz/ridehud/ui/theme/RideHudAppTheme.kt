package net.techbuz.ridehud.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.data.settings.AppSeed

// Warn tones are not part of the M3 scheme; off-route and offline banners need them in both modes.
@Immutable
data class RideHudExtendedColors(
    val warn: Color,
    val onWarn: Color,
    val warnContainer: Color,
    val onWarnContainer: Color,
    val mapScrim: Color,
)

val LocalRideHudColors = staticCompositionLocalOf {
    RideHudExtendedColors(Color(0xFFFFB77C), Color(0xFF4C2700), Color(0xFF5C2D00), Color(0xFFFFDCC2), Color(0xCC111318))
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

// Softer, lower-chroma light palette so light mode feels airy and calm instead of heavily saturated.
private fun lightTones(seed: AppSeed) = when (seed) {
    AppSeed.EMERALD -> SeedTones(0xFF217A55, 0xFFFFFFFF, 0xFFE1F2E8, 0xFF14422F, 0xFFEBF2EE, 0xFF284739)
    AppSeed.CYAN -> SeedTones(0xFF1F6E80, 0xFFFFFFFF, 0xFFE0F0F4, 0xFF143C46, 0xFFEBF2F4, 0xFF24434C)
    AppSeed.AMBER -> SeedTones(0xFF9C5E28, 0xFFFFFFFF, 0xFFF7EADF, 0xFF4B2B0E, 0xFFF4EFEA, 0xFF4B3725)
    AppSeed.VIOLET -> SeedTones(0xFF695B96, 0xFFFFFFFF, 0xFFEDE8F6, 0xFF2F254E, 0xFFF0EEF5, 0xFF39324B)
}

fun rideHudColorScheme(dark: Boolean, seed: AppSeed): ColorScheme {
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
        secondary = Color(0xFF4F5D57),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(t.secondaryContainer),
        onSecondaryContainer = Color(t.onSecondaryContainer),
        tertiary = Color(0xFF9C5D2D),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFF8EBE0),
        onTertiaryContainer = Color(0xFF4A280E),
        background = Color(0xFFFAFBFD),
        onBackground = Color(0xFF1C2028),
        surface = Color(0xFFFAFBFD),
        onSurface = Color(0xFF1C2028),
        surfaceVariant = Color(0xFFECEFF4),
        onSurfaceVariant = Color(0xFF5D6574),
        surfaceDim = Color(0xFFE4E8F0),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF5F7FA),
        surfaceContainer = Color(0xFFF1F3F7),
        surfaceContainerHigh = Color(0xFFEAEDF3),
        surfaceContainerHighest = Color(0xFFE2E6EE),
        outline = Color(0xFF8C94A3),
        outlineVariant = Color(0xFFDDE2EB),
        error = Color(0xFFB83838),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFCE9E8),
        onErrorContainer = Color(0xFF5A1919),
        inverseSurface = Color(0xFF2D3138),
        inverseOnSurface = Color(0xFFEFF1F7),
        inversePrimary = Color(darkTones(seed).primary),
        scrim = Color(0xFF000000),
    )
}

private fun extendedColors(dark: Boolean) = if (dark) {
    RideHudExtendedColors(Color(0xFFFFB77C), Color(0xFF4C2700), Color(0xFF5C2D00), Color(0xFFFFDCC2), Color(0xCC111318))
} else {
    RideHudExtendedColors(Color(0xFFA05D22), Color(0xFFFFFFFF), Color(0xFFF9EDE2), Color(0xFF4C2A0C), Color(0xCCFAFBFD))
}

// One set of corners for every screen: 14 for text fields and tiles, 18 for cards, 24 for sheets and dialogs. Text fields take extraSmall on their own.
val RideHudShapes = Shapes(
    extraSmall = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun RideHudAppTheme(
    dark: Boolean,
    seed: AppSeed,
    content: @Composable () -> Unit,
) {
    val scheme = remember(dark, seed) { rideHudColorScheme(dark, seed) }
    val extended = remember(dark) { extendedColors(dark) }
    val language = LocalConfiguration.current.locales[0].language
    val typography = remember(language) { rideHudTypography(language) }
    CompositionLocalProvider(LocalRideHudColors provides extended) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = RideHudShapes, content = content)
    }
}
