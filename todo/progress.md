# Progress and Pending Tasks

Track deferred, follow-up, or pending tasks here (Rule 12 in `.agents/rules/agent-instructions.md`).

## Open

### Group rides
See `docs/group-rides-plan.md` and `docs/design/group-rides-prototype.html`.
- [x] Get the plan, the designs and the decisions approved before any feature code. Approved on 28 December 2026.
- [ ] Phase 0 road test: two phones and one ride room on staging, one position every 10 s, screen off, through a real dead zone. The owner started phase 2 on 30 December 2026 without it, so do it with the app itself, before live positions are released.
- [ ] The invite page is online with a test fingerprint. Before invite links ship deploy it from `production` with only the Play signing fingerprint in `APP_CERT_SHA256` (`docs/group-rides-invite-page.md`).
- [ ] Have a lawyer check age, consent and location law before live positions are released.
- [ ] Complete Google Play's precise location declaration, due 27 January 2027 for all apps, also without group rides (https://support.google.com/googleplay/android-developer/answer/17033915?hl=en).
- [x] Start the phone's own router when the online route has not answered after 3 seconds (`data/navigation/FallbackProviders.kt`, `StadiaValhallaRoutingProvider.kt`).
- [x] Check offline maps along the whole route, not only at the rider's position (`data/map/download/MapDownloadPrompt.kt`).
- [ ] Ask Stadia in writing whether a route from its service may be shared with other riders in a group.
- [ ] Run `GroupRideKeystoreTest` on an old phone, best with Android 7 (API 25) and Android 11. It passes on an Android 37.1 emulator. The rule that tells a busy Keystore from a lost key was read only in the Android 17 source (`app/src/main/java/net/techbuz/ridehud/data/group/GroupRideStore.kt`).
- [ ] Have the encryption reviewed from outside before live positions are released, with the open question about a counter inside shared items (`docs/group-rides-encryption.md`, "Known limits").
- [x] When the screens are built (pull request 4b): add Tink to the in-app attribution.
- [ ] Let `leave` and `me` name the member number, in the server contract and in both sides, before group rides are switched on. A request that an old phone sends late now removes the same account's newer place on another phone, or marks it as arrived (`docs/group-rides-server.md`, `backend/worker/src/ride-room.ts`, `app/src/main/java/net/techbuz/ridehud/data/group/RideCommand.kt`).
- [ ] Decide whether a phone that left a ride without a signal should also tell the server while the app is closed, for example with WorkManager. It is sent only while the app's process runs, and until then the group still sees the rider (`app/src/main/java/net/techbuz/ridehud/data/group/GroupRideRepository.kt`).
- [ ] Try the connection of a group ride on real phones: a real sign-in, network changes, the app hidden, a phone that sleeps for hours, and storage in the real Keystore (`docs/group-rides-connection.md`).
- [x] When the screens are built (pull request 4b): show the meeting point clearly before the leader shares, because a GPX file of their own can begin at their home (`docs/group-rides-route.md`, "Meeting point").
- [x] When the screens are built (pull request 4b): get the trip from `RoutePlanState.toSharedTrip()`.
- [ ] Try the group ride screens on real phones before the switch goes on: the map in "See the route", a camera that reads the QR code from a screen, an invite link from a chat app, TalkBack, and the halt rule (5 seconds at 2 km/h or less, accuracy of 100 m) at traffic lights, on a climb and in a tunnel. These limits were only tested with made-up readings (`app/src/main/java/net/techbuz/ridehud/ui/group/RiderHalt.kt`, `docs/group-rides-screens.md`).
- [ ] Have native speakers read the group ride texts in the 9 languages besides English (`app/src/main/res/values-*/strings_group.xml`).
- [ ] Say on the watch that End ride also leaves the group. It needs a new field in the protocol between phone and watch. The lock screen says it, and the notification while the rider shares their position (`docs/group-rides-positions.md`, "Known limits").
- [ ] Road test of live positions with two phones on staging before they are released: sending with the screen off, battery use, a dead zone, the look of the notification as a Live Update, TalkBack, and Android 7 to 15 (`docs/group-rides-positions.md`).
- [ ] Decide on the road test whether "All together" needs a second, larger distance to end it. It can come and go while a rider is about 500 m behind the next one (`app/src/main/java/net/techbuz/ridehud/domain/group/GroupRideRules.kt`).
- [ ] Show a rider who comes back to the shared line more than 50 m after a regroup stop they skipped as on the line. Until the directions give that stop up, the others see a straight distance and no order (`app/src/main/java/net/techbuz/ridehud/navigation/GroupWay.kt`, `spot`).
- [x] Decide in pull request 5 how a guest is routed back to the shared route. The package has neither the ride style nor the roads to avoid, so a new route would use the defaults (`app/src/main/java/net/techbuz/ridehud/data/group/RoutePackage.kt`).
- [ ] Plan and pack a shared route on a real phone with real offline maps, and measure there how long the largest package takes to open and to start. It was only measured on a computer (`app/src/main/java/net/techbuz/ridehud/data/group/RoutePackage.kt`).
- [ ] Name a place without a map also when the straight line has a gap of 5 km or more, for example a town across a bay. Joining `LineMapGaps.atPlaces` with `along` needs a shortest length for each gap, or edges of maps would offer regions that are not needed (`app/src/main/java/net/techbuz/ridehud/data/group/SharedRoutePlanner.kt`).
- [ ] Limit how many points of a shared route may lie in one spot. A package made on purpose with 50,000 equal points still makes `RouteTracker` search the whole line for each turn, about 0.3 seconds on a computer when the ride starts and longer on a phone (`app/src/main/java/net/techbuz/ridehud/data/group/RoutePackage.kt`).
- [ ] Try regroup stops on real phones and roads, with a real server: the way back to the shared route on a weak signal, out-and-back roads and round trips, a restart on the way, Pick on the map, and TalkBack (`docs/group-rides-regroup.md`).
- [ ] Show the regroup stop in the dim view, the locked view, the notification and on the watch, which say nothing of it yet (`docs/group-rides-plan.md`, "On the phone").
- [ ] Decide whether the leader should be offered more kinds of places along the route than fuel, toilets and drinking water (`app/src/main/java/net/techbuz/ridehud/ui/group/RegroupScreens.kt`).
- [ ] Publish the refusal of an older stored command before it counts as settled. A third command that arrives between the two steps can clear it before the leader has seen it (`GroupRideRepository.whyNotLeading`).
- [x] When check-ins are built (pull request 5): keep the stored `CheckIns` when `hello` arrives, give all check-ins the same length, and send the own check-in again after a key change.
- [x] When position records are built (pull request 6): keep derived keys and ciphers instead of making them for every record (`app/src/main/java/net/techbuz/ridehud/data/group/RideCrypto.kt`).

