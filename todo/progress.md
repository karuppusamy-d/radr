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

### M3 - HUD Prototype Implementation
- [x] Extend Sidecar v1 additively with rider pose and leg length, route polyline, corridor geometry, theme tokens and HUD style, with golden tests (`docs/specs/sidecar-protocol.md`).
- [x] Rebuild the phone UI as Material 3 (Explore, Saved, Studio, Settings; Dark/Light and four seeds) with Theme Studio, layer presets, saved pins, ride log and GPX, and local-first Account & Cloud Sync (`docs/m3-hud-prototype-implementation.md`).
- [x] Build the watch Chase Radar (2D/3D canvas, perimeter progress, N pip, tap controls, Turn-Only, ambient wireframe) on Wear Compose M3 1.7.2.
- [ ] Implement a real `CloudSyncBackend` (opt-in, end-to-end encrypted, no third-party analytics) behind `AccountRepository`; sign-in currently reports "not configured" (`app/src/main/java/com/radr/app/data/account/AccountRepository.kt`).
- [ ] Find offline data sources for the Live Traffic Flow and Terrain Contours overlays, or hide those toggles (`app/src/main/java/com/radr/app/data/settings/MapLayerModels.kt`).
- [ ] Add a `TEST_HAPTIC` sidecar command for the prototype's Test Buzz button on the Watch Sidecar screen (`core/protocol`, `ui/settings/SettingsScreens.kt`).
- [ ] Persist whether a recovered ride used live GPS so Resume restarts it the same way; today Resume always replays, as in M2 (`ui/RadrApp.kt`, `data/navigation/ActiveRouteStore.kt`).
- [ ] Pause the follow camera when the rider pans the map during a ride; `MapLibreHudView` has no pan callback yet, so follow mode re-centres on every fix.
- [ ] Format the navigation notification with `RadrFormat.instruction` and the rider's units instead of the raw `TURN_RIGHT in 1026m` text (`navigation/NavigationService.kt`).
- [x] Decide the release `versionName`: both apps read `version.properties` (baseline 0.1.0, pre-1.0 until GA), and the release flow derives each version from the release notes (`docs/release-process.md`). The prototype footer still shows `v0.3.0-beta`.
- [ ] Validate on real hardware: Chase Radar 3D frame time and battery on a physical watch, corridor refresh on real rides, and `radr_watch_v1` capability replication on paired devices.
- [ ] Validate Wear OS 6 keep-awake and AOD fixes on hardware: active-ride `KEEP_SCREEN_ON`, idle and arrived screen sleep, AOD > 25 s with `POST_NOTIFICATIONS` granted vs denied plus Settings recovery, `onTimeout()` / background-start resume notification, and verifying `vis only` / `doLaunchHomeActivity` is cleared when granted (`wear/src/main/java/com/radr/app/presentation/MainActivity.kt`, `WatchHudApp.kt`, `WatchNavigationService.kt`). Hardware run 2026-12-20 on the review build: active-ride keep-awake, toggle, idle/arrived sleep, AOD in and out with notifications granted, Bluetooth drop recovery (also in AOD) and arrival under Bluetooth flaps all passed; with notifications denied, AOD sends the watch to the watch face as expected. Still to check: Settings recovery after re-granting notifications, and the `onTimeout()` / background-start resume notification.
- [ ] Validate phone permission prompts and sleep-resilience fixes on hardware: startup + ride-start Location and `POST_NOTIFICATIONS` prompts, permanent-denial Settings fallback, and locked/sleeping phone continuous Sidecar sync without watch `DELAYED` / `Reconnecting...` (`app/src/main/java/com/radr/app/ui/RadrApp.kt`, `navigation/NavigationService.kt`, `navigation/NavigationWakeLock.kt`). Locked, pocketed phone for 5 min or more (device test C3) was not run on 2026-12-20.
- [ ] Watch AOD/keep-awake review follow-ups: add an activity-level (Robolectric or instrumented) test that reads `window.attributes.flags` across resume, pause and ambient in `MainActivity` (current tests drive `WatchKeepScreenOnController` with fakes); add a runtime-level test that drives `WatchSidecarRuntime.onPhoneCapabilityUpdated` with a fake sender and clock (idle sends once with no trailing retries, active degraded keeps recovery retries; the current test checks only the routing predicates); add tests for `WearablePhoneSidecarTransport` wiring (capability listener cache update/invalidate, `submitNavMessage` task-to-`Result` mapping); during a 15 s mid-ride Bluetooth drop, log how long GMS holds a NAV `sendMessage` task, since `LatestNavTickDispatcher` sends nothing new for up to `NAV_TASK_ABANDON_TIMEOUT_MS` (15 s) after a 1.5 s timeout.
- [ ] Watch radar rider pointer sometimes jumps back and forth between past and current positions (for example 1 -> 10 -> 7 -> 11 -> 8 -> 12). Seen on a watch during a phone Replay ride on 2026-12-20; the phone map was fine. Pre-existing: `PoseAnimator` in `wear/src/main/java/com/radr/app/presentation/WatchHudApp.kt` predates the AOD fixes, which only changed its snap duration. Likely cause from code reading (not yet confirmed): `animateTo` writes `from` and `to` before the suspending `progress.snapTo(0f)`, so a frame can draw the new target at the old progress (usually 1), then snap back to the previous pose and slide forward again, on every 1 Hz tick. Proposed fix: commit `from`, `to` and progress together (for example a `mutableFloatStateOf` progress driven by `animate()` and set inside `Snapshot.withMutableSnapshot`), with a unit test using a fake `MonotonicFrameClock` that asserts the drawn pose never passes the new target and then goes back. Ruled out: out-of-order NAV ticks (the watch ordering guard drops lower sequence numbers and `LatestNavTickDispatcher` never reorders).
- [ ] Deferred review follow-ups: optional distinct watch `"Waiting for GPS"` state instead of pre-fix `NAVIGATING` heartbeat (`app/src/main/java/com/radr/app/navigation/NavigationSessionCoordinator.kt`), Android rationale edge case when location is revoked in system Settings or first prompt dismissed (`app/src/main/java/com/radr/app/ui/AppPermissions.kt`), and a coroutine test exercising `trailingFlushJob` scheduling and cancellation in `WatchNavigationService`.

