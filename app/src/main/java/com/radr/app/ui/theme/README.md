# theme

## Overview
Defines the Jetpack Compose Material 3 dark neon color palettes, theme enumeration, root `RadrTheme` composable, and typography styles for the Radr Android phone application.

## Interface
- `[Color.kt:Black]`: `Color(0xFF000000)` base black color constant.
- `[Color.kt:White]`: `Color(0xFFFFFFFF)` white foreground color constant.
- `[Color.kt:DarkGray]`: `Color(0xFF121212)` dark gray color constant.
- `[Color.kt:NeonGreenPrimary]`: `Color(0xFF39FF14)` primary neon green accent.
- `[Color.kt:NeonGreenSecondary]`: `Color(0xFF208F0B)` secondary neon green accent.
- `[Color.kt:NeonGreenError]`: `Color(0xFFFF3300)` neon green palette error color.
- `[Color.kt:NeonBluePrimary]`: `Color(0xFF00FFFF)` primary neon blue accent.
- `[Color.kt:NeonBlueSecondary]`: `Color(0xFF008F8F)` secondary neon blue accent.
- `[Color.kt:NeonBlueError]`: `Color(0xFFFF0033)` neon blue palette error color.
- `[Color.kt:NeonOrangePrimary]`: `Color(0xFFFF9900)` primary neon orange accent.
- `[Color.kt:NeonOrangeSecondary]`: `Color(0xFFCC7A00)` secondary neon orange accent.
- `[Color.kt:NeonOrangeError]`: `Color(0xFFFF0000)` neon orange palette error color.
- `[Theme.kt:RadrColorTheme]`: Public enum class with values `GREEN_CRT`, `VECTOR`, and `RACE_TRACK`.
- `[Theme.kt:RadrTheme]`: Public `@Composable` wrapper accepting `themeStyle: RadrColorTheme = RadrColorTheme.GREEN_CRT` and `content: @Composable () -> Unit`.
- `[Type.kt:Typography]`: Material 3 `Typography` instance defining `bodyLarge`, `titleLarge`, and `labelSmall` text styles.

## Invariants
- `[Theme.kt:RadrTheme]`: Every `RadrColorTheme` variant constructs a `darkColorScheme` with `background = Black`, `surface = Black`, `onPrimary = Black`, and `onSecondary = White` (`[Color.kt:Black]`, `[Color.kt:White]`).
- `[Theme.kt:RadrTheme]`: Outside Compose edit mode (`!view.isInEditMode`), `LocalView.current.context` is cast directly to `android.app.Activity`, so `RadrTheme` must be hosted inside an `Activity` context.
- `[Theme.kt:RadrTheme]`: Default `themeStyle` parameter is `RadrColorTheme.GREEN_CRT`.

## Side Effects
- `[Theme.kt:RadrTheme]`: When `!view.isInEditMode`, registers a Compose `SideEffect` that sets `window.statusBarColor` to `colorScheme.background.toArgb()` and sets `WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false` on the host `Activity` window.

## Verification
- Run: `./gradlew :app:testDebugUnitTest`
