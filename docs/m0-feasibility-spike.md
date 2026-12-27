# M0 Feasibility Spike

Implemented and verified on 2026-12-19 across `:core:protocol`, `:app`, and `:wear`.

## What Was Built

- **`:core:protocol`** (pure Kotlin/JVM library, zero Android or GMS dependencies): Sidecar v1 paths/capabilities (`SidecarPaths`, `SidecarCapabilities`, `SidecarConstants`), forward-compatible enum serializers (`UNKNOWN` fallback), versioned compact JSON wire payloads (`NavTickPayload`, `RouteMetadataPayload`, `SessionStatePayload`, `SettingsPayload`, `WatchCommandPayload`, `CommandAckPayload`, `SyncSnapshotPayload`), monotonic `SidecarOrderingGuard`, watch-local monotonic `WatchFreshnessEvaluator`, `HapticCueDeduplicator`, and `SpeedAwareHapticPolicy` for `MOTORCYCLE` and `BICYCLE` profiles.
- **`:app` (Phone)**: Upgraded `compose-bom` to `2026.12.00`, enabled core library desugaring (`desugar_jdk_libs:2.1.5`), raised `minSdk` to `25` (required by `com.stadiamaps.ferrostar:core:0.61.0`), added `FerrostarNavigationEngine` behind narrow `NavigationEngine` / `LocationProvider` interfaces, added deterministic `ReplayLocationProvider` + `ReplayNavigationEngine` (motorcycle and bicycle fixtures), built `OfflineMapStyleBuilder` (`pmtiles://file://` OLED `#000000` neon style with zero network URLs and OSM attribution) + `MapLibreHudView`, added `NavigationSessionCoordinator` (2.5s heartbeat, maneuver-only `nav_snapshot`, idempotent watch commands), `WearablePhoneSidecarTransport`, `NavigationService` (`foregroundServiceType="location"`), and `res/values/wear.xml` (`ridehud_phone_v1`).
- **`:wear` (Watch)**: Updated manifest to `standalone = false`, added `res/values/wear.xml` (`ridehud_watch_v1`), `VIBRATE` + `FOREGROUND_SERVICE_DATA_SYNC` + `POST_NOTIFICATIONS`, `/ridehud/v1/` `DataLayerListenerService` (freezing `DataEventBuffer` on callback thread), `WatchSidecarStore` (monotonic freshness watchdog + Gate G6 ordering guard), `WatchHapticsController`, `WatchNavigationService` (`OngoingActivity` + live listeners + 1s watchdog), and `MainActivity` (`AmbientLifecycleObserver` interactive neon HUD + burn-in-safe ambient HUD).

## Gate G1 Verification Results

- **Dependency resolution**: `org.maplibre.gl:android-sdk:13.8.0` and `com.stadiamaps.ferrostar:core:0.61.0` resolve cleanly with zero MapLibre version conflicts and explicit `okhttp:5.3.2`.
- **Unit tests**: `:core:protocol:test`, `:app:testDebugUnitTest`, and `:wear:testDebugUnitTest` all pass (golden JSON compatibility, unknown-enum fallback, ordering guard, monotonic freshness, speed-aware haptics, Ferrostar mappers, offline motorcycle/bicycle replay progression, heartbeat cadence, idempotent watch commands, Gate G6 disconnect/reroute/stop/reconnect convergence).
- **Debug and R8-minified release builds**: `:app:assembleDebug`, `:app:assembleRelease`, `:wear:assembleDebug`, and `:wear:assembleRelease` succeed cleanly with `isMinifyEnabled = true` and `isShrinkResources = true`.
- **Native ABIs and 16 KB page alignment**: `:app` packages `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64` (legacy JNA `armeabi`/`mips` stripped). All four APKs pass `zipalign -c -P 16`, and all `arm64-v8a` and `x86_64` `.so` libraries (`libferrostar.so`, `libmaplibre.so`, `libjnidispatch.so`, `libdatastore_shared_counter.so`, `libandroidx.graphics.path.so`) have `0x4000` (16 KB) ELF `PT_LOAD` alignment.

## Remaining Hardware Verification (Paired Phone + Watch)

No physical phone or Wear OS watch was attached over `adb` during M0 build verification. Run these checks on real paired hardware before advancing to M1:

1. **Gate G2 (Offline PMTiles)**: Copy a regional `.pmtiles` file into `/data/data/net.techbuz.ridehud/files/maps/`, enable airplane mode, launch `:app`, and confirm neon roads and OSM attribution render cleanly.
2. **Gate G4 (Screen-off FGS)**: Grant fine location in `:app`, tap **START REPLAY NAVIGATION**, lock the phone screen, and confirm the persistent notification and watch ticks continue progressing.
3. **Gates G5-G6 (Watch Ambient + Reconnect)**: Confirm `OngoingActivity` chip returns to the HUD, ambient mode dims safely without large filled neon shapes, haptics fire in ambient mode, and disconnecting/reconnecting converges cleanly without flashing obsolete turns.