### Ride notifications, lock screen and shared places
See `docs/ride-notifications-and-shared-places.md`.
- [ ] Test on real phones: the lock screen ride view on Samsung, Xiaomi, OPPO, vivo and OnePlus (some need an extra "show on lock screen" permission), Live Updates in Samsung's Now Bar, and battery use with the screen kept on.
- [ ] On a real phone, check that the locked ride view stays on in a handlebar mount with Keep Screen On, and goes dark in a pocket (`app/src/main/java/net/techbuz/ridehud/ui/ride/PocketSensor.kt`). A rider confirmed the fix on a Galaxy S25; a mount, rain on the sensor and other phones are still open.
- [ ] Ask Samsung to approve RideHud for the Now Bar. One UI shows other apps' Live Updates there only if they are on Samsung's list or the phone's developer option "Live notifications for all apps" is on (reported in https://github.com/nightscout/AndroidAPS/issues/5407). Do not use the hidden `android.ongoingActivityNoti.automation` extra: it skips that list and is reported to label the ride "Gemini Intelligence".
- [ ] Share a location from Telegram, Signal and Google Messages on a real phone and compare it with `SharedLocationParserTest`. WhatsApp is confirmed.
- [ ] With a paired Wear OS 7 watch, check that the phone's ride notification does not appear next to the watch app's own (`wear/src/main/java/net/techbuz/ridehud/sidecar/RideNotificationBridging.kt`).
- [ ] Decide whether to open Google Maps short links after asking the rider. Google's terms leave it unclear, so it is not built.
- [ ] Test Unlock on the locked ride view on Android 7 (API 25) with a PIN set; it uses other window flags there and has only been unit tested (`app/src/main/java/net/techbuz/ridehud/ui/ride/RideLockScreenController.kt`).
- [x] Cover open dialogs and sheets when the phone locks during a ride (`app/src/main/java/net/techbuz/ridehud/ui/ride/RideLockScreenController.kt`). Android 9 and older use a private window list that has not been tested.
- [x] Make long offline routes need less memory: Bengaluru to Chennai (339 km by road) now plans on a 128 MB heap, where it used to fail even on 256 MB (`app/src/main/java/net/techbuz/ridehud/data/map/routing/PmtilesRoutingProvider.kt`).
- [x] Give `NavigationService` automated tests: `NavigationServiceTest` runs the real service with made-up GPS, routing and watch link (`app/src/test/java/net/techbuz/ridehud/navigation/NavigationServiceTest.kt`).
- [x] Lock the search field for a rider who is moving without a ride. Settled by the navigation-only passenger lock rule: controls lock only while navigating at 8 km/h or more so passengers and bus riders without a ride are not blocked (`app/src/main/java/net/techbuz/ridehud/ui/RideHudAppViewModel.kt`, `isMotionLocked`).
- [x] Open GPX files sent from other apps (`ShareReceiverActivity.kt`, `data/gpx/GpxTrip.kt`).
- [ ] Follow a GPX track exactly. RideHud only plans its own route to the end of one (`data/gpx/GpxTrip.kt`).
- [x] Plan routes with stops, also from shared directions (`docs/offline-routing-and-search.md`, "Routes with stops").
- [ ] Remember which stops were visited when a ride is resumed after Android closed RideHud. The saved route keeps all its stops, so a reroute right after resuming away from the line can go back to one already visited (`navigation/NavigationService.kt`, `data/navigation/ActiveRouteStore.kt`).
- [x] Let riders change the order of stops (`ui/explore/StopEditor.kt`).
- [x] Build phase 1 of the map controls: tap a place, place sheet, add stop by tapping, edit stops, share, layers tiles, compass (`docs/map-controls-revamp.md`).
- [x] Build phase 2: ride controls, leave ride sheet, route options, nearby along the route (`docs/map-controls-revamp.md`).
- [ ] Check the new map controls on a real phone: tapping small names with gloves, the ride buttons in sunlight, TalkBack with speech, sending a trip to WhatsApp, and Skip next stop and Go here instead during a ride. So far they ran only on a Pixel 10 emulator, without a Pro account or online routing.
- [x] Check the "Locked while riding" / "I'm a passenger" card on a real phone during a moving ride: verified on Galaxy S25 + Galaxy Watch4 on 2026-12-26 (tapping Search, Add stop, Share trip, Map layers and a map place vs empty map, TalkBack live announcement and extra timeout, switching passenger mode back off via "Lock while riding" in the ride menu, waiting shared locations opening after tapping "I'm a passenger", and staying clear of dim view and the lock screen) (`app/src/main/java/net/techbuz/ridehud/ui/explore/RideControls.kt`, `ExploreScreen.kt`).
- [x] Do not open the Save or Share window over a moving ride, or end the ride for Go here instead, when the rider sets off before an online result is found (`ui/SelectedPlace.kt`, `OpenPlace.hide`). Add stop still finishes.
- [ ] Open the Save or Share window when the phone was turned while its online result was still looked up. The answer goes to the old screen, so nothing opens (`ui/explore/ExploreScreen.kt`, `withLocated`).
- [ ] Keep the whole destination name when a trip shared from RideHud has only unnamed stops and the name itself contains " via ". It is cut there, but the position is right (`data/share/TripShare.kt`, `destinationIn`).
- [ ] Keep the ride until the new route is found when a map link pasted into search replaces it, as Go here instead does. Without a signal the rider is left with no route (`ui/RideHudAppViewModel.kt`, `openSearchResult`).
- [ ] Test that a map tap keeps a pending stop through `RideHudAppViewModel.closePlace`, and that the Route options badge follows `avoidSummary`. Only the logic below them has tests.
- [ ] Let a rider call off a slow stop lookup in the stop editor and keep their other changes. Until it ends, only Discard gets them out (`ui/explore/StopEditor.kt`).
- [x] Show search result distances in the rider's units (`data/navigation/SqliteGeocoder.kt`, `data/map/search/PmtilesPlaceSearch.kt`, `docs/internationalization.md`).
- [ ] Offer Undo when Back or the cross closes a route with stops. The whole trip is dropped at once (`RideHudAppViewModel.leaveDirections`).

### Multilingual support (Wave 1 + Wave 2 + Tamil and Hindi)
See `docs/internationalization.md`.
- [x] Add Wave 1 i18n infrastructure and translations (`en`, `de`, `fr`) across `:core:protocol`, `:core:hud`, `:app`, and `:wear`, including per-app language picker, watch `/ridehud/v1/settings` `lang` sync, TTS `setLanguage` + fallback, localized map/tap/search/geocoding hints, and parity tests.
- [x] Add Wave 2 plus Tamil and Hindi (`es`, `it`, `nl`, `ja`, `ko`, `ta`, `hi`, 10 languages total), scrollable Settings language picker, bundled Noto Sans Devanagari and Tamil TTFs for MapLibre `font-faces` HarfBuzz shaping, `localIdeographFontFamily("sans-serif")` for CJK/Hangul, SOV trip-share round-trip parsing, native-script offline search keywords, and expanded parity/unit tests.
- [x] Check the phone safety dialog and small round watch idle screen in all 10 languages on API 37 emulators. Verify the compact phone picker scrolls to Tamil and applies it in Settings.
- [ ] Verify per-app language switching on real hardware: Android 13+ System Settings App Language sync, API 25-32 phone `MainActivity` recreation and live `NavigationService` channel/notification refresh, scrollable 11-entry language picker, and Wear OS 3 vs Wear OS 4+ watch language sync over `/ridehud/v1/settings`.
- [ ] Field-test non-English `TextToSpeech` voice guidance across all 9 translated locales (including missing voice pack fallback to English) over a helmet Bluetooth intercom.
- [ ] Verify offline and online map label rendering on real hardware: Devanagari (`hi`) and Tamil (`ta`) HarfBuzz shaping via bundled `font-faces` TTFs, and Japanese/Korean (`ja`, `ko`) labels via Android system `localIdeographFontFamily("sans-serif")`.
- [x] Fix translated layouts that cut, squeeze or break labels in all 10 languages on a 360 dp phone and a 192 dp watch, and check them with `TextFitTest`, `WatchTextFitTest` and their device versions. See "Layout Rules for Long Labels" in `docs/internationalization.md`.
- [ ] Look at the translated layouts on a real phone and round watch, in sunlight and with gloves.

