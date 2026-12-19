# presentation

## Overview
Provides the Wear OS launcher activity and the Compose for Wear OS HUD for the Radr watch. It renders `WatchSidecarRuntime.store.uiState` as a chase radar or turn-only HUD, handles ambient mode, and sends theme, HUD style, and stop commands back to the phone.

## Interface
- `[MainActivity.kt:MainActivity]` - Public `singleTask` `ComponentActivity` launcher that installs the splash screen, persists `POST_NOTIFICATIONS` prompt state on API 33+ (auto-prompting only when idle and routing permanent denials to App Settings), refreshes notification grant state in `onResume`, triggers a single unified `WatchNavigationService.ensureStarted` path in `RadrWearRoot`, requests sync in `onStart`, advertises the watch capability, loads persisted settings, and sets the content to the HUD root inside a single `LocalAmbientModeManager` provider.
- `[WatchAmbientMode.kt:usePlatformAmbientModeManager]`, `[WatchAmbientMode.kt:isPlatformAmbientManagerAvailable]`, and `[WatchAmbientMode.kt:LegacyAmbientModeManager]` - Selects `rememberAmbientModeManager()` on API 36+ (Wear OS 6+) only when `wear-sdk` exposes `AmbientManager`, and adapts `AmbientLifecycleObserver` to `AmbientModeManager` otherwise.
- `[WatchHudApp.kt:WatchHudApp]` - Public `@Composable` taking `state: WatchHudUiState`, `isAmbient`, `isRound`, `actions: WatchHudActions`, and optional `notificationsGranted: Boolean = true`; wraps `RadrWearTheme` and `AppScaffold` (with `Modifier.keepScreenOn()` gated by `shouldKeepScreenOn` on active interactive sessions only), shows degraded-mode notification warnings and resume status (`WatchServiceDegradedReason`), and switches between the HUD screen and a ride controls list (next theme, HUD style, keep screen on switch, notification enable row when denied, end ride), with an end-navigation `AlertDialog`.
- `[WatchHudApp.kt:WatchHudActions]` - Callback holder with `onNextTheme`, `onCycleHudStyle`, `onToggleKeepScreenOn(enabled)`, `onConfirmStop(sessionId)`, `onEnableNotifications`, and `onResumeService`.
- `[WatchHudApp.kt:nextThemeIndex]` - Index of the theme after `state.themeKey` in `state.themeChoices` (wrapping), or `-1` when there are no choices.
- `[HudFormatters.kt:HudFormatters]` - Watch label formatting for maneuvers, distance, speed, ETA, the telemetry line, HUD style and profile names, plus `nextHudStyle` cycling 3D -> 2D -> Turn HUD -> 3D.
- `[ManeuverArrowIcon.kt:ManeuverArrowIcon]` - Vector maneuver arrow with a thick stroke when interactive and a thin wireframe in ambient.
- `[WatchHudPreviews.kt:ChaseRadar3dPreview]` and sibling previews - `@WearPreviewDevices` previews for 3D, 2D, square, turn-only, ambient, stale, and idle HUDs, built on a synthetic block-grid corridor.
- `radar` (no README) - `ChaseRadarCanvas` heading-up vector minimap and `RadarPose`; `HudOverlays.kt` with `PerimeterProgress`, `NorthPip`, `ManeuverPill`, `StatusPill`, `TelemetryPill`, and `HudTone`.
- `theme`: [./theme/README.md](./theme/README.md) - Token-driven Wear Compose Material 3 color scheme, `RadrWearTheme`, and shared colors.

## Invariants
- `[MainActivity.kt:MainActivity]` provides `LocalAmbientModeManager` exactly once at the root (using `rememberAmbientModeManager()` on API 36+ when `wear-sdk` `AmbientManager` is available, and `LegacyAmbientModeManager` + `AmbientLifecycleObserver` registered before `setContent` otherwise); ambient ticks and a 1 s interactive loop both call `WatchSidecarRuntime.store.evaluateFreshness()` so the freshness watchdog runs in both modes.
- `[WatchHudApp.kt:WatchHudApp]` applies `Modifier.keepScreenOn()` via `shouldKeepScreenOn` only when `state.keepScreenOn && state.sessionState.isActiveSession() && !isAmbient` so active interactive rides stay awake while idle/arrived screens sleep and ambient mode is not fought.
- `[WatchHudApp.kt:WatchHudApp]` picks the HUD in this order: `IDLE` -> idle card, `ARRIVED` -> arrived card with Done, `clearGuidance` -> signal lost, radar when the HUD style is not `TURN_ONLY` and `state.canDrawRadar` and a `RadarScene` can be built, otherwise the turn-only HUD.
- `[WatchHudApp.kt:WatchHudApp]` only offers ride controls and the stop dialog during an active session with a known `activeSessionId`, never in ambient; the system clock is hidden during an active session because the HUD shows the ETA.
- `[radar/ChaseRadarCanvas.kt:ChaseRadarCanvas]` draws only from Sidecar corridor and route geometry in `RadarScene`; the watch never decodes map tiles. Rider poses arriving at 1 Hz are interpolated over 450 ms when interactive and snapped in ambient.
- Ambient rendering uses only the greyscale `AmbientInk` and `AmbientRoute` colors and hides telemetry, leg progress, and the north pip.

## Side Effects
- `[MainActivity.kt:MainActivity.onCreate]` calls `WatchSidecarRuntime.advertiseWatchCapability` (adds the `radr_watch_v1` local capability) and `loadPersistedSettings` (async DataStore read) before `setContent`.
- HUD actions launch coroutines that send commands to the phone through `WatchSidecarRuntime.sendThemeCommand`, `sendHudStyleCommand`, and `sendStopNavCommand`, and persist `keepScreenOn` locally via `WatchSidecarRuntime.setKeepScreenOn`.

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
