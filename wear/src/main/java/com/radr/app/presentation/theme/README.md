# theme

## Overview
Defines the Wear OS Compose Material 3 color palettes, selectable neon theme styles, typography scale, and `RadrTheme` wrapper for the watch presentation layer.

## Interface
- `[Color.kt:Black]`, `[Color.kt:White]`, `[Color.kt:DarkGray]` - Base neutral `Color` constants (`0xFF000000`, `0xFFFFFFFF`, `0xFF121212`).
- `[Color.kt:NeonGreenPrimary]`, `[Color.kt:NeonGreenSecondary]`, `[Color.kt:NeonGreenError]` - Neon green palette `Color` constants.
- `[Color.kt:NeonBluePrimary]`, `[Color.kt:NeonBlueSecondary]`, `[Color.kt:NeonBlueError]` - Neon blue palette `Color` constants.
- `[Color.kt:NeonOrangePrimary]`, `[Color.kt:NeonOrangeSecondary]`, `[Color.kt:NeonOrangeError]` - Neon orange palette `Color` constants.
- `[Theme.kt:RadrColorTheme]` - Public enum selecting active palette (`GREEN_CRT`, `VECTOR`, `RACE_TRACK`).
- `[Theme.kt:RadrTheme]` - Public `@Composable` theme wrapper accepting `themeStyle: RadrColorTheme = RadrColorTheme.GREEN_CRT` and `content: @Composable () -> Unit`.
- `[Type.kt:Typography]` - Public Wear Compose Material 3 `Typography` instance defining `bodyLarge`, `titleLarge`, and `labelSmall` text styles.

## Invariants
- `[Theme.kt:RadrTheme]` defaults `themeStyle` to `RadrColorTheme.GREEN_CRT` and maps every `RadrColorTheme` enum entry exhaustively to a Wear Compose Material 3 `ColorScheme`.
- `[Theme.kt:RadrTheme]` sets `background` and `surfaceContainer` to `Black` (`[Color.kt:Black]`) across all three `RadrColorTheme` variants and applies `[Type.kt:Typography]` to `MaterialTheme`.

## Side Effects
- None

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