### Combined offline maps and download prompt
- [x] Prototype the flow in `docs/design/radr-hud-prototype.html` (toolbar group "Map flow") and bring the prototype up to date with the app.
- [x] Get the prototype flow approved, then build it in the app: use every downloaded region together, use OpenFreeMap where nothing is downloaded, and add the download prompt with "Not now" (7 days) and "Don't remind me". See `docs/map-stack.md` and `docs/region-catalog-downloader.md`.
- [x] Check whether region packs contain tiles outside their state border. The builder clips to the state outline plus 10 km, so `OfflineMapCoverage` tests the `earth` and `water` polygons instead of the bounding box.
- [x] Show the full OpenFreeMap credit, "OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap", in the app.
- [ ] With a staging account and a `play` build (`docs/test-against-staging.md`), download two neighbouring region packs from the map prompt. Check the join along the real clipped border, the progress card, the start after sign-in, and the free limit card. So far these ran only on rectangular test extracts and in unit tests.
- [ ] Offline routes that cross a region border use the basic `PmtilesRoutingProvider`, without Curvy or Scenic. Decide whether to build overlapping or merged Valhalla tiles in `tools/region-builder/`.
- [x] Show main highways inside downloaded regions when zoomed out below zoom 6. The regions lack most of them there, so the online ones are drawn on top (`OfflineMapStyleBuilder.kt`, `OfflineMapCoverage.kt`).
- [ ] Put search scores from different regions on one scale. The text part is relative to the best hit in each region's own database, so a weak match far away can outrank a better one nearby (`InstalledPlacesSearch.kt`, `PlaceRanking.kt`, and the same formula in `tools/region-builder/ridehud_region_builder/places.py`).
- [ ] Refuse redirects of OpenFreeMap tile requests to another host. The tile list's address is checked, but `mapHttpClient` follows redirects, so OpenFreeMap could pass tile positions on. It sends none today, and custom map sources may need theirs (`OpenFreeMapTiles.kt`, `AppContainer.kt`).
- [ ] Show those highways with no signal too: add trunk roads at zoom 5 in `tools/region-builder/ridehud_region_builder/maptiles.py`, then rebuild and publish every pack.

### Routes on a weak signal
See `docs/offline-routing-and-search.md`.
- [ ] Test on a real phone with a weak signal, also without downloaded maps: a ping answer that takes more than 10 s would cut off a slow online route (`data/navigation/StadiaValhallaRoutingProvider.kt`). Measure what the pings on an idle connection cost in battery.
- [ ] Keep a refreshed sign-in token when the native route wins while it is being fetched. The answer is dropped today and the next request asks again (`FirebaseProxySession`, `FirebaseAuthRestClient.refresh`).
- [ ] Do not lose an interrupt that arrives before the native call has started (`ridehud_valhalla_jni.cpp`). The abandoned route then runs to its end and the next offline route waits for it.

### Offline maps along the route

- [ ] Test the view model wiring of `mapPrompt` and `downloadRegions`: the order in which starting, running and finished downloads are read, the picks of the shown route, and the one coroutine for several regions. Only the functions they call are tested (`app/src/main/java/net/techbuz/ridehud/ui/RideHudAppViewModel.kt`).
- [ ] Stop counting the space of a region that is unpacking twice. `outstandingBytes` still includes what is already written, so another download can be refused although it fits (`app/src/main/java/net/techbuz/ridehud/data/map/OfflineRegionStore.kt`, used in `data/map/download/RegionDownloadManager.kt`).
- [ ] Put real region outlines in the catalog instead of boxes. The boxes of neighbours overlap, so the rider often has to tick the right region (`app/src/main/java/net/techbuz/ridehud/data/map/catalog/RegionCatalogClient.kt`, `data/map/LineMapGaps.kt`).
- [ ] Leave scattered packs such as Puducherry out of the prompt for the rider's own position, which still lists them by their box (`app/src/main/java/net/techbuz/ridehud/data/map/download/MapDownloadPrompt.kt`).
- [x] Run the new route map card cases on an emulator (Android 37.1) (`app/src/androidTest/java/net/techbuz/ridehud/ui/explore/ExploreScreenTest.kt`).
- [ ] Have a native speaker check the new `map_prompt_route_*` texts (`app/src/main/res/values-*/strings_explore_ride.xml`).

### Trip templates and rider tools

- [ ] Check the Nearby buttons for water, bike repair and motorcycle workshops with a downloaded region pack; an imported `.pmtiles` file has no place list (`data/navigation/NearbyPlaces.kt`).
- [ ] Try "Test helmet audio" with a real Bluetooth helmet headset, and on a phone without a speech engine (`navigation/HelmetAudioTest.kt`).
- [ ] Decide whether the riding lock should also cover deleting places and lists on Saved > Places; it never did (`ui/saved/SavedScreen.kt`).
- [ ] Decide whether ride notes, tags, packing lists and templates should join cloud sync. They are only on the phone and in Android's own backup today (`docs/rider-tools.md`).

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
- [x] Persist theme, units (locale default), rider profile, and haptic settings in `DataStore` (`RideHudPreferencesRepository`, `WatchPreferencesRepository`) and sync via `/ridehud/v1/settings`.
- [ ] Run real paired phone + Wear OS field validation for Gates G7, G8, G9, and G10 (physical ambient haptics, 30-60 minute power drain, airplane-mode off-route ride, and force-stop/permission recovery on physical devices). See `docs/m1-riding-prototype.md`.

