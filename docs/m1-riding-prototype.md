# M1 Riding Prototype

Implemented and verified on 2026-12-19 across `:core:protocol`, `:app`, and `:wear`.

## What Was Built

- **Preferences `DataStore` and Settings Sync (`/ridehud/v1/settings`)**: Added `RideHudPreferencesRepository` (`:app`) and `WatchPreferencesRepository` (`:wear`) persisting theme (`PHOSPHOR`, `WIREFRAME`, `PIT_LANE`), locale-defaulted unit system (`METRIC` / `IMPERIAL`), rider profile (`MOTORCYCLE` / `BICYCLE`), haptic toggle, and active offline `.pmtiles` region filename. Theme, unit, profile, and haptic edits sync immediately over `/ridehud/v1/settings`, and watch-initiated `SET_THEME` commands persist back to phone `DataStore`.
- **SAF Atomic `.pmtiles` Region Manager**: Added `OfflineRegionStore` supporting Android Storage Access Framework (`OpenDocument`) imports, PMTiles v3 magic-header validation (`"PMTiles\u0003"`), atomic `.part` -> `fsync` -> rename into `filesDir/maps/`, installed region listing with file sizes, active region selection reconciled against disk, and deletion.
- **Valhalla Routing (`motorcycle` / `bicycle`), Pin-Drop Preview, and Route Persistence**: Added `RoutingProvider`, `ValhallaRouteCodec` (Valhalla `/route/v1` request builder, precision-6 polyline decoder, and maneuver code mapper), and `StadiaValhallaRoutingProvider` (reading optional `STADIA_MAPS_API_KEY` from git-ignored `local.properties` via `BuildConfig`, with an explicit local corridor preview fallback when no key is set). Added long-press pin-drop + GeoJSON route/pin overlays in `MapLibreHudView`, plus atomic `ActiveRouteStore` persistence (`filesDir/active_route.json`) for offline continuation, cold-restart recovery banners, and clean teardown on arrival or location permission revocation (Gate G10).
- **Wear OS Glanceable Maneuver-Arrow HUD, Local Interpolation, and Directional Haptics**: Added pure-Compose `ManeuverArrowIcon` (thick neon vector arrows interactively; burn-in-safe thin wireframe strokes in `AmbientLifecycleObserver` ambient mode), smooth watch-local speed-based distance interpolation while `LIVE` (frozen immediately on `DELAYED` / `STALE` / `DISCONNECTED`), `METRIC` (`m`/`km`, `km/h`) and `IMPERIAL` (`ft`/`mi`, `mph`) formatting with ETA, and distinct directional vibration waveforms in `WatchHapticsController` (`LEFT` vs `RIGHT` vs `UTURN`/`ROUNDABOUT` vs `OFF_ROUTE` vs `ARRIVED`).

## Verification Results

- **Unit tests**: `:core:protocol:test`, `:app:testDebugUnitTest`, and `:wear:testDebugUnitTest` pass, including `OfflineRegionStoreTest`, `ValhallaAndPersistenceTest`, `NavigationEngineTest`, `NavigationSessionCoordinatorTest`, and `WatchSidecarStoreTest` (live distance interpolation, delayed freeze, directional haptic patterns, Gate G6 reconnect convergence).
- **Static analysis and release builds**: `:app:lintDebug`, `:wear:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease` (R8), `:wear:assembleDebug`, `:wear:assembleRelease` (R8), and `.agents/hooks/check-prose.mjs` all pass.
- **Paired emulator walkthrough**: Verified on `Pixel_10` (API 37, 16 KB page size) + `Wear_OS_Large_Round` (API 37) with offline Chennai `.pmtiles`, long-press pin-drop route preview, live Sidecar replay, watch maneuver-arrow interactive and ambient HUDs, and bidirectional `THEME` / `STOP` commands.

## Remaining Real-Hardware Gates

Real paired phone + Wear OS hardware validation remains open for Gates G7, G8, and field G9/G10 checks (physical ambient vibration feel, real BLE latency/dropouts, and 30-60 minute battery drain).
