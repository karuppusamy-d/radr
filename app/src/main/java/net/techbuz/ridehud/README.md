# ridehud

## Overview
Root package of the Android phone app: `RideHudApplication` owns the process-wide `AppContainer`, and `MainActivity` hosts the Material 3 `RideHudApp` UI from `ui`. Data, map rendering, the navigation foreground service, and watch Sidecar publishing live in the subpackages listed below.

## Interface
- `[RideHudApplication.kt:RideHudApplication]`: `Application` subclass (manifest `android:name=".RideHudApplication"`) exposing a lazily built `container: AppContainer`.
- `[RideHudApplication.kt:appContainer]`: `Context.appContainer` extension returning the shared `AppContainer` from `applicationContext as RideHudApplication`.
- `[MainActivity.kt:MainActivity]`: `ComponentActivity` entry point that obtains `RideHudAppViewModel` and `LibraryViewModel` via `viewModels()` and renders `RideHudAppTheme(dark = settings.darkTheme, seed = settings.seed) { RideHudApp(...) }`.
- ui: [./ui/README.md](./ui/README.md) - Material 3 phone UI: `RideHudApp` scaffold and tabs, view models, formatters, screens, and `RideHudAppTheme`.
- data (no README) - Repositories and codecs: `account` (local-first account and sync scopes), `gpx` (GPX parse and ride export), `group` (group ride keys, encrypted formats and storage, not used yet), `map` (installed `.pmtiles` regions), `map/corridor` (watch radar corridor extraction from PMTiles), `map/pmtiles` (PMTiles v3 reader and MVT decoder), `map/routing` (on-device road graph, A* router and turn instructions from PMTiles), `map/search` (offline place search over PMTiles), `navigation` (Ferrostar and replay engines, route progress tracking, Stadia Valhalla routing, Pelias search, online-then-offline fallbacks, active route persistence), `pins` (saved pins), `ridelog` (ride log and recorder), `settings` (DataStore settings, map layer models, Theme Studio).
- di (no README) - `AppContainer`, the manual DI root shared by the activity, view models, and `NavigationService`.
- domain (no README) - Platform-free navigation models, `RoutingProvider`, `Geocoder`, `NavigationEngine`, and `LocationProvider` contracts, and `RiderSafetyPolicy`.
- map (no README) - `MapLibreHudView` composable, offline style JSON builder, token-to-paint mapping, and live style updates for Theme Studio edits.
- navigation (no README) - `NavigationService` location foreground service with off-route rerouting, `NavigationSessionCoordinator`, and opt-in voice guidance.
- sidecar (no README) - Phone side of the watch link: `PhoneSidecarTransport`, `WearablePhoneSidecarTransport` (Wearable Data Layer), and `SidecarStatePublisher`.

## Invariants
- `[RideHudApplication.kt:appContainer]`: Assumes the application class is `RideHudApplication`; there is exactly one `AppContainer` per process, shared by the UI and the foreground service.
- `[MainActivity.kt:MainActivity]`: System bars are transparent, and their icon style follows the in-app `settings.darkTheme` choice rather than the system dark mode.

## Side Effects
- `[RideHudApplication.kt:RideHudApplication]`: `onCreate` calls `container.statePublisher.start()`, so settings and Theme Studio tokens are mirrored to the watch from process start, ride or no ride.
- `[MainActivity.kt:MainActivity]`: Calls `enableEdgeToEdge` with transparent `SystemBarStyle.dark` bars in `onCreate`, then re-applies `SystemBarStyle.dark` or `SystemBarStyle.light` from a `DisposableEffect` keyed on `settings.darkTheme`.

## Verification
- Run: `./gradlew :app:testDebugUnitTest`
