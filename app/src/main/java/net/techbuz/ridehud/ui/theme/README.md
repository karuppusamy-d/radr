# theme

## Overview
Defines the Jetpack Compose Material 3 theme for the RideHud phone app: light and dark color schemes for each `AppSeed` accent, extended warn and map scrim colors that M3 does not provide, and the shared `Typography`.

## Interface
- `[RideHudAppTheme.kt:RideHudAppTheme]`: Public `@Composable` taking `dark: Boolean`, `seed: AppSeed`, and `content: @Composable () -> Unit`; applies `rideHudColorScheme(dark, seed)` and `Typography` to `MaterialTheme` and provides `LocalRideHudColors`.
- `[RideHudAppTheme.kt:rideHudColorScheme]`: Public pure function returning a full `darkColorScheme` or `lightColorScheme` for `dark` and `seed` (`EMERALD`, `CYAN`, `AMBER`, `VIOLET`).
- `[RideHudAppTheme.kt:RideHudExtendedColors]`: `@Immutable` data class with `warn`, `onWarn`, `warnContainer`, `onWarnContainer`, and `mapScrim`; the warn tones color the GPS-lost navigation banner and the queued `SyncBadge` in both modes.
- `[RideHudAppTheme.kt:LocalRideHudColors]`: `staticCompositionLocalOf` holding `RideHudExtendedColors`, defaulting to the dark values.
- `[Type.kt:Typography]`: Material 3 `Typography` instance overriding `bodyLarge`, `titleLarge`, and `labelSmall` with `FontFamily.Default`.

## Invariants
- `[RideHudAppTheme.kt:rideHudColorScheme]`: Only the primary and secondary role tones vary by seed (values transcribed from the approved prototype); neutrals, the amber tertiary, and error colors are fixed per mode, and `inversePrimary` uses the opposite mode's seed primary.
- `[RideHudAppTheme.kt:RideHudAppTheme]`: Never reads system dark mode or dynamic color; callers pass `dark` explicitly (`MainActivity` passes `settings.darkTheme`). The scheme is remembered per `(dark, seed)` and the extended colors per `dark`.

## Side Effects
- None. System bar styling lives in `MainActivity`, not in the theme.

## Verification
- Run: `./gradlew :app:testDebugUnitTest`