### M2 - Closed-Beta MVP
- [x] Integrate Stadia Maps Pelias address search (`StadiaPeliasGeocoder`) with motion-lockout safety guard (`RiderSafetyPolicy`) and first-run rider-distraction notice (`RiderSafetyNoticeDialog`).
- [x] Add optional phone-side Android `TextToSpeech` toggle (`VoiceGuidanceController`, default off) with `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for helmet intercoms.
- [x] Replace the deprecated `window.statusBarColor` in `app/src/main/java/net/techbuz/ridehud/ui/theme/Theme.kt` with `enableEdgeToEdge(SystemBarStyle.dark(...))` plus `adjustResize` IME handling.
- [x] Complete the OSM/Protomaps/MapLibre/Ferrostar/Stadia Maps attribution and licensing checklist (`docs/attribution-and-licensing.md` + in-app `AttributionDialog`).
- [ ] Benchmark HUD map style on a mid-range physical phone (frame time, cold start, memory) during closed-beta field rides.

### M3 - HUD Prototype Implementation
- [x] Extend Sidecar v1 additively with rider pose and leg length, route polyline, corridor geometry, theme tokens and HUD style, with golden tests (`docs/specs/sidecar-protocol.md`).
- [x] Rebuild the phone UI as Material 3 (Explore, Saved, Studio, Settings; Dark/Light and four seeds) with Theme Studio, layer presets, saved pins, ride log and GPX, and local-first Account & Cloud Sync (`docs/m3-hud-prototype-implementation.md`).
- [x] Build the watch Chase Radar (2D/3D canvas, perimeter progress, N pip, tap controls, Turn-Only, ambient wireframe) on Wear Compose M3 1.7.2.
- [ ] Implement a real `CloudSyncBackend` (opt-in, end-to-end encrypted, no third-party analytics) behind `AccountRepository`. Firebase sign-in works independently of sync (`app/src/main/java/net/techbuz/ridehud/data/account/AccountRepository.kt`).
- [x] Remove the Live Traffic Flow and Terrain Contours toggles, which had no data source (`app/src/main/java/net/techbuz/ridehud/data/settings/MapLayerModels.kt`).
- [ ] Add a `TEST_HAPTIC` sidecar command for the prototype's Test Buzz button on the Watch Sidecar screen (`core/protocol`, `ui/settings/SettingsScreens.kt`).
- [x] Persist whether a recovered ride used live GPS so Resume restarts it the same way (`ui/RideHudApp.kt`, `data/navigation/ActiveRouteStore.kt`).
- [x] Pause the follow camera when the rider pans the map during a ride; `MapLibreHudView` now notifies `onUserPannedMap` and pauses follow mode until the rider taps Recenter.
- [x] Format the navigation notification in the rider's units instead of the raw `TURN_RIGHT in 1026m` text (`navigation/NavNotificationContent.kt`).
- [x] Decide the release `versionName`: both apps read `version.properties` (baseline 0.1.0, pre-1.0 until GA), and the release flow derives each version from the release notes (`docs/release-process.md`). The prototype footer now matches `v0.1.0`.
- [ ] Validate on real hardware: Chase Radar 3D frame time and battery on a physical watch, corridor refresh on real rides, and `ridehud_watch_v1` capability replication on paired devices.
- [ ] Validate Wear OS 6 keep-awake and AOD fixes on hardware: active-ride `KEEP_SCREEN_ON`, idle and arrived screen sleep, AOD > 25 s with `POST_NOTIFICATIONS` granted vs denied plus Settings recovery, `onTimeout()` / background-start resume notification, and verifying `vis only` / `doLaunchHomeActivity` is cleared when granted (`wear/src/main/java/net/techbuz/ridehud/presentation/MainActivity.kt`, `WatchHudApp.kt`, `WatchNavigationService.kt`). Hardware run 2026-12-20 on the review build: active-ride keep-awake, toggle, idle/arrived sleep, AOD in and out with notifications granted, Bluetooth drop recovery (also in AOD) and arrival under Bluetooth flaps all passed; with notifications denied, AOD sends the watch to the watch face as expected. Still to check: Settings recovery after re-granting notifications, and the `onTimeout()` / background-start resume notification.
- [ ] Validate phone permission prompts and sleep-resilience fixes on hardware: startup + ride-start Location and `POST_NOTIFICATIONS` prompts, permanent-denial Settings fallback, and locked/sleeping phone continuous Sidecar sync without watch `DELAYED` / `Reconnecting...` (`app/src/main/java/net/techbuz/ridehud/ui/RideHudApp.kt`, `navigation/NavigationService.kt`, `navigation/NavigationWakeLock.kt`). Locked, pocketed phone for 5 min or more (device test C3) was not run on 2026-12-20.
- [ ] Test `Wake for turns` on the Galaxy Watch (SM-R870): that it lights up before a turn from always-on and with Always On Display off, how soon it rests again, how often the always-on distance updates, whether it is readable in daylight, and battery use against Always on over the same ride (`wear/src/main/java/net/techbuz/ridehud/presentation/WatchTurnWake.kt`, `docs/watch-ride-screen.md`). Then decide whether it should be the default.
- [ ] Compare the dim map's `Smooth`, `10 a second` and `Once a second` on the Galaxy S25: the real refresh rate (Developer options > Show refresh rate) and battery use over a 30-minute replay (`app/src/main/java/net/techbuz/ridehud/map/MapLibreHudView.kt`).
- [ ] Watch AOD/keep-awake review follow-ups: add an activity-level (Robolectric or instrumented) test that reads `window.attributes.flags` across resume, pause and ambient in `MainActivity` (current tests drive `WatchKeepScreenOnController` with fakes); add a runtime-level test that drives `WatchSidecarRuntime.onPhoneCapabilityUpdated` with a fake sender and clock (idle sends once with no trailing retries, active degraded keeps recovery retries; the current test checks only the routing predicates); add tests for `WearablePhoneSidecarTransport` wiring (capability listener cache update/invalidate, `submitNavMessage` task-to-`Result` mapping); during a 15 s mid-ride Bluetooth drop, log how long GMS holds a NAV `sendMessage` task, since `LatestNavTickDispatcher` sends nothing new for up to `NAV_TASK_ABANDON_TIMEOUT_MS` (15 s) after a 1.5 s timeout.
- [ ] Confirm on a real watch that the radar rider pointer no longer jumps back and forth (for example 1 -> 10 -> 7 -> 11 -> 8 -> 12; seen on 2026-12-20 during a phone Replay ride). It was never reproduced: `animateTo` did not draw backwards in unit tests or on the emulator, so the earlier guess about its suspending `snapTo` was wrong. `PoseAnimator` (`wear/src/main/java/net/techbuz/ridehud/presentation/PoseAnimator.kt`) now finishes an interrupted slide and keeps sliding when a new corridor arrives. If it still jumps, log the sequence number and position of each accepted tick on the watch.
- [ ] Deferred review follow-ups: optional distinct watch `"Waiting for GPS"` state instead of pre-fix `NAVIGATING` heartbeat (`app/src/main/java/net/techbuz/ridehud/navigation/NavigationSessionCoordinator.kt`), Android rationale edge case when location is revoked in system Settings or first prompt dismissed (`app/src/main/java/net/techbuz/ridehud/ui/AppPermissions.kt`), a coroutine test exercising `trailingFlushJob` scheduling and cancellation in `WatchNavigationService`, reconciling `watchFreeRoamMap` if asynchronous foreground promotion throws `SecurityException` inside `NavigationService.onStartCommand` (Round 3 `R3-1`, `app/src/main/java/net/techbuz/ridehud/navigation/NavigationService.kt`, `app/src/main/java/net/techbuz/ridehud/di/AppContainer.kt`), and a unit test exercising combined-field `SET_PREFS` rejection through `AppContainer.onWatchPrefsUpdated` (Round 3 `R2-3` note).

### Theme previews and switching

- [ ] Try the watch theme switcher on a real watch: swipe, crown, the wait for the phone's answer, and closing at 8 km/h (`wear/src/main/java/net/techbuz/ridehud/presentation/ThemeSwitcher.kt`, `docs/theme-previews.md`).
- [ ] Try the two-finger tilt on a real phone while the map follows a ride (`app/src/main/java/net/techbuz/ridehud/map/TwoFingerTilt.kt`).
- [ ] Add tests for sending a theme again during a ride (`app/src/main/java/net/techbuz/ridehud/navigation/NavigationService.kt`), and for the comparison in Theme Studio ending when a watch comes back (`app/src/main/java/net/techbuz/ridehud/ui/studio/StudioScreen.kt`). The second needs a Compose test on a device.
- [ ] Have the watch confirm the theme it shows. The phone now takes it from the watch being in range just after sending, so a watch that leaves at that moment can be shown with the wrong theme (`app/src/main/java/net/techbuz/ridehud/ui/WatchThemeMemory.kt`).
- [ ] Send the watch's screen shape to the phone, so previews are square for square watches (`app/src/main/java/net/techbuz/ridehud/ui/studio/ThemePictures.kt`).

### M3 - Offline Valhalla NDK (:offline-valhalla)
- [x] Added standalone zero-Play-Services `:offline-valhalla` Android library module (`minSdk 25`, `compileSdk 37.2`) with pinned Valhalla 3.9.3 + Protobuf 3.21.12 + Boost 1.93.0 NDK 28.2.13676358 cross-compilation for `arm64-v8a`, `armeabi-v7a`, and `x86_64`, JNI bridge, `OfflineValhallaRouter`, `SqlitePlaceSearch` (aligned verbatim with `tools/region-builder/schemas/places.sql` v1, `application_id = 1380009042`, FTS5, `places_rtree` with `places_lat_lon` fallback, and `categories.keywords` lookup), `ZstdDecompressor`, `:app` adapters (`ValhallaNativeRoutingProvider`, `SqliteGeocoder`), smoke tile generator, unit tests (`70` `:offline-valhalla`, `149` `:app` `fossDebug`, `149` `:app` `playDebug`, `42` `:wear`), lint (`0` errors across `:offline-valhalla`, `fossDebug`, `playDebug`), and 16 KB ELF + `zipalign -c -P 16 4` verification (`docs/offline-valhalla-ndk.md`).
- [x] Re-ran `:offline-valhalla:connectedDebugAndroidTest` after M2 schema alignment. All nine tests passed on both Pixel 10 and Wear OS Large Round Android 17 emulators.
- [ ] Profile large-radius searches on dense regional packs in `SqlitePlaceSearch.kt` and first-open directory scans in `ridehud_valhalla_jni.cpp`. Compare directory startup with the preferred memory-mapped tar path.
- [x] Wire `ValhallaNativeRoutingProvider` and `SqliteGeocoder` into `AppContainer` once region downloads install `valhalla_tiles.tar` and `places.sqlite` (`app/src/main/java/net/techbuz/ridehud/di/AppContainer.kt`).
- [ ] Consider versioned tile paths or an install generation counter so in-place replacement with identical size and mtime always forces `OfflineValhallaRouter` reload (`offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/ValhallaConfig.kt`).

### Offline routing, search and rerouting
- [x] On-device router over the PMTiles `roads` layer (graph build, A* per profile, turn instructions), offline place search, online-then-offline fallbacks, distance-along-route progress, live-GPS rerouting with route revisions, and real-location planning with no default origin (`docs/offline-routing-and-search.md`).
- [x] Obey banned turns and roundabout direction in the cross-region router (`data/map/routing/TurnRestrictions.kt`, `tools/region-builder/ridehud_region_builder/turn_restrictions.py`).
- [ ] Rebuild and publish the region packs so riders get the `restrictions` layer; packs already published do not have it (`docs/region-builder-pipeline.md`).
- [ ] Make turn costs depend on the driving side (cheaper left turns in India) so loops and left slips are preferred over crossing turns (`data/map/routing/OfflineRouter.kt`).
- [ ] Time a long offline trip (100-350 km) on a mid-range phone. Memory was measured on a Mac JVM (`docs/offline-routing-and-search.md`); the time on a phone was not.
- [ ] Prefer local street names over `ref` codes such as "SHU88" in instructions when a nearby segment carries a name.
- [ ] Show a distinct rerouting state on the watch; today it sees `OFF_ROUTE` until the new route revision arrives.
- [x] Unit test the reroute timing: 4 s wait, 12 s cooldown (`navigation/RideRerouter.kt`, `RideRerouterTest`).
- [x] On the first fix, `RouteTracker` could match either leg of a route that goes out and back along the same line and then report arrival at the start; matches are now measured from the start of the route, the same rule that keeps cloverleaf loops on route (`data/navigation/RouteTracker.kt`).
- [ ] Pass the rider's course when planning from Explore while moving, as rerouting already does (`ui/RideHudAppViewModel.kt`).
- [ ] Make bank short names find their branches and ATMs: "sbi atm" misses nearby ATMs because the map data names them "State Bank of India". Add short names (SBI, IOB, BOB and so on) as `alt_names` in the region builder (`tools/region-builder/ridehud_region_builder/places.py`).
- [ ] Show the speed limit beside the rider's speed on the phone and watch during a ride, with a gentle alert (colour change and one short watch vibration after a few seconds about 5 km/h over) that is easy to turn off. Show nothing where the limit is unknown, and never guess. The routing tiles already hold the limits: a Valhalla `/route` call with `format=osrm` and `shape_attributes.speed_limit` returns `maxspeed` per segment, tested only with the desktop engine (`offline-valhalla/`, `core/protocol/`). In Tamil Nadu, limits cover 71% of motorway, 37% of trunk, 9% of primary and 2% of all road length, so do not draw them on the map. Limits may be those for cars, and riding without a route needs `trace_attributes` in the JNI layer.
- [ ] Merge doubled station and bus station markers: about 20 railway stations and 100 bus stations in Tamil Nadu have a second marker within 200 m, often one OSM node and one area for the same place (`tools/region-builder/ridehud_region_builder/rider_overlay.py`).
- [ ] Find the right pass of a stop or turn on a road that is ridden twice. Without a turn between the passes, `RouteTracker.maneuverPositions` takes the first one: on a 4 km loop back to a cafe, the stop at 4,500 m is found at 500 m and ticked off there. The same happens to a stop that is in the trip twice in a row (`app/src/main/java/net/techbuz/ridehud/data/navigation/RouteTracker.kt`).

### v1 architecture
- [x] Milestone 1: Lock in v1 open-core architecture (`docs/v1-open-core-architecture.md`), add `LICENSE` (GPLv3), `CLA.md`, `TRADEMARK.md`, split `:app` into `foss` and `play` Gradle flavors, strip `STADIA_MAPS_API_KEY` from release APKs, and introduce the `EntitlementRepository` boundary.
- [x] Milestone 2: Build Dockerized region pack pipeline under `tools/region-builder/` (stripped `maxzoom=14` `.pmtiles`, `valhalla_tiles.tar.zst`, `places.sqlite.zst`, `manifest.json`, and ephemeral GCP or Hetzner -> Cloudflare R2 automation). Built and verified locally; the first live run and follow-ups are in the M2 section below.
- [x] Milestone 3: Build standalone FLOSS `:offline-valhalla` Android NDK module (C++ Valhalla + Boost + Protobuf, 16 KB ELF page-aligned across `arm64-v8a`/`armeabi-v7a`/`x86_64`, JNI `ValhallaNativeRoutingProvider`, and `SqlitePlaceSearch` over FTS5) (`docs/offline-valhalla-ndk.md`).
- [x] Milestone 4: Implement in-app state/region catalog browser, resumable `WorkManager` downloader, SHA-256 and `uncompressed_sha256` verification, Zstd decompression via `:offline-valhalla` to `valhalla_tiles.tar` and `places.sqlite`, Free (1-2 regions / quarterly) vs. Pro (unlimited / monthly) update enforcement, and `AppContainer` offline Valhalla/SQLite -> PMTiles fallback wiring (`docs/region-catalog-downloader.md`).
- [x] Milestone 5: Implement backend proxy (`backend/worker/` Cloudflare Worker protecting private Cloudflare R2 presigned downloads and Stadia Maps API calls with Firebase App Check / Play Integrity and Google Play Billing receipt verification, KV tier caching, Free 2-region/quarterly and 15 req/mo onboarding trial quotas, `ENABLE_STADIA_TRAFFIC` flag, plus Android client proxy seam in `StadiaValhallaRoutingProvider`/`StadiaPeliasGeocoder`). See `docs/backend-proxy.md`.
- [x] M6B implemented Play checkout, restoration, rider binding, acknowledgement, offline decisions and receipt verification in `PlayEntitlementRepository` and `backend/worker/src/billing.ts` (see `docs/play-billing.md`).
- [ ] Retry when a rider who already owns Lifetime buys a subscription and Play inventory lags: the 30 second retry runs only for an empty inventory, so Pro appears at the next resume, refresh or restore (`PlayEntitlementRepository.kt`, `reconcile`).
- [ ] When the upgrade screen is connected to billing, show a purchase as pending rather than failed during the 30 second retry, and clear a `LAUNCHED` status if Play never reports back (`PlayEntitlementRepository.kt`, `reconcile` and `checkout`).
- [ ] Connect the M6A verified subject and fresh auth provider in `AppContainer.kt`, remove the temporary purchase header extension there (`docs/backend-proxy.md`), and connect the M6C paywall to `PurchaseController.kt`. Configure product IDs and permissions, then exercise both products with Play license testers using `docs/play-billing.md`.
- [ ] Validate Play resubscription after expiry with a license tester. Confirm whether Play supplies the obfuscated account ID and ensure a receipt without an owner stays Free and unacknowledged (`docs/play-billing.md`).
- [x] M6C: Add plan comparison, Studio honor access and motorcycle preview presets with offline fallback and rerouting. See [Pro plans and ride styles](../docs/pro-plans-and-ride-styles.md).
- [ ] Retry on-device Balanced when a downgrade lands during a native reroute; today that one reroute falls through to PMTiles and can fail without its coverage, and the next one recovers (`FallbackProviders.kt`).
- [ ] Bind M6B purchases to `RideHudApp(upgrade = ...)` per `docs/pro-plans-and-ride-styles.md`. Check pricing, pending, cancellation, restore and verified access changes with the combined implementation.
- [ ] Check the Explore preview and Studio dialog on small screens (`TripSummaryTest` passes on a Pixel 10 emulator), and compare Curvy and Scenic on installed regional routes, including PMTiles fallback (`ui/explore/ExploreScreen.kt`, `ValhallaRouteRequest.kt`).
- [ ] Milestone 6: Implement opt-in encrypted sync.
- [ ] Profile startup staging reads in `RegionDownloadManager.kt` and the no-preference pack scan in `AppContainer.kt` with a large installed library. Check main-thread startup cost before moving restore off-thread.
- [x] Exercise publisher keys, private bucket emulation, host-only signed grants, 206 resume, expiry, a changed build, failed verification and offline routing from the installed pack with `tools/region-builder/infra/staging/smoke.sh` (see `docs/region-staging.md`).
- [ ] After staging approval, confirm anonymous denial and real R2 signing, repeat pause and resume across a publication on a phone, and verify offline JNI routing and search after restart (`docs/region-staging.md`).

### v1 open-core M5 - Backend Proxy
- [x] Align the Worker with the M2 pack schemas and M4 HTTP contract, including manifest reads, signed file selection, atomic claims and the 90-day Free fallback. See `docs/backend-proxy.md`.
- [x] Connect `BackendProxyConfig.authProvider` to `RegionAuthHeadersProvider` in `AppContainer` and align catalog and storage HTTP retry handling.
- [x] M6A connects verified Firebase REST sessions and Play App Check to region and Stadia requests, with per-rider quotas in `backend/worker/src/attestation.ts`. See `docs/firebase-setup.md`.
- [ ] Before rollout, validate the configured Play-signed build on a device against a staging Worker, including Keystore restoration after process restart, sign-out, token renewal and separate rider quotas (`docs/firebase-setup.md`).
- [x] Ask a signed-in rider to sign in again when their online session has ended (`AccountState.onlineSessionEnded`, `ui/settings/AccountScreen.kt`).
- [ ] Before production, test separate quotas for two installations of the same app and fresh live headers from `AppContainer.kt` with the M6 identity provider.
- [ ] Configure Cloudflare bindings, a dedicated read-only R2 signing token and service secrets, then deploy and verify the private bucket and Stadia endpoints using `docs/backend-proxy.md` and `docs/github-workflows-infra.md`.
- [ ] After deploying `GET /v1/place` to staging, search for "Mysore Palace" on a phone, open it, and check that Stadia's real `place_details` reply has coordinates and that `lang` gives English names (`backend/worker/src/handlers/stadia.ts`). Local tests use made-up replies.
- [ ] Decide how a place lookup counts toward the Free allowance: a search, opening its result and an online route now use 3 of the 15 monthly requests, and a search that uses the last one returns results the rider cannot open (`backend/worker/src/quota.ts`).
- [ ] Configure the GitHub `staging` Environment per `docs/github-workflows-infra.md`, then run `.github/workflows/seed-staging-packs.yml` and `.github/workflows/deploy-worker.yml` as a dry run and, after approval, live. Set up `production` separately before launch.
- [ ] Run the phone steps in `docs/test-against-staging.md` and correct anything that differs; they are not tested yet.
- [ ] Before launch, check App Check in the production Firebase project, which is separate from staging: `PLAY_RECOGNIZED` required, the default device integrity setting, all three Play SHA-256 fingerprints and no debug one (`docs/test-against-staging.md`).
- [ ] Decide before the first public release whether production stays on `workers.dev` or moves to a custom domain (`WORKER_CUSTOM_DOMAIN` instead of `WORKERS_DEV_SUBDOMAIN`, `docs/github-workflows-infra.md`). `RIDEHUD_BACKEND_PROXY_URL` is built into each app release, so a later move must keep the old address working for installed versions.

### v1 open-core M2 - Region Builder Pipeline
- [x] `check-r2` leaves its probe behind when the write reports a failure that still stored the object (R2's 501 did): `publish.check_bucket` now attempts `deletefile` even after a failed write (accepting "not found" when nothing was stored) and sweeps timestamped probes older than one hour (including legacy names) under `_ridehud-probe/` when delete access is confirmed, verified with local fakes and real rclone against FakeR2 (`tools/region-builder/ridehud_region_builder/publish.py`, `tests/test_publish_probe.py`, `tests/test_r2_rclone.py`).
- [ ] Install rclone in the CI `Region builder` job so the FakeR2 publish and promote tests run there instead of skipping; today they run only in the builder image (`.github/workflows/ci.yml`, `tests/test_r2_rclone.py`, `tests/test_promote.py`).
- [ ] Consider replacing Ubuntu's rclone 1.60.1 (late 2022) in the builder image with a pinned, checksummed upstream release, as `pmtiles` is; test it with `tests/test_r2_rclone.py` first (`tools/region-builder/Dockerfile`).
- [ ] Rerun `monthly-build.sh --provider gcp --regions in-telangana,in-puducherry` after an authorized remote R2 inventory confirms missing states, then replace the 35-60 minute estimate in `tools/region-builder/infra/gcp/README.md` and `tools/region-builder/infra/README.md` with the measured run. See `docs/region-staging-readiness.md` for environment separation (`ridehud-packs` vs. `ridehud-packs-staging`), inventory prerequisites, blockers, and cost drivers. Consider printing `df` in the driver summary. Hetzner (`--provider hetzner`) stays untested until there is an account.
- [x] Add Kerala, Karnataka, Andhra Pradesh and Telangana to the measured sizes table in `docs/region-builder-pipeline.md` (measured on GitHub runners on 2026-12-23).
- [ ] Run `.github/workflows/build-region-packs.yml` with `publish` on for `in-goa`, then for all regions; the upload has only been tested against FakeR2 (`docs/github-workflows-infra.md`).
- [ ] Rebuild and publish every staging pack once the offline shops, named places, house numbers and the new map markers (health, police, toilets, food, lodging, bank, ATM, stations and airports) are merged; packs built before that lack them (`.github/workflows/build-region-packs.yml`, `tools/region-builder/config/place-categories.json`).
- [ ] Add a reviewed way to promote staging packs to `ridehud-packs`, so production no longer needs the rented VM; `promote.py` refuses that bucket today (`tools/region-builder/ridehud_region_builder/promote.py`).
- [ ] R2 retention (the 9 GB check in `build-region-packs.yml` stops publishing after about eight monthly runs without it): nothing deletes old immutable builds under `packs/<region_id>/<build_id>/`. An age-based lifecycle rule could delete a region's current pack after a few failed months, so write a pruning step that keeps every build `latest.json` or `catalog.json` still references (`tools/region-builder/ridehud_region_builder/publish.py`).
- [ ] Decide whether the Toilets button and markers should skip `access=private` (about 11 of 691 in Tamil Nadu) (`tools/region-builder/config/place-categories.json`).
- [x] Decide whether typed search and an already open list should also lock at 8 km/h when no ride or free roam is running, as tapping a nearby button now does. Settled: neither locks without an active ride; only active navigation at 8 km/h or more locks controls, with a per-ride "I'm a passenger" unlock (`app/src/main/java/net/techbuz/ridehud/ui/RideHudAppViewModel.kt`).
- [ ] Rider overlay skips POIs mapped only as multipolygon relations (tags on the relation, not on a node or closed way) (`tools/region-builder/ridehud_region_builder/rider_overlay.py`).
- [x] App side: download packs from the catalog through the presigned-URL Worker and check `sha256` and `uncompressed_sha256` on install (`ZstdDecompressor`, catalog downloader, and `AppContainer` Valhalla/SQLite wiring complete in M4; live Worker URL/auth headers plug in with M5).

### Google Play release
See `docs/play-store-release.md`.
- [x] Create the upload key and upload the first phone and watch bundles to internal testing, then add the SHA-256 of all three Play signing keys to App Check in staging. Their SHA-1 belongs only in the production Firebase project.
- [ ] Check that a phone with Android 17 and a watch with an older version still talk to each other when both are installed from Play, which signs for them with different keys.
- [ ] Put the SHA-256 of all three Play signing keys, separated by commas, in `APP_CERT_SHA256` of the `production` Environment before group ride invites open in the app from Play (`docs/group-rides-invite-page.md`).
- [x] Let riders delete their account and its data in the app and on a web page, which Google Play requires (`docs/account-deletion.md`).
- [ ] Deploy the backend with `POST /v1/account/delete` before the app that calls it, and try the deletion on staging with a password account and a Google account. Also send the token of a deleted account to `accounts:delete` once more: a second try counts as done only when Firebase answers `USER_NOT_FOUND`.
- [ ] Deploy the invite page Worker with `/delete-account` and enter `https://ridehud.techbuz.net/delete-account` in the Data safety form of Play Console.
- [ ] Publish a privacy policy that covers location, accounts and the backend, link it in the app and Play Console, and fill in the Data safety form to match.
- [ ] Declare the location foreground service, with its video, in Play Console.
- [ ] Run the closed test Google requires before production: at least 12 testers, opted in for 14 days in a row. Internal testing does not count.
- [ ] Deploy the production backend and build the public release with the production backend URL and Firebase values, never by promoting a staging bundle. `api.ridehud.techbuz.net` did not resolve on 2026-12-29.
- [ ] Make the 1024 x 500 feature graphic and the phone and watch screenshots, and update the listing text to the RideHud name.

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
- [ ] Add `java-kotlin` back to CodeQL default setup once CodeQL supports Kotlin 2.5 (CodeQL 2.27.7 stops below 2.4.30, so its first run failed and default setup dropped the language): `gh api -X PATCH repos/karuppusamy-d/ridehud/code-scanning/default-setup`.
- [ ] After the workflows reach `main`, check that CodeQL default setup analyses `actions` (the workflow files) and add it with the same API call if not.
- [ ] Cut local release candidates in a temporary git worktree (`tools/release/release.py candidate`), so a run that fails before its commit cannot discard tracked edits made while it ran.
- [ ] Publish signed `foss` builds and evaluate alternatives to Play Services for F-Droid distribution (`app/build.gradle.kts`).

