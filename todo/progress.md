# Progress and Pending Tasks

Track deferred, follow-up, or pending tasks here (Rule 12 in `.agents/rules/agent-instructions.md`).

## Open

### M0 - Feasibility Spike
- [x] Upgrade `compose-bom` in `gradle/libs.versions.toml` from `2024.09.00` to `2026.12.00` aligned with Kotlin 2.5.0 and AGP 9.5.3.
- [x] Add pure Kotlin/JVM `:core:protocol` module implementing the Sidecar v1 schema, path/capability constants, `kotlinx.serialization` JSON codec, ordering/freshness/haptic rules, and golden tests. See `docs/specs/sidecar-protocol.md`.
- [x] Integrate Ferrostar (`com.stadiamaps.ferrostar:core:0.61.0`) behind a narrow `NavigationEngine` adapter; verified Gradle dependency resolution against `org.maplibre.gl:android-sdk:13.8.0`, core library desugaring (`2.1.5`), `minSdk 25`, 4-ABI packaging, R8 release builds, and 16 KB ELF + APK alignment (Gate G1). See `docs/m0-feasibility-spike.md`.
- [x] Implement `:app` offline PMTiles OLED style (`OfflineMapStyleBuilder` + `MapLibreHudView`), `NavigationSessionCoordinator` (2.5s heartbeat + idempotent commands), and `NavigationService` (`foregroundServiceType="location"` + deterministic motorcycle/bicycle replay engine).
- [x] Implement `:wear` Sidecar receiver (`standalone = false`, `res/values/wear.xml` capabilities, `MessageClient` + `DataClient` split, `WatchNavigationService` + `OngoingActivity`, `AmbientLifecycleObserver` HUD, service-driven haptics, and monotonic freshness watchdog).
- [ ] Run on-device paired phone + Wear OS hardware validation for Gates G2, G4, G5, and G6 (airplane-mode `.pmtiles` render, locked-phone FGS progression, real watch ambient/haptics, and Bluetooth disconnect/reconnect recovery). See `docs/m0-feasibility-spike.md`.

### M1 - Riding Prototype
- [x] Implement SAF `.pmtiles` import (atomic `.part` -> verify -> rename into `context.filesDir/maps/`), installed region list, active selection, and delete (`OfflineRegionStore`).
- [x] Integrate dev-tier hosted Stadia Maps Valhalla routing (`StadiaValhallaRoutingProvider` + `ValhallaRouteCodec`) supporting both selectable `motorcycle` and `bicycle` costing profiles, plus map long-press pin-drop and GeoJSON route preview (`MapLibreHudView`).
- [x] Build `:wear` glanceable OLED maneuver-arrow HUD (`ManeuverArrowIcon`, round + ambient previews, live speed interpolation, metric/imperial + ETA) and service-driven directional speed-aware haptics (`WatchHapticsController`, deduplicated by `maneuverId`) across both rider profiles.
- [x] Persist active route snapshot (`ActiveRouteStore`) for offline turn-by-turn continuation and implement `Off route - waiting for signal` plus cold-restart recovery and permission-revocation handling.
- [x] Persist theme, units (locale default), rider profile, and haptic settings in `DataStore` (`RadrPreferencesRepository`, `WatchPreferencesRepository`) and sync via `/radr/v1/settings`.
- [ ] Run real paired phone + Wear OS field validation for Gates G7, G8, G9, and G10 (physical ambient haptics, 30-60 minute power drain, airplane-mode off-route ride, and force-stop/permission recovery on physical devices). See `docs/m1-riding-prototype.md`.

### M2 - Closed-Beta MVP
- [x] Integrate Stadia Maps Pelias address search (`StadiaPeliasGeocoder`) with motion-lockout safety guard (`RiderSafetyPolicy`) and first-run rider-distraction notice (`RiderSafetyNoticeDialog`).
- [x] Add optional phone-side Android `TextToSpeech` toggle (`VoiceGuidanceController`, default off) with `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for helmet intercoms.
- [x] Replace the deprecated `window.statusBarColor` in `app/src/main/java/com/radr/app/ui/theme/Theme.kt` with `enableEdgeToEdge(SystemBarStyle.dark(...))` plus `adjustResize` IME handling.
- [x] Complete the OSM/Protomaps/MapLibre/Ferrostar/Stadia Maps attribution and licensing checklist (`docs/attribution-and-licensing.md` + in-app `AttributionDialog`).
- [ ] Benchmark HUD map style on a mid-range physical phone (frame time, cold start, memory) during closed-beta field rides.

### Deferred (v2+)
- [ ] Full on-device offline route calculation and offline rerouting (Valhalla routing tiles on phone).
- [ ] Hosted regional PMTiles catalog (`pmtiles extract`, R2/S3 hosting, resumable downloads) if moving beyond personal/closed-beta MVP.
- [ ] Optional watch mini-polyline preview after M1 maneuver HUD and battery targets pass.

## Done

- [x] Implemented M2 Closed-Beta MVP (Stadia Pelias geocoder, motion-lockout guard, first-run rider safety notice, opt-in phone TTS with audio ducking, edge-to-edge `Theme.kt` cleanup, and attribution/licensing checklist) (`docs/m2-closed-beta-mvp.md`) (2026-12-19).
- [x] Installed vetted Android/Wear OS and UI design skills (`wear-compose-m3`, `edge-to-edge`, `adaptive`, `jetpack-compose-performance`, `mobile-android-design`) (2026-12-19).
- [x] Implemented M1 Riding Prototype across `:app` and `:wear` (SAF atomic `.pmtiles` region manager, Stadia Maps Valhalla routing + pin-drop preview, `ActiveRouteStore` persistence, `DataStore` settings sync, Wear OS maneuver-arrow HUD + live interpolation + directional haptics) (`docs/m1-riding-prototype.md`) (2026-12-19).
- [x] Completed M0 feasibility spike implementation and Gate G1 build/R8/16 KB alignment verification across `:core:protocol`, `:app`, and `:wear` (`docs/m0-feasibility-spike.md`) (2026-12-19).
- [x] Finalized v1 product requirements, native Kotlin/Compose architecture, and Sidecar v1 protocol specs (`docs/product-requirements.md`, `docs/architecture.md`, `docs/specs/sidecar-protocol.md`) (2026-12-19).
- [x] Bootstrapped EGM `README.md` contracts across root, `app/`, and `wear/` (19 files) (2026-12-19).
- [x] Retired Flutter SDK setup for Radr v1 (staying 100% native Kotlin/Compose per `docs/architecture.md`) (2026-12-19).
- [x] Made `gradlew` executable: regenerating the wrapper for Gradle 9.9.4 set mode 100755, which git records on the next commit (2026-12-19).
- [x] Aligned Kotlin for Ferrostar: the project now builds with Kotlin 2.5.0, newer than the 2.3.20 Ferrostar is built with (2026-12-19).
