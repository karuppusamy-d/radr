# RideHud System Architecture

Status: Approved baseline (2026-12-19, validated via multi-model council review).

## 1. Platform Decision: Native Kotlin and Jetpack Compose

RideHud stays 100% native Kotlin and Jetpack Compose across `:app` (Android phone) and `:wear` (Wear OS watch) for v1. Flutter is excluded from v1 scope.

- **Rationale**: Both Gradle modules (`:app` and `:wear`), MapLibre Native Android (`13.8.0`), Ferrostar Android (`com.stadiamaps.ferrostar`), Android `location` Foreground Services, Play Services Wearable Data Layer (`19.0.0`), and Wear OS `OngoingActivity` / `AmbientLifecycleObserver` are native Android/Kotlin APIs. Adding a Flutter bridge would add build, rendering, and lifecycle complexity with no v1 benefit.
- **Impact**: Treat Flutter SDK setup tasks as retired for RideHud v1. Retain existing agent skill files only as generic workspace tooling unless explicitly removed later.

## 2. Module Topology

| Module | Type | Responsibility | Allowed Dependencies |
|---|---|---|---|
| `:core:protocol` | Pure Kotlin/JVM library | Sidecar wire DTOs, `protocolVersion`, Data Layer path and capability constants, `ThemeId`, `RiderProfile`, `WatchHudStyle`, maneuver enums, theme token catalog (`ThemeCatalog`), route and corridor geometry codecs (`SidecarPolyline`, `SidecarGeometry`), `kotlinx.serialization` JSON codec, golden compatibility tests | Kotlin stdlib, `kotlinx.serialization.json`, JUnit (no Android, Compose, GMS, or Ferrostar) |
| `:core:hud` | Android library (Compose) | Watch HUD drawing shared by the watch and the phone's theme previews: Chase Radar canvas and camera, turn arrow, edge progress, HUD colours, the sample ride and cached pictures ([theme-previews.md](theme-previews.md)) | `:core:protocol`, Compose UI and Foundation |
| `:app` | Android phone app (`net.techbuz.ridehud`) | Material 3 phone UI (Explore, Saved, Studio, Settings), offline MapLibre/PMTiles rendering with theme tokens, Ferrostar + Valhalla routing adapter, Pelias geocoder adapter, on-device PMTiles road router and place search as the offline fallback, `NavigationService` foreground service with off-route rerouting, SAF `.pmtiles` manager, PMTiles corridor extraction for the watch, saved pins, ride log and GPX, local-first account, `DataStore` preferences, Sidecar publisher | `:core:protocol`, `:core:hud`, Compose M3, MapLibre Native, Ferrostar, `play-services-wearable`, `play-services-location`, `datastore-preferences` |
| `:wear` | Wear OS companion app (`net.techbuz.ridehud`) | `OngoingActivity` + watch foreground service, `AmbientLifecycleObserver` OLED HUD (Chase Radar 2D/3D canvas and Turn-Only), service-driven haptics, Sidecar receiver + freshness watchdog | `:core:protocol`, `:core:hud`, Wear Compose M3, `androidx.wear.ongoing`, `play-services-wearable`, `datastore-preferences` |

Both `:app` and `:wear` must keep identical `applicationId = "net.techbuz.ridehud"` and matching signing certificates (debug and release) for Wearable Data Layer pairing.

## 3. Layered Architecture and State Management

Both `:app` and `:wear` follow Presentation -> Domain -> Data:

- **Presentation**: Stateless Jetpack Compose / Wear Compose screens driven by immutable `StateFlow` UI state data classes, with mobile and round/square Wear OS previews. The phone uses a Material 3 `Scaffold` with a 4-tab `NavigationBar` and `enableEdgeToEdge()` system bars styled per the Dark or Light app theme ([RideHudAppTheme.kt](../app/src/main/java/net/techbuz/ridehud/ui/theme/RideHudAppTheme.kt)); see [m3-hud-prototype-implementation.md](m3-hud-prototype-implementation.md).
- **Domain**: Pure Kotlin use cases, navigation session state machine, speed-aware haptic cue scheduler, and narrow interfaces (`RoutingProvider`, `Geocoder`, `LocationProvider`, `RegionStore`, `SidecarTransport`). Wrap Ferrostar behind a thin `NavigationEngine` adapter so the app is not tightly coupled to pre-1.0 Ferrostar types.
- **Data**: Concrete adapters for Ferrostar, Stadia Maps Valhalla/Pelias, an on-device router and place search over the installed `.pmtiles` (`PmtilesRoutingProvider`, `PmtilesPlaceSearch`) used when Stadia has no key or fails ([offline-routing-and-search.md](offline-routing-and-search.md)), `FusedLocationProviderClient` (plus a deterministic GPS replay `LocationProvider` for tests), SAF `.pmtiles` file store, a PMTiles/MVT reader that extracts the watch corridor, Preferences `DataStore` (theme, Theme Studio custom themes, map layers, units, rider profile, haptic/TTS toggles, installed region metadata reconciled with files on disk), atomic JSON files for saved pins and the ride log, a local-first `AccountRepository` with no backend configured, and Wearable Data Layer clients.
- **Dependency Injection**: Manual constructor injection via an app-scoped container (`AppContainer` / `WearContainer`). Defer Hilt unless module complexity justifies codegen overhead.

## 4. Phone Navigation Lifecycle (`targetSdk` 36)

Because riders pocket the phone while watching the wrist HUD, active navigation is owned by a dedicated `NavigationService`, never by `MainActivity`:

- **Manifest permissions (`:app`)**: Declare `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, and `POST_NOTIFICATIONS`. Do **not** request `ACCESS_BACKGROUND_LOCATION` in v1.
- **Service declaration**: `<service android:name=".navigation.NavigationService" android:exported="false" android:foregroundServiceType="location" />`.
- **Start and stop rules**:
  1. Rider opens `:app`, grants fine location (handle approximate-only explicitly by blocking turn-by-turn start with a clear prompt), and taps Start Navigation while the activity is in the foreground.
  2. `:app` starts `NavigationService` and immediately calls `startForeground()` with a persistent navigation notification and an End ride action, described in [ride-notifications-and-shared-places.md](ride-notifications-and-shared-places.md) (handle denied `POST_NOTIFICATIONS` gracefully without crashing).
  3. `NavigationService` owns `FusedLocationProviderClient` updates, Ferrostar route progression, active route snapshot persistence, phone TTS (if enabled), and Sidecar publishing.
  4. Watch commands (`STOP_NAV`, `SET_THEME`) only control an already-running session; a watch message must never attempt to cold-start a `location` foreground service from the background (blocked on Android 14+).
  5. Stop, arrival, permission revocation, or unrecoverable failure releases location subscriptions, publishes terminal session state to the watch, and stops the service.

## 5. Watch Lifecycle, Ambient Mode, and Haptics (`:wear`)

- **Companion manifest**: Set `com.google.android.wearable.standalone` to `false` (Play Store recognizes `:wear` as a phone companion; note that watches paired to iOS or without the phone app will not install it). Add `android.permission.VIBRATE`, `android.permission.FOREGROUND_SERVICE`, `android.permission.FOREGROUND_SERVICE_DATA_SYNC`, and `POST_NOTIFICATIONS` on Wear OS 4+ / API 33+. Declare `android_wear_capabilities` in `res/values/wear.xml`.
- **Ongoing Activity + Foreground Service**: While a navigation session is active, run a watch foreground service backing an `androidx.wear.ongoing.OngoingActivity` so Wear OS keeps the navigation session alive and lets the rider return directly from the watch face.
- **Ambient Mode**: Implement `AmbientLifecycleObserver` in the watch HUD activity. Interactive mode displays the themed Chase Radar (heading-up vector minimap from the phone's route line and corridor, 2D or 3D perspective) or the Turn-Only HUD with adaptive live updates; ambient mode renders a minimal, burn-in-safe, low-bit wireframe/text HUD without large filled shapes and with conservative freshness handling. Do not assume automatic wake-to-interactive from background Data Layer messages without validating hardware behavior.
- **Service-driven speed-aware haptics**: Trigger vibration cues from the watch service (not UI composables) so haptics remain active in ambient mode. Compute cue timing from time-to-maneuver (starting target ~8s advance cue and ~3s imminent cue, clamped for min/max distances per rider profile) and deduplicate every cue by `(sessionId, routeRevision, maneuverId, cueStage)`. Suppress haptics immediately if state is `STALE`, `DISCONNECTED`, or `GPS_UNAVAILABLE`.

## 6. Map, Ferrostar, and Toolchain Constraints

- **MapLibre + PMTiles**: See [map-stack.md](map-stack.md). Local files live in `context.filesDir/maps/` and load via `pmtiles://file://<absolute path>`. Noto Sans glyphs are bundled under `asset://glyphs/`; the style uses no sprite (pins are circle layers and the rider arrow is a runtime image).
- **Ferrostar integration**: Pin exact pre-1.0 Ferrostar versions in `gradle/libs.versions.toml`. Prefer Ferrostar core + our own MapLibre view (or enforce a single MapLibre Android version via Gradle constraints if using Ferrostar UI / `maplibre-compose`) and verify `./gradlew :app:dependencies`, native `.so` ABIs (`arm64-v8a`, `x86_64`), and 16 KB page alignment (`zipalign -c -P 16`).
- **Toolchain housekeeping**: Upgraded `compose-bom` to `2026.12.00`, enabled core library desugaring (`desugar_jdk_libs:2.1.5`) on `:app`, raised `:app` `minSdk` from 24 to 25 (minimum required by `com.stadiamaps.ferrostar:core:0.61.0`), and filtered `:app` native ABIs to `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64` to drop unused JNA legacy `armeabi`/`mips` binaries ([build-toolchain.md](build-toolchain.md)).
- **Credentials and licensing**: Never commit API keys to git; inject dev Stadia Maps keys via git-ignored `local.properties` / `BuildConfig` for closed beta and add a backend proxy if moving to public launch. Maintain a release attribution checklist covering OSM (`ODbL`), Protomaps extract provenance, bundled fonts/sprites, and Stadia Maps terms (including route caching rights).