### Deferred (v2+)
- [x] Phone-as-HUD mode with OLED Auto-Dim: implemented as Battery Saver Ride View (pure `#000000` full-screen view with Wireframe Map, Turn-Only Minimal, and Corridor Strip layouts, pre-turn brightening, burn-in shift, lock-screen privacy, and first-ride setup popup; see `docs/battery-saver-ride-view.md`).
- [ ] Validate Battery Saver Ride View on a physical OLED phone (Galaxy S25): check dimmed brightness legibility at night vs sunlight pre-turn brightening, MapLibre wireframe restyle timing on 3D->2D transitions, lock-screen tap-to-wake / Unlock flow, and that the hidden status bar and navigation pill stay hidden after waking on One UI (`docs/battery-saver-ride-view.md`).
- [ ] Decide how to keep Android's own one-time "Viewing full screen" panel from covering the next turn. It appears the first time any app on the phone hides the navigation bar, and stays until the rider taps Got it, which auto-dim can trigger while moving (`app/src/main/java/net/techbuz/ridehud/ui/ride/ImmersiveBars.kt`).
- [ ] Persist or hold `rideHasMoved` inside `NavigationService` so the first-ride Battery Saver setup popup still stays suppressed at a red light even if the activity is killed and recreated mid-ride (`RideHudAppViewModel.kt`, `NavigationService.kt`).
- [x] Optional watch mini-polyline preview after M1 maneuver HUD and battery targets pass (superseded by the M3 Chase Radar, which draws the route line and corridor).

