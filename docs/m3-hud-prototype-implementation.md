# M3 HUD Prototype Implementation

Implemented and verified on 2026-12-19. This milestone turns the approved design prototype ([design/radr-hud-prototype.html](design/radr-hud-prototype.html)) into native code across `:core:protocol`, `:app` and `:wear`, keeping the M0-M2 features (offline PMTiles map, Valhalla routing, Pelias search with motion lockout, live and replay navigation, crash recovery, TTS, haptics) working.

## Sidecar protocol additions (`:core:protocol`)

All additions are optional on the wire and documented in [specs/sidecar-protocol.md](specs/sidecar-protocol.md):

- **Rider pose on ticks**: `lat`, `lon` (6-decimal quantized), `hdg` (whole degrees) and `legM` (current leg length for the perimeter progress bar) on `/radr/v1/nav` and `/radr/v1/nav_snapshot`.
- **Route line**: `poly` on `/radr/v1/route`, a Douglas-Peucker simplified encoded polyline capped at 1,500 points (`SidecarGeometry.encodeRoute`).
- **Corridor geometry**: New `/radr/v1/corridor` DataItem with roads by class, water, extruded buildings and hazards inside a 700 m radius, as encoded origin-relative meter pairs under a 48 KB budget, refreshed every 250 m. The watch never decodes map tiles.
- **Theme tokens**: New `/radr/v1/theme_tokens` DataItem with the active theme and every built-in plus saved custom theme, each carrying 12 per-layer color, width and opacity tokens (`ThemeTokens`, `ThemeCatalog`, `SidecarColors`).
- **HUD style**: `WatchHudStyle` (`CHASE_RADAR_2D`, `CHASE_RADAR_3D`, `TURN_ONLY`) in settings, plus the `SET_HUD_STYLE` command and a `tid` theme key on `SET_THEME`.
- **Tests**: `SidecarHudExtensionsTest` covers golden JSON for the new payloads, legacy decoding without the new fields, unknown enum fallback, polyline round-trips, simplification budgets and token sanitizing.

The 10 built-in themes are Street Map, Green CRT (default), City Glow, Coastal, Vector, Race Track, Stone Map, Sonar, Rain Map and Night Vision. Their wire keys reuse the `ThemeId` enum names so an older peer still resolves a matching built-in.

## Phone app (`:app`)

### Structure

- `RadrApplication` creates the manual-DI `AppContainer` (settings, Theme Studio, offline regions, saved pins, ride log, account, sidecar transport and `SidecarStatePublisher`).
- `MainActivity` hosts `RadrAppTheme` and `RadrApp`. `RadrApp` is a Material 3 `Scaffold` with a 4-tab `NavigationBar` (Explore, Saved, Studio, Settings). The Explore map stays composed under the other tabs (hidden from accessibility while covered) so MapLibre is not torn down on every tab switch; the bottom bar hides while a ride is active.
- `RadrAppViewModel` owns settings, Studio, regions, route planning, search, ride start/stop/recovery and the watch link check; `LibraryViewModel` owns saved pins, the ride log, GPX import/export and the account.
- App theme: Dark or Light plus four seed colors (Emerald, Cyan, Amber, Violet) in `ui/theme/RadrAppTheme.kt`, applied to system bars through `enableEdgeToEdge`.

### Explore

- Full-bleed `MapLibreHudView` with a 2D/3D camera toggle (3D tilts the camera and extrudes buildings), a horizon fade under the top chrome in 3D, a follow camera while riding, and saved pins plus the destination pin on the map.
- Top chrome: search pill with account avatar and sync dot, quick chips (Motorcycle, Bicycle, Hazards, Fuel & EV). While riding it becomes the maneuver banner.
- Layers sheet: quick presets (Stealth HUD, Moto Touring, Urban Bike, Daylight), base styles (OLED Stealth, Slate Night, Day Contrast), 8 overlay switches and "Mirror hazards to watch". Live Traffic Flow and Terrain Contours are listed but show "No offline data yet" because the Protomaps extract carries no traffic or contour data.
- Search sheet: Pelias search (offline place search over the installed map, then the bundled Chennai POI list, without an API key), saved pins when the query is blank, and the existing >= 8 km/h motion lockout.
- Route preview: long-press or pick a result to route from the live GPS fix with Valhalla (Motorcycle or Bicycle costing), or with the on-device PMTiles router without a key ([offline-routing-and-search.md](offline-routing-and-search.md)), then Start GPS or Replay. Active ride sheet shows speed, remaining distance, ETA and End Ride.