## 7. Sidecar Protocol

The full transport, message schema, heartbeat, and freshness contract is defined in [specs/sidecar-protocol.md](specs/sidecar-protocol.md).

## 8. Feasibility Gates (Required Before Full Feature Buildout)

Run hardware gates on a real paired Android phone and Wear OS watch (emulator-only results are insufficient for transport, ambient, and power gates):

| Gate | Pass Condition |
|---|---|
| G1 - Build compatibility | `:app`, `:wear`, and `:core:protocol` build in debug and release (with R8 shrinking) with upgraded `compose-bom`, MapLibre, and Ferrostar; 16 KB alignment passes |
| G2 - Offline renderer | Imported `.pmtiles` file renders OLED neon style with labels, sprites, and OSM attribution in airplane mode |
| G3 - Navigation engine | Replayed GPS progresses through a cached route's maneuvers in airplane mode for both `motorcycle` and `bicycle` route fixtures |
| G4 - Background operation | Phone `NavigationService` continues progressing and publishing updates with screen locked and activity dismissed |
| G5 - Watch lifecycle | Real watch behavior is verified across interactive, ambient (`AmbientLifecycleObserver`), `OngoingActivity`, and screen-off states |
| G6 - Connection recovery | Disconnect watch, reroute twice, stop navigation, reconnect: watch converges to stopped without flashing obsolete maneuvers |
| G7 - Haptic correctness | Speed-aware cues fire accurately in interactive and ambient modes with zero duplicate or stale vibrations |
| G8 - Power | Phone and watch battery drain measured across a representative 30-60 minute ride |
| G9 - Offline failure | Missed turn in airplane mode suspends stale guidance and displays `Off route - waiting for signal` cleanly |
| G10 - Process recovery | Force-stop/process death and permission revocation produce safe, documented recovery without crashes |