### Layer 3 deployment rename (Radr -> RideHud)
All repository code, workflow, schema, tooling, Gradle/native property, and doc changes are done; only external cutover steps remain before retiring old `radr-*` resources.
- [x] Rename coordinated backend Worker and Android quota/tier headers (`X-RideHud-*`), `backend/worker/` package/health/type names, and `tools/deploy/` KV title and subdomain checks.
- [x] Rename Gradle/native properties (`RIDEHUD_BACKEND_PROXY_URL`, `RIDEHUD_FIREBASE_*`, `RIDEHUD_VALHALLA_*`, `-Pridehud.valhalla.*`, `RIDEHUD_STAGING_*`, `RIDEHUD_HOST_PROTOC`, `.ridehud-ready`), Keystore alias (`ridehud.proxy.refresh.v1`), and default auth domain (`ridehud-app.firebaseapp.com`).
- [x] Rename `tools/region-builder/radr_region_builder/` -> `ridehud_region_builder/`, Docker image (`ridehud-region-builder`), `_ridehud-probe/`, `ridehud-abort-multipart-1d`, `ridehud-builder-*` infra identifiers, `https://ridehud.techbuz.net/schemas/region-pack/`, and `maptiles.py` metadata write key (`ridehud`, keeping `metadata["radr"]` read fallback).
- [x] Rename GitHub Actions workflow identifiers, release SBOM artifact (`ridehud-android.cdx.json`), release env vars (`RIDEHUD_RELEASE_ROOT`, `RIDEHUD_TOWNCRIER`, `RIDEHUD_GH`), and CLA text/bot phrase (`I have read and agree to the RideHud CLA`, `ridehud-cla-bot`).
- [ ] Rename the GitHub repository (`karuppusamy-d/radr` -> `karuppusamy-d/ridehud`), update local `git remote origin`, and verify required branch protection checks stay green.
- [ ] Provision new Cloudflare R2 buckets (`ridehud-packs-staging`, `ridehud-packs`), KV namespaces (`ridehud-entitlement-staging`, `ridehud-entitlement-production`), scoped R2 API tokens, and GitHub Environment variables/secrets for `staging` and `production`, then run `seed-staging-packs.yml` / `build-region-packs.yml` and `deploy-worker.yml`.
- [ ] Register Android app `net.techbuz.ridehud` in Firebase (SHA-1/SHA-256, App Check Play Integrity) and Google Play Console, update `FIREBASE_*` secrets and `PLAY_PRO_*` IDs, and retire old `radr-*` cloud resources only after cutover is verified.
- [ ] If using GCP or Hetzner monthly builds, recreate `ridehud-builder-vpc` / `ridehud-builder-subnet` / `ridehud-builder-allow-iap-ssh`, update any `radr-r2-*` Keychain entries, and clean up old `radr-builder-*` resources.
- [ ] Update local workstation files outside git: `local.properties` (`RIDEHUD_BACKEND_PROXY_URL`, updated Firebase IDs), shell profile (`RIDEHUD_VALHALLA_PREBUILT_DIR`, `RIDEHUD_GCP_PROJECT`), and `offline-valhalla/native/.work/valhalla_src/.ridehud-ready` if present.

