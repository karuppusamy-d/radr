# theme

## Overview
Defines the Wear OS Compose Material 3 theme for the watch HUD. The color scheme is built at runtime from the phone-synced `ThemeTokens`, with greyscale colors in ambient mode and fixed black surfaces for OLED power and burn-in safety. Typography is the Wear Material 3 default.

## Interface
- Colours (`Black`, `White`, the `Ambient*` greys, `WarnAmber`, `DangerRed`, `tokenColor`, `shifted`, `over`) come from `HudColors.kt` in `:core:hud`, which the phone previews share.
- `[Theme.kt:rideHudWearColorScheme]` - Public function returning a Wear Compose Material 3 `ColorScheme` for `tokens: ThemeTokens` and `ambient: Boolean`.
- `[Theme.kt:RideHudWearTheme]` - Public `@Composable` taking `tokens`, `ambient`, and `content: @Composable () -> Unit`; applies `rideHudWearColorScheme` to `MaterialTheme`.

## Invariants
- `[Theme.kt:rideHudWearColorScheme]` uses `tokens.hudAccent` as `primary` (or `AmbientInk` when `ambient`) and derives containers and outlines by compositing the accent over `Black` or `White`; `background` is `Black`, surface containers are fixed near-black greys, tertiary is `WarnAmber`, and error is `DangerRed`.
- `[Theme.kt:RideHudWearTheme]` remembers the scheme by `tokens.hudAccent` and `ambient` only, so edits to other token fields do not rebuild it.
- The `Ambient*` colors are greyscale so low-bit and burn-in protected displays never hold saturated pixels.

## Side Effects
- None

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