### M3 - Offline Valhalla NDK (:offline-valhalla)
- [x] Added standalone zero-Play-Services `:offline-valhalla` Android library module (`minSdk 25`, `compileSdk 37.2`) with pinned Valhalla 3.9.3 + Protobuf 3.21.12 + Boost 1.93.0 NDK 28.2.13676358 cross-compilation for `arm64-v8a`, `armeabi-v7a`, and `x86_64`, JNI bridge, `OfflineValhallaRouter`, `SqlitePlaceSearch` (aligned verbatim with `tools/region-builder/schemas/places.sql` v1, `application_id = 1380009042`, FTS5, `places_rtree` with `places_lat_lon` fallback, and `categories.keywords` lookup), `ZstdDecompressor`, `:app` adapters (`ValhallaNativeRoutingProvider`, `SqliteGeocoder`), smoke tile generator, unit tests (`70` `:offline-valhalla`, `149` `:app` `fossDebug`, `149` `:app` `playDebug`, `42` `:wear`), lint (`0` errors across `:offline-valhalla`, `fossDebug`, `playDebug`), and 16 KB ELF + `zipalign -c -P 16 4` verification (`docs/offline-valhalla-ndk.md`).
- [x] Re-ran `:offline-valhalla:connectedDebugAndroidTest` after M2 schema alignment. All nine tests passed on both Pixel 10 and Wear OS Large Round Android 17 emulators.
- [ ] Profile large-radius searches on dense regional packs in `SqlitePlaceSearch.kt` and first-open directory scans in `radr_valhalla_jni.cpp`. Compare directory startup with the preferred memory-mapped tar path.
- [x] Wire `ValhallaNativeRoutingProvider` and `SqliteGeocoder` into `AppContainer` once region downloads install `valhalla_tiles.tar` and `places.sqlite` (`app/src/main/java/com/radr/app/di/AppContainer.kt`).
- [ ] Consider versioned tile paths or an install generation counter so in-place replacement with identical size and mtime always forces `OfflineValhallaRouter` reload (`offline-valhalla/src/main/java/com/radr/offline/valhalla/ValhallaConfig.kt`).

