# app

## Overview
Root application package for the Wear OS module (`com.radr.app`). `DataLayerListenerService` receives Radr Sidecar traffic from the phone and hands it to the process-wide `sidecar.WatchSidecarRuntime`; `radar` holds the pure chase radar math, and `presentation` renders the watch HUD.

## Interface
- `[DataLayerListenerService.kt:DataLayerListenerService]` - Public `WearableListenerService` subclass forwarding Sidecar Data Layer events to `WatchSidecarRuntime`.
- `[DataLayerListenerService.kt:DataLayerListenerService.onMessageReceived]` - Passes messages whose path starts with `SidecarPaths.PREFIX` (`/radr/v1/`) to `WatchSidecarRuntime.handleMessage` with a copy of the payload bytes.
- `[DataLayerListenerService.kt:DataLayerListenerService.onDataChanged]` - For `DataEvent.TYPE_CHANGED` items under `SidecarPaths.PREFIX`, reads the JSON string at `SidecarConstants.DATA_KEY_PAYLOAD` (`"payload"`) and passes each `(path, json)` to `WatchSidecarRuntime.handleDataPayload`.
- `[DataLayerListenerService.kt:DataLayerListenerService.onCapabilityChanged]` - Reports phone reachability to `WatchSidecarRuntime.onPhoneCapabilityUpdated` when the capability is `SidecarCapabilities.PHONE` (`radr_phone_v1`).
- `presentation`: [./presentation/README.md](./presentation/README.md) - Watch `MainActivity`, `WatchHudApp` HUD, chase radar canvas and overlays, previews, and theme.
- `radar` (no README) - Pure radar math: `RadarScene` (route and corridor in one local metric frame), `ChaseCamera` (heading-up 2D/3D projection with speed-based lookahead), `RadarHudMath`, and `RadarBuildingProjector`.
- `sidecar` (no README) - `WatchSidecarRuntime` state hub, `WatchSidecarStore` reducer producing `WatchHudUiState`, `WatchNavigationService` ongoing-activity foreground service, `WatchPreferencesRepository`, and `WatchHapticsController`.

## Invariants
- `[DataLayerListenerService.kt:DataLayerListenerService.onMessageReceived]` and `[DataLayerListenerService.kt:DataLayerListenerService.onDataChanged]` ignore any path outside `SidecarPaths.PREFIX`.
- `[DataLayerListenerService.kt:DataLayerListenerService.onDataChanged]` copies every path and payload string out before dispatching, because the `DataEventBuffer` is released when the callback returns; items without a path or payload key are skipped.

## Side Effects
- All three callbacks mutate process-wide state through `WatchSidecarRuntime`; depending on the path it updates `WatchSidecarStore`, persists settings and theme tokens, plays haptic cues, and starts or stops `WatchNavigationService` to match the session state.

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