### Saved

- Saved Pins (from the map, search or GPX), Offline Maps (the existing `OfflineRegionStore`: SAF `.pmtiles` import, select, delete, and a storage bar of map space used against free device space) and Ride Log (GPX export and delete).
- `SavedPinsStore`, `RideLogStore` and `RideRecorder` persist JSON in app storage. Only Start GPS rides are recorded; replays are simulations and are not logged. Fixes closer than 5 m are dropped as jitter, so a ride that never moves produces no entry.
- `GpxCodec` imports waypoints as pins (a track-only file becomes one "(track end)" pin) and exports rides as GPX 1.1, with an 8 MB input cap.

### Studio

- Live preview, wrapped chips for the 10 built-ins plus saved custom themes, and 12 per-layer editors (HUD accent, background, major/medium/minor roads, route glow and core, water, buildings, labels, bike lanes, hazards) with color, width and opacity controls where the layer uses them and an HSV color picker.
- Edits apply live to `OfflineMapStyleBuilder` and are published to the watch through `/radr/v1/theme_tokens` (debounced 260 ms). Named custom themes are saved in `DataStore` as `CUSTOM_<SLUG>`, up to 12.

### Settings

- Root: account row, Navigation & Rider, Watch Sidecar & Haptics, Map Layers & Theme Studio, Material You appearance, and Extras, GPX & Diagnostics.
- Sub-screens: Account & Cloud Sync, Navigation & Rider, Watch Sidecar & Haptics (watch link status with Refresh, HUD layout, 3D chase pitch, haptics, mirror hazards), Extras (GPX tools, sidecar diagnostics and forced resync, safety notice) and Attribution & Privacy.
- Account & Cloud Sync is local-first behind `AccountRepository` and `CloudSyncBackend`. No backend is configured, so Passkey, Google and Email sign-in report "not configured" and everything stays on the device. Any future backend must keep sync opt-in and end-to-end encrypted as the screen copy promises.

### Map renderer

- `OfflineMapStyleBuilder.buildStyleJson(pmtilesFile, spec, glyphsUrl)` builds the MapLibre style from a `MapRenderSpec` (active theme tokens, base style, overlays, 3D camera). Layer ids live in `RadrMapLayers`; `MapTokenPaint` maps tokens to paint properties; `MapStyleRuntime` updates sources and visibility without reloading the style.
- Labels use bundled Noto Sans glyphs from `asset://glyphs/` (SIL OFL 1.1), so they render with no network. See [map-stack.md](map-stack.md).

### Navigation and sidecar wiring

- `NavigationSessionCoordinator` now sends the quantized pose, heading and leg length on every tick, the simplified route line on `/radr/v1/route`, and a fresh corridor from `PmtilesCorridorExtractor` (which reads the active `.pmtiles` archive with `PmtilesArchive` and `MvtDecoder`) every 250 m. It handles `SET_HUD_STYLE` and keyed `SET_THEME`.
- `SidecarStatePublisher` publishes settings and theme tokens whenever they change, independent of a ride, so the watch shows the right theme and HUD style before the first route.
- Replay now emits a fix every 2 s of travel (30 m on a motorcycle, 10 m on a bicycle) along each segment, with the segment's course as heading. Before, replay jumped between route vertices with a fixed north heading.

## Watch app (`:wear`)