### Offline routing, search and rerouting
- [x] On-device router over the PMTiles `roads` layer (graph build, A* per profile, turn instructions), offline place search, online-then-offline fallbacks, distance-along-route progress, live-GPS rerouting with route revisions, and real-location planning with no default origin (`docs/offline-routing-and-search.md`).
- [ ] Turn restrictions and roundabout direction: Protomaps tiles carry no restriction relations, so a route can use a banned turn (`data/map/routing/OfflineRouter.kt`).
- [ ] Make turn costs depend on the driving side (cheaper left turns in India) so loops and left slips are preferred over crossing turns (`data/map/routing/OfflineRouter.kt`).
- [ ] Measure graph build time and memory for long trips (60-350 km at zoom 14) on a mid-range phone, and add a hierarchical or highway-only pass if it is too slow (`data/map/routing/PmtilesRoutingProvider.kt`).
- [ ] Prefer local street names over `ref` codes such as "SHU88" in instructions when a nearby segment carries a name.
- [ ] Show a distinct rerouting state on the watch; today it sees `OFF_ROUTE` until the new route revision arrives.
- [ ] Add a unit test for `NavigationService.watchForReroute` timing (4 s wait, 12 s cooldown); it is only covered on the emulator today.
- [x] On the first fix, `RouteTracker` could match either leg of a route that goes out and back along the same line and then report arrival at the start; matches are now measured from the start of the route, the same rule that keeps cloverleaf loops on route (`data/navigation/RouteTracker.kt`).
- [ ] Pass the rider's course when planning from Explore while moving, as rerouting already does (`ui/RadrAppViewModel.kt`).

### v1 architecture
- [x] Milestone 1: Lock in v1 open-core architecture (`docs/v1-open-core-architecture.md`), add `LICENSE` (GPLv3), `CLA.md`, `TRADEMARK.md`, split `:app` into `foss` and `play` Gradle flavors, strip `STADIA_MAPS_API_KEY` from release APKs, and introduce the `EntitlementRepository` boundary.
- [x] Milestone 2: Build Dockerized region pack pipeline under `tools/region-builder/` (stripped `maxzoom=14` `.pmtiles`, `valhalla_tiles.tar.zst`, `places.sqlite.zst`, `manifest.json`, and ephemeral GCP or Hetzner -> Cloudflare R2 automation). Built and verified locally; the first live run and follow-ups are in the M2 section below.
- [x] Milestone 3: Build standalone FLOSS `:offline-valhalla` Android NDK module (C++ Valhalla + Boost + Protobuf, 16 KB ELF page-aligned across `arm64-v8a`/`armeabi-v7a`/`x86_64`, JNI `ValhallaNativeRoutingProvider`, and `SqlitePlaceSearch` over FTS5) (`docs/offline-valhalla-ndk.md`).
- [x] Milestone 4: Implement in-app state/region catalog browser, resumable `WorkManager` downloader, SHA-256 and `uncompressed_sha256` verification, Zstd decompression via `:offline-valhalla` to `valhalla_tiles.tar` and `places.sqlite`, Free (1-2 regions / quarterly) vs. Pro (unlimited / monthly) update enforcement, and `AppContainer` offline Valhalla/SQLite -> PMTiles fallback wiring (`docs/region-catalog-downloader.md`).
- [x] Milestone 5: Implement backend proxy (`backend/worker/` Cloudflare Worker protecting private Cloudflare R2 presigned downloads and Stadia Maps API calls with Firebase App Check / Play Integrity and Google Play Billing receipt verification, KV tier caching, Free 2-region/quarterly and 15 req/mo onboarding trial quotas, `ENABLE_STADIA_TRAFFIC` flag, plus Android client proxy seam in `StadiaValhallaRoutingProvider`/`StadiaPeliasGeocoder`). See `docs/backend-proxy.md`.
- [ ] Milestone 6: Connect Play Billing to `PlayEntitlementRepository` in the `play` flavor. Implement scenic routing presets and opt-in encrypted sync.
- [ ] Profile startup staging reads in `RegionDownloadManager.kt` and the no-preference pack scan in `AppContainer.kt` with a large installed library. Check main-thread startup cost before moving restore off-thread.
- [ ] Confirm M5 grant build selection and signed header requirements against `RegionPackDownloadEngine.kt` and `ResumableFileDownloader.kt` with a real publication between pause and resume.

