# presentation

## Overview
Provides the Wear OS launcher activity and the Compose for Wear OS HUD for the Radr watch. It renders `WatchSidecarRuntime.store.uiState` as a chase radar or turn-only HUD, handles ambient mode, and sends theme, HUD style, and stop commands back to the phone.

## Interface
- `[MainActivity.kt:MainActivity]` - Public `ComponentActivity` launcher that advertises the watch capability, loads persisted settings, and sets the content to the HUD root inside a `LocalAmbientModeManager` provider.
- `[WatchHudApp.kt:WatchHudApp]` - Public `@Composable` taking `state: WatchHudUiState`, `isAmbient`, `isRound`, and `actions: WatchHudActions`; wraps `RadrWearTheme` and `AppScaffold` and switches between the HUD screen and a ride controls list (next theme, HUD style, end ride), with an end-navigation `AlertDialog`.
- `[WatchHudApp.kt:WatchHudActions]` - Callback holder with `onNextTheme`, `onCycleHudStyle`, and `onConfirmStop(sessionId)`.
- `[WatchHudApp.kt:nextThemeIndex]` - Index of the theme after `state.themeKey` in `state.themeChoices` (wrapping), or `-1` when there are no choices.
- `[HudFormatters.kt:HudFormatters]` - Watch label formatting for maneuvers, distance, speed, ETA, the telemetry line, HUD style and profile names, plus `nextHudStyle` cycling 3D -> 2D -> Turn HUD -> 3D.
- `[ManeuverArrowIcon.kt:ManeuverArrowIcon]` - Vector maneuver arrow with a thick stroke when interactive and a thin wireframe in ambient.
- `[WatchHudPreviews.kt:ChaseRadar3dPreview]` and sibling previews - `@WearPreviewDevices` previews for 3D, 2D, square, turn-only, ambient, stale, and idle HUDs, built on a synthetic block-grid corridor.
- `radar` (no README) - `ChaseRadarCanvas` heading-up vector minimap and `RadarPose`; `HudOverlays.kt` with `PerimeterProgress`, `NorthPip`, `ManeuverPill`, `StatusPill`, `TelemetryPill`, and `HudTone`.
- `theme`: [./theme/README.md](./theme/README.md) - Token-driven Wear Compose Material 3 color scheme, `RadrWearTheme`, and shared colors.

## Invariants
- `[MainActivity.kt:MainActivity]` provides `LocalAmbientModeManager` exactly once at the root; ambient ticks and a 1 s interactive loop both call `WatchSidecarRuntime.store.evaluateFreshness()` so the freshness watchdog runs in both modes.
- `[WatchHudApp.kt:WatchHudApp]` picks the HUD in this order: `IDLE` -> idle card, `ARRIVED` -> arrived card with Done, `clearGuidance` -> signal lost, radar when the HUD style is not `TURN_ONLY` and `state.canDrawRadar` and a `RadarScene` can be built, otherwise the turn-only HUD.
- `[WatchHudApp.kt:WatchHudApp]` only offers ride controls and the stop dialog during an active session with a known `activeSessionId`, never in ambient; the system clock is hidden during an active session because the HUD shows the ETA.
- `[radar/ChaseRadarCanvas.kt:ChaseRadarCanvas]` draws only from Sidecar corridor and route geometry in `RadarScene`; the watch never decodes map tiles. Rider poses arriving at 1 Hz are interpolated over 450 ms when interactive and snapped in ambient.
- Ambient rendering uses only the greyscale `AmbientInk` and `AmbientRoute` colors and hides telemetry, leg progress, and the north pip.

## Side Effects
- `[MainActivity.kt:MainActivity.onCreate]` calls `WatchSidecarRuntime.advertiseWatchCapability` (adds the `radr_watch_v1` local capability) and `loadPersistedSettings` (async DataStore read) before `setContent`.
- HUD actions launch coroutines that send commands to the phone through `WatchSidecarRuntime.sendThemeCommand`, `sendHudStyleCommand`, and `sendStopNavCommand`.

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