- Built on Wear Compose Material 3 1.7.2 (`AppScaffold`, `ScreenScaffold`, ambient handling through `AmbientLifecycleObserver` in `MainActivity`, `@WearPreviewDevices` and `@WearPreviewFontScales` previews in `WatchHudPreviews.kt`).
- `ChaseRadarCanvas` draws a heading-up vector minimap in a Compose `Canvas` from the route line and corridor: theme-colored roads by class, water, a glowing remaining-route ribbon, the destination blip, hazards when mirrored, and the rider arrow.
- 2D mode is a flat heading-up view with building footprints. 3D mode uses a perspective chase camera (`ChaseCamera`: 40 degree pitch, rider at 62% of the screen height, lookahead 170 to 280 m growing with speed) that fills the screen to the horizon with no blank band at the top, and extrudes buildings sorted far-to-near (`RadarBuildingProjector`).
- Overlays: turn card, speed and ETA pill, a next-turn perimeter progress bar (M3 `CircularProgressIndicator` on round screens, a rounded-square path elsewhere) and an edge-hugging N pip that orbits the bezel on both shapes.
- Tap the HUD for controls: next theme (cycles every theme the phone published), HUD style (3D, 2D, Turn-Only) and a confirmation-guarded End ride. Turn-Only shows an oversized arrow, distance, road, speed and ETA.
- Ambient mode draws a burn-in-safe grey wireframe (route outline, rider outline, small turn text) with no fills, glow or progress bar.
- Freshness uses the monotonic clock as before: haptics stop as soon as the link is stale or disconnected, the radar dims when guidance is stale, GPS is lost or the rider is off route, and after 15 s it is replaced by a signal-lost screen.
- `WatchSidecarStore` keeps the pose across ticks that omit it, holds a route or corridor that arrives before its session and applies it when the session lands, and drops geometry from older sessions.

## Verification

- Unit tests: `:core:protocol` 15, `:app` 95, `:wear` 14, all passing. New app suites include `CoordinatorHudExtensionsTest`, `ThemeStudioAndWireSettingsTest`, `ReplayPoseTest`, `OfflineMapStyleBuilderTest`, `MapTokenPaintTest`, `LocalDataStoresTest`, `GpxCodecTest`, `AccountRepositoryTest` and `RadrFormatTest`. Wear has `WatchSidecarStoreTest` and `ChaseRadarGeometryTest`.
- `./gradlew :core:protocol:test :app:testDebugUnitTest :wear:testDebugUnitTest :app:lintDebug :wear:lintDebug :app:assembleDebug :app:assembleRelease :wear:assembleDebug :wear:assembleRelease` passes with 0 lint errors.
- Paired emulators (Pixel phone + Wear OS Large Round) with `chennai.pmtiles`: checked Explore in 2D and 3D, search, saved pins, route preview, replay with the follow camera and 3D buildings, crash-recovery resume, Saved tabs, Studio, Settings in Dark and Light with each seed, and Account. On the watch: idle screen with the synced theme, Chase Radar 3D and 2D with the corridor, route ribbon, N pip and progress bar, tap controls, Turn-Only, and ambient wireframe.

## Fixes found during verification

- The watch perimeter bar never advanced: the M3 indicator observes its `progress` lambda as snapshot state, and the lambda captured a plain `Float`. It now reads `rememberUpdatedState`.
- The phone nav banner read "Turn right onto Towards ..." for offline preview legs; `RadrFormat.instruction` now says "Turn right towards ...". The active ride sheet no longer repeats the engine's raw status line once ticks arrive.
- Settings showed "No watch connected" while data was flowing, because GMS capability replication lagged on the emulator. The check now falls back to connected nodes and labels such a node "Paired" until the Radr capability is visible.
- Seed and color swatches exposed no accessibility label; they now carry a content description and selected state.
- If the emulators lose their pairing, run `adb -s <phone-serial> forward tcp:5601 tcp:5601` to reconnect them.

## Known limitations and follow-ups

Tracked in [todo/progress.md](../todo/progress.md):

- No cloud backend yet; sign-in only reports "not configured".
- No offline traffic or terrain data, so those overlays have nothing to draw.
- Hazards are drawn only from OSM speed cameras, traffic signals and level or railway crossings.
- The prototype's Test Buzz control is not built, because the protocol has no command for it.
- Resuming a recovered ride always uses replay, as in M2, even when the ride had used live GPS.
- Everything still needs checking on real phone and watch hardware.