### v1 open-core M5 - Backend Proxy
- [x] Align the Worker with the M2 pack schemas and M4 HTTP contract, including manifest reads, signed file selection, atomic claims and the 90-day Free fallback. See `docs/backend-proxy.md`.
- [x] Connect `BackendProxyConfig.authProvider` to `RegionAuthHeadersProvider` in `AppContainer` and align catalog and storage HTTP retry handling.
- [ ] In M6, supply live attestation and purchase tokens and bind quotas to a stable verified installation or user identity in `backend/worker/src/attestation.ts`.
- [ ] Before production, bind verified Play purchases to the rider in `backend/worker/src/billing.ts`. Test receipt ownership, separate quotas for two installations of the same app and fresh live headers from `AppContainer.kt` with the M6 identity provider.
- [ ] Configure Cloudflare bindings, a dedicated read-only R2 signing token and service secrets, then deploy and verify the private bucket and Stadia endpoints using `docs/backend-proxy.md`.

### v1 open-core M2 - Region Builder Pipeline
- [ ] `check-r2` leaves its probe behind when the write reports a failure that still stored the object (R2's 501 did); delete `_radr-probe/` leftovers in the probe itself, or always try the delete and accept "not found" (`tools/region-builder/radr_region_builder/publish.py` `check_bucket`).
- [ ] Consider replacing Ubuntu's rclone 1.60.1 (late 2022) in the builder image with a pinned, checksummed upstream release, as `pmtiles` is; test it with `tests/test_r2_rclone.py` first (`tools/region-builder/Dockerfile`).
- [ ] Rerun `monthly-build.sh --provider gcp --regions in-telangana,in-puducherry` to publish the two missing states, then replace the 35-60 minute estimate in `tools/region-builder/infra/gcp/README.md` and `tools/region-builder/infra/README.md` with the measured run. Consider printing `df` in the driver summary. Hetzner (`--provider hetzner`) stays untested until there is an account.
- [ ] Add Kerala, Karnataka, Andhra Pradesh and Telangana to the measured sizes table in `docs/region-builder-pipeline.md` (built on GCP on 2026-12-20).
- [ ] R2 retention: nothing deletes old immutable builds under `packs/<region_id>/<build_id>/`. An age-based lifecycle rule could delete a region's current pack after a few failed months, so write a pruning step that keeps every build `latest.json` or `catalog.json` still references (`tools/region-builder/radr_region_builder/publish.py`).
- [ ] Rider overlay skips POIs mapped only as multipolygon relations (tags on the relation, not on a node or closed way) (`tools/region-builder/radr_region_builder/rider_overlay.py`).
- [x] App side: download packs from the catalog through the presigned-URL Worker and check `sha256` and `uncompressed_sha256` on install (`ZstdDecompressor`, catalog downloader, and `AppContainer` Valhalla/SQLite wiring complete in M4; live Worker URL/auth headers plug in with M5).

### Repository maintenance
- [x] Revise `CLA.md` and `TRADEMARK.md` before accepting outside contributions, and record contributor assent with a CLA bot rather than the pull request checkbox.
- [ ] Before the first official Google Play release or merging the first major external contribution, audit historical pre-CLA commits, have Indian legal counsel check the final wording of `CLA.md` v1.0 (electronic acceptance, employer authorization, patent retaliation) and `TRADEMARK.md`, verify per-flavor dependency and provenance records, and prepare the binary distribution terms for the `play` release.
- [ ] After PR #4 merges and the first signature creates `cla-signatures`, add branch protection or a ruleset on `cla-signatures` blocking force-pushes and deletion and restricting updates to GitHub Actions.
- [ ] If external contribution volume grows, consider moving the CLA check to a dedicated GitHub App (independent `app_id` check boundary) and sharding signatures per GitHub account ID instead of one `cla.json`.
- [x] Enable private vulnerability reporting, secret scanning, push protection and branch protection for `main` and `development` (force-pushes and deletion blocked for admins too; no required reviews or checks yet).
- [x] Add CI running unit tests, lint and `gitleaks git` on pull requests, plus PR checks and the release flow (`.github/workflows/`, `docs/release-process.md`).
- [x] Require the CI and PR-check jobs (Android, Backend worker, Region builder, Repository checks, PR title, Commit messages, Release note, CLA) in branch protection for `main` and `development`, bound to the GitHub Actions app, with strict mode off.
- [ ] Attach signed `foss` phone and watch APKs to GitHub Releases once a signing key is set up: build them in `.github/workflows/release.yml` and pass them to `tools/release/release.py` with `--asset`.
- [x] Make `development` the default branch, so contributor and Dependabot security pull requests target it without being retargeted.
- [ ] Turn on GitHub immutable releases once the first release has published its SBOM through `.github/workflows/release.yml`.
- [ ] Add `java-kotlin` back to CodeQL default setup once CodeQL supports Kotlin 2.5 (CodeQL 2.27.7 stops below 2.4.30, so its first run failed and default setup dropped the language): `gh api -X PATCH repos/karuppusamy-d/radr/code-scanning/default-setup`.
- [ ] After the workflows reach `main`, check that CodeQL default setup analyses `actions` (the workflow files) and add it with the same API call if not.
- [ ] Cut local release candidates in a temporary git worktree (`tools/release/release.py candidate`), so a run that fails before its commit cannot discard tracked edits made while it ran.
- [ ] Publish signed `foss` builds and evaluate alternatives to Play Services for F-Droid distribution (`app/build.gradle.kts`).

### Deferred (v2+)
- [x] Optional watch mini-polyline preview after M1 maneuver HUD and battery targets pass (superseded by the M3 Chase Radar, which draws the route line and corridor).

## Done

- [x] Fixed false off-route and reroute on loops that cross their own route (Kathipara cloverleaf) and on round trips whose first fix is nearer the way back, found on an emulator ride to a pinned end point (`data/navigation/RouteTracker.kt`, `docs/offline-routing-and-search.md`) (2026-12-20).
- [x] Added offline routing, place search and rerouting from the installed `.pmtiles`, planning from real GPS, and a South India test map; checked on emulators against recorded Vandalur and Guindy routes (`docs/offline-routing-and-search.md`) (2026-12-19).
- [x] Implemented the M3 HUD prototype across `:core:protocol`, `:app` and `:wear` (additive Sidecar pose, route, corridor, theme-token and HUD-style extensions; Material 3 phone UI with Theme Studio, saved pins, ride log, GPX and local-first account; Wear Compose M3 Chase Radar 2D/3D with ambient wireframe) and verified it on paired emulators (`docs/m3-hud-prototype-implementation.md`) (2026-12-19).
- [x] Implemented M2 Closed-Beta MVP (Stadia Pelias geocoder, motion-lockout guard, first-run rider safety notice, opt-in phone TTS with audio ducking, edge-to-edge `Theme.kt` cleanup, and attribution/licensing checklist) (`docs/m2-closed-beta-mvp.md`) (2026-12-19).
- [x] Installed vetted Android/Wear OS and UI design skills (`wear-compose-m3`, `edge-to-edge`, `adaptive`, `jetpack-compose-performance`, `mobile-android-design`) (2026-12-19).
- [x] Implemented M1 Riding Prototype across `:app` and `:wear` (SAF atomic `.pmtiles` region manager, Stadia Maps Valhalla routing + pin-drop preview, `ActiveRouteStore` persistence, `DataStore` settings sync, Wear OS maneuver-arrow HUD + live interpolation + directional haptics) (`docs/m1-riding-prototype.md`) (2026-12-19).
- [x] Completed M0 feasibility spike implementation and Gate G1 build/R8/16 KB alignment verification across `:core:protocol`, `:app`, and `:wear` (`docs/m0-feasibility-spike.md`) (2026-12-19).
- [x] Finalized v1 product requirements, native Kotlin/Compose architecture, and Sidecar v1 protocol specs (`docs/product-requirements.md`, `docs/architecture.md`, `docs/specs/sidecar-protocol.md`) (2026-12-19).
- [x] Added directory `README.md` contracts across root, `app/`, and `wear/` (19 files) (2026-12-19).
- [x] Retired Flutter SDK setup for Radr v1 (staying 100% native Kotlin/Compose per `docs/architecture.md`) (2026-12-19).
- [x] Made `gradlew` executable: regenerating the wrapper for Gradle 9.9.4 set mode 100755, which git records on the next commit (2026-12-19).
- [x] Aligned Kotlin for Ferrostar: the project now builds with Kotlin 2.5.0, newer than the 2.3.20 Ferrostar is built with (2026-12-19).
