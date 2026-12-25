# theme

## Overview
Defines the Wear OS Compose Material 3 theme for the watch HUD. The color scheme is built at runtime from the phone-synced `ThemeTokens`, with greyscale colors in ambient mode and fixed black surfaces for OLED power and burn-in safety. Typography is the Wear Material 3 default.

## Interface
- `[Color.kt:Black]`, `[Color.kt:White]` - Base neutral `Color` constants (`0xFF000000`, `0xFFFFFFFF`).
- `[Color.kt:AmbientInk]`, `[Color.kt:AmbientRoute]`, `[Color.kt:AmbientRoad]`, `[Color.kt:AmbientTrack]` - Greyscale ambient ink (`0xFFA6A6A6`), route and next turn (`0xFFD9D9D9`), side roads (`0xFF7A7A7A`) and progress track (`0xFF4D4D4D`).
- `[Color.kt:WarnAmber]`, `[Color.kt:DangerRed]` - Warning (`0xFFFFB77C`) and danger (`0xFFFF5A4F`) tones.
- `[Color.kt:tokenColor]` - Converts a theme token hex string and optional alpha to `Color` via `SidecarColors.toArgb`.
- `[Color.kt:shifted]` - `Color.shifted(step)` lightens (positive) or darkens (negative) RGB by a fixed 0..255 step, matching the prototype's `adjustHex`.
- `[Color.kt:over]` - `Color.over(background, alpha)` composites the color at `alpha` over `background`.
- `[Theme.kt:radrWearColorScheme]` - Public function returning a Wear Compose Material 3 `ColorScheme` for `tokens: ThemeTokens` and `ambient: Boolean`.
- `[Theme.kt:RadrWearTheme]` - Public `@Composable` taking `tokens`, `ambient`, and `content: @Composable () -> Unit`; applies `radrWearColorScheme` to `MaterialTheme`.

## Invariants
- `[Theme.kt:radrWearColorScheme]` uses `tokens.hudAccent` as `primary` (or `AmbientInk` when `ambient`) and derives containers and outlines by compositing the accent over `Black` or `White`; `background` is `Black`, surface containers are fixed near-black greys, tertiary is `WarnAmber`, and error is `DangerRed`.
- `[Theme.kt:RadrWearTheme]` remembers the scheme by `tokens.hudAccent` and `ambient` only, so edits to other token fields do not rebuild it.
- The `Ambient*` colors are greyscale so low-bit and burn-in protected displays never hold saturated pixels.

## Side Effects
- None

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
