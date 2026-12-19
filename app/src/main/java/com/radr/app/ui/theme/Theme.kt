package com.radr.app.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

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
        RadrColorTheme.GREEN_CRT -> darkColorScheme(
            primary = NeonGreenPrimary,
            secondary = NeonGreenSecondary,
            background = Black,
            surface = Black,
            onPrimary = Black,
            onSecondary = White,
            onBackground = NeonGreenPrimary,
            onSurface = NeonGreenPrimary,
            error = NeonGreenError
        )
        RadrColorTheme.VECTOR -> darkColorScheme(
            primary = NeonBluePrimary,
            secondary = NeonBlueSecondary,
            background = Black,
            surface = Black,
            onPrimary = Black,
            onSecondary = White,
            onBackground = NeonBluePrimary,
            onSurface = NeonBluePrimary,
            error = NeonBlueError
        )
        RadrColorTheme.RACE_TRACK -> darkColorScheme(
            primary = NeonOrangePrimary,
            secondary = NeonOrangeSecondary,
            background = Black,
            surface = Black,
            onPrimary = Black,
            onSecondary = White,
            onBackground = NeonOrangePrimary,
            onSurface = NeonOrangePrimary,
            error = NeonOrangeError
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
