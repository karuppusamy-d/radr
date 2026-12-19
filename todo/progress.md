# Progress and Pending Tasks

Track deferred, follow-up, or pending tasks here (Rule 12 in `.agents/rules/agent-instructions.md`).

## Open

### M0 - Feasibility Spike
- [ ] Upgrade `compose-bom` in `gradle/libs.versions.toml` from `2024.09.00` to a release aligned with Kotlin 2.5.0 and AGP 9.5.3.
- [ ] Add pure Kotlin/JVM `:core:protocol` module implementing the Sidecar v1 schema, path/capability constants, `kotlinx.serialization` JSON codec, and golden tests. See `docs/specs/sidecar-protocol.md`.
- [ ] Integrate Ferrostar (`com.stadiamaps.ferrostar`, pinned exact version) behind a narrow `NavigationEngine` adapter; verify Gradle dependency resolution against `org.maplibre.gl:android-sdk:13.8.0`, native ABIs, release shrinking, and 16 KB page alignment. See `docs/map-stack.md` and `docs/architecture.md`.
- [ ] Validate offline PMTiles rendering (`pmtiles://file://<abs-path>`) with OLED neon style, bundled glyphs/sprite, and OSM attribution in airplane mode (Gate G2).
- [ ] Implement `:app` `NavigationService` (`foregroundServiceType="location"`, `POST_NOTIFICATIONS`, `play-services-location` + deterministic GPS replay provider) and verify screen-off progression (Gates G3, G4).
- [ ] Implement `:wear` Sidecar receiver (`standalone = false`, `res/xml/wear.xml` capabilities, `MessageClient` + `DataClient` split, `OngoingActivity` + foreground service + `AmbientLifecycleObserver`, monotonic freshness watchdog) and verify reconnect/recovery on real paired hardware (Gates G5, G6).

### M1 - Riding Prototype
- [ ] Implement SAF `.pmtiles` import (atomic `.part` -> verify -> rename into `context.filesDir/maps/`), installed region list, active selection, and delete.
- [ ] Integrate dev-tier hosted Stadia Maps Valhalla routing (`RoutingProvider` adapter) supporting both selectable `motorcycle` and `bicycle` costing profiles, plus map long-press pin-drop and route preview.
- [ ] Build `:wear` glanceable OLED maneuver HUD (round + square previews) and service-driven speed-aware haptics (`VIBRATE`, deduplicated by `maneuverId`) across both rider profiles (Gates G7, G8).
- [ ] Persist active route snapshot for offline turn-by-turn continuation and implement `Off route - waiting for signal` plus process-death/permission-revocation recovery (Gates G9, G10).
- [ ] Persist theme, units (locale default), rider profile, and haptic/TTS settings in `DataStore` and sync via `/radr/v1/settings`.

### M2 - Closed-Beta MVP
- [ ] Integrate Stadia Maps Pelias address search (`Geocoder` adapter) with motion-lockout safety guard and first-run rider-distraction notice.
- [ ] Add optional phone-side Android `TextToSpeech` toggle (default off) with `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for helmet intercoms.
- [ ] Replace the deprecated `window.statusBarColor` in `app/src/main/java/com/radr/app/ui/theme/Theme.kt:63` with edge-to-edge handling (`enableEdgeToEdge()` plus insets).
- [ ] Benchmark HUD map style on a mid-range phone (frame time, cold start, memory) and complete the OSM/Protomaps/Stadia Maps attribution and licensing checklist.

### Deferred (v2+)
- [ ] Full on-device offline route calculation and offline rerouting (Valhalla routing tiles on phone).
- [ ] Hosted regional PMTiles catalog (`pmtiles extract`, R2/S3 hosting, resumable downloads) if moving beyond personal/closed-beta MVP.
- [ ] Optional watch mini-polyline preview after M1 maneuver HUD and battery targets pass.

## Done

- [x] Finalized v1 product requirements, native Kotlin/Compose architecture, and Sidecar v1 protocol specs (`docs/product-requirements.md`, `docs/architecture.md`, `docs/specs/sidecar-protocol.md`) (2026-12-19).
- [x] Bootstrapped EGM `README.md` contracts across root, `app/`, and `wear/` (19 files) (2026-12-19).
- [x] Retired Flutter SDK setup for Radr v1 (staying 100% native Kotlin/Compose per `docs/architecture.md`) (2026-12-19).
- [x] Made `gradlew` executable: regenerating the wrapper for Gradle 9.9.4 set mode 100755, which git records on the next commit (2026-12-19).
- [x] Aligned Kotlin for Ferrostar: the project now builds with Kotlin 2.5.0, newer than the 2.3.20 Ferrostar is built with (2026-12-19).
