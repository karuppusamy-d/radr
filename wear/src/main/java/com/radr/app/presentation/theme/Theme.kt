package com.radr.app.presentation.theme

import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ColorScheme

enum class RadrColorTheme {
    GREEN_CRT,
    VECTOR,
    RACE_TRACK
}

@Composable
fun RadrTheme(
    themeStyle: RadrColorTheme = RadrColorTheme.GREEN_CRT,
    content: @Composable () -> Unit
) {
    val colorScheme = when (themeStyle) {
        RadrColorTheme.GREEN_CRT -> ColorScheme(
            primary = NeonGreenPrimary,
            primaryDim = NeonGreenSecondary,
            primaryContainer = NeonGreenSecondary,
            onPrimary = Black,
            onPrimaryContainer = Black,
            secondary = NeonGreenSecondary,
            secondaryDim = NeonGreenSecondary,
            secondaryContainer = NeonGreenSecondary,
            onSecondary = White,
            onSecondaryContainer = White,
            tertiary = NeonGreenPrimary,
            tertiaryDim = NeonGreenSecondary,
            tertiaryContainer = NeonGreenSecondary,
            onTertiary = Black,
            onTertiaryContainer = Black,
            surfaceContainer = Black,
            onSurface = NeonGreenPrimary,
            onSurfaceVariant = NeonGreenPrimary,
            background = Black,
            onBackground = NeonGreenPrimary,
            error = NeonGreenError,
            onError = Black,
            outline = NeonGreenSecondary,
            outlineVariant = NeonGreenSecondary,
        )
        RadrColorTheme.VECTOR -> ColorScheme(
             primary = NeonBluePrimary,
            primaryDim = NeonBlueSecondary,
            primaryContainer = NeonBlueSecondary,
            onPrimary = Black,
            onPrimaryContainer = Black,
            secondary = NeonBlueSecondary,
            secondaryDim = NeonBlueSecondary,
            secondaryContainer = NeonBlueSecondary,
            onSecondary = White,
            onSecondaryContainer = White,
            tertiary = NeonBluePrimary,
            tertiaryDim = NeonBlueSecondary,
            tertiaryContainer = NeonBlueSecondary,
            onTertiary = Black,
            onTertiaryContainer = Black,
            surfaceContainer = Black,
            onSurface = NeonBluePrimary,
            onSurfaceVariant = NeonBluePrimary,
            background = Black,
            onBackground = NeonBluePrimary,
            error = NeonBlueError,
            onError = Black,
            outline = NeonBlueSecondary,
            outlineVariant = NeonBlueSecondary,
        )
        RadrColorTheme.RACE_TRACK -> ColorScheme(
             primary = NeonOrangePrimary,
            primaryDim = NeonOrangeSecondary,
            primaryContainer = NeonOrangeSecondary,
            onPrimary = Black,
            onPrimaryContainer = Black,
            secondary = NeonOrangeSecondary,
            secondaryDim = NeonOrangeSecondary,
            secondaryContainer = NeonOrangeSecondary,
            onSecondary = White,
            onSecondaryContainer = White,
            tertiary = NeonOrangePrimary,
            tertiaryDim = NeonOrangeSecondary,
            tertiaryContainer = NeonOrangeSecondary,
            onTertiary = Black,
            onTertiaryContainer = Black,
            surfaceContainer = Black,
            onSurface = NeonOrangePrimary,
            onSurfaceVariant = NeonOrangePrimary,
            background = Black,
            onBackground = NeonOrangePrimary,
            error = NeonOrangeError,
            onError = Black,
            outline = NeonOrangeSecondary,
            outlineVariant = NeonOrangeSecondary,
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}