## Done

- [x] Added theme pictures to Theme Studio and Map layers, a watch theme switcher, the colour editor with drafts, two-finger tilt and one set of corner sizes (`docs/theme-previews.md`) (2026-12-26).
- [x] Fixed false off-route and reroute on loops that cross their own route (Kathipara cloverleaf) and on round trips whose first fix is nearer the way back, found on an emulator ride to a pinned end point (`data/navigation/RouteTracker.kt`, `docs/offline-routing-and-search.md`) (2026-12-20).
- [x] Added offline routing, place search and rerouting from the installed `.pmtiles`, planning from real GPS, and a South India test map; checked on emulators against recorded Vandalur and Guindy routes (`docs/offline-routing-and-search.md`) (2026-12-19).
- [x] Implemented the M3 HUD prototype across `:core:protocol`, `:app` and `:wear` (additive Sidecar pose, route, corridor, theme-token and HUD-style extensions; Material 3 phone UI with Theme Studio, saved pins, ride log, GPX and local-first account; Wear Compose M3 Chase Radar 2D/3D with ambient wireframe) and verified it on paired emulators (`docs/m3-hud-prototype-implementation.md`) (2026-12-19).
- [x] Implemented M2 Closed-Beta MVP (Stadia Pelias geocoder, motion-lockout guard, first-run rider safety notice, opt-in phone TTS with audio ducking, edge-to-edge `Theme.kt` cleanup, and attribution/licensing checklist) (`docs/m2-closed-beta-mvp.md`) (2026-12-19).
- [x] Installed vetted Android/Wear OS and UI design skills (`wear-compose-m3`, `edge-to-edge`, `adaptive`, `jetpack-compose-performance`, `mobile-android-design`) (2026-12-19).
- [x] Implemented M1 Riding Prototype across `:app` and `:wear` (SAF atomic `.pmtiles` region manager, Stadia Maps Valhalla routing + pin-drop preview, `ActiveRouteStore` persistence, `DataStore` settings sync, Wear OS maneuver-arrow HUD + live interpolation + directional haptics) (`docs/m1-riding-prototype.md`) (2026-12-19).
- [x] Completed M0 feasibility spike implementation and Gate G1 build/R8/16 KB alignment verification across `:core:protocol`, `:app`, and `:wear` (`docs/m0-feasibility-spike.md`) (2026-12-19).
- [x] Finalized v1 product requirements, native Kotlin/Compose architecture, and Sidecar v1 protocol specs (`docs/product-requirements.md`, `docs/architecture.md`, `docs/specs/sidecar-protocol.md`) (2026-12-19).
- [x] Added directory `README.md` contracts across root, `app/`, and `wear/` (19 files) (2026-12-19).
- [x] Retired Flutter SDK setup for RideHud v1 (staying 100% native Kotlin/Compose per `docs/architecture.md`) (2026-12-19).
- [x] Made `gradlew` executable: regenerating the wrapper for Gradle 9.9.4 set mode 100755, which git records on the next commit (2026-12-19).
- [x] Aligned Kotlin for Ferrostar: the project now builds with Kotlin 2.5.0, newer than the 2.3.20 Ferrostar is built with (2026-12-19).
