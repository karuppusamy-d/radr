# Map Stack: MapLibre Native and PMTiles

RideHud's phone app draws maps with MapLibre Native and reads map tiles from PMTiles files stored on the phone. This replaces the earlier plan of the Mapbox Maps SDK v11 plus the Mapbox Navigation SDK. Decided on 2026-12-19, before any map code existed, so the switch touched only Gradle files.

## Why

- **Offline first.** A region is one `.pmtiles` file read straight from app storage, with no network calls, tokens or per-user map billing. This suits riders in low-signal areas better than downloading Mapbox offline regions.
- **Same drawing performance for a HUD.** A flat 2D neon-on-black style is light for either SDK; style complexity matters more than which engine draws it. MapLibre Android uses Vulkan by default and falls back to OpenGL ES on devices without Vulkan 1.0.
- **Smaller app.** Measured below.
- **Open license.** MapLibre Native is BSD-2-Clause. The map data is OpenStreetMap (ODbL), which requires an on-screen attribution.
- **Watch never draws tiles.** The phone reads the `.pmtiles` file and sends the watch a simplified route line plus a small corridor of nearby roads, water, buildings and hazards in local meters (see [specs/sidecar-protocol.md](specs/sidecar-protocol.md)), so the watch draws its Chase Radar from compact vectors and never parses tiles.

## What changed

| File | Change |
|---|---|
| `gradle/libs.versions.toml` | Mapbox `android-ndk27` and `maps-compose-ndk27` 11.18.2 replaced by `org.maplibre.gl:android-sdk` 13.8.0 |
| `app/build.gradle.kts` | Depends on `libs.maplibre.android.sdk` |
| `settings.gradle.kts` | Mapbox Maven repository removed; MapLibre is on Maven Central |

Location permissions in `app/src/main/AndroidManifest.xml` are unchanged. The libraries merge in `INTERNET`, `ACCESS_NETWORK_STATE` and `ACCESS_WIFI_STATE`, which the app needs anyway to download map files.

No Compose map wrapper is added yet. Ferrostar's UI module brings `org.maplibre.compose:maplibre-compose`, which is pre-1.0, so the project lets Ferrostar choose that version. Until then, host `org.maplibre.android.maps.MapView` inside `AndroidView` and forward the activity lifecycle (`onStart`, `onResume`, `onPause`, `onStop`, `onDestroy`, `onLowMemory`) to it.

## Measured on the debug build

| Measure | Mapbox 11.18.2 | MapLibre 13.8.0 |
|---|---|---|
| Debug APK, all four ABIs | 94.9 MB | 62.5 MB |
| arm64 map native libraries (uncompressed) | 20.6 MB (`libmapbox-maps.so`, `libmapbox-common.so`, `libc++_shared.so`) | 13.1 MB (`libmaplibre.so`) |
| 16 KB page alignment (arm64, x86_64) | Aligned | Aligned; `zipalign -c -P 16` passes |

Phones download only their own ABI from an app bundle, so the store download is far smaller than the debug APK. Drawing speed, cold start and memory of the Explore map are not benchmarked yet; that benchmark is tracked in `todo/progress.md`.

## Using PMTiles on Android

- **URL format.** Point a source at `pmtiles://file://<absolute path>`, built at runtime from app storage, for example `File(context.filesDir, "maps/region.pmtiles").absolutePath`. Relative paths do not resolve.
- **No bundling in assets.** `pmtiles://asset://` is not supported. Ship or download the file, then read it from app storage.
- **No caching for remote files.** PMTiles sources get no offline packs and no tile cache. Never stream `pmtiles://https://...` during a ride; download the whole region file first.
- **Making a region file.** Cut it from a Protomaps basemap build: `pmtiles extract https://build.protomaps.com/<YYYYMMDD>.pmtiles region.pmtiles --bbox=MIN_LON,MIN_LAT,MAX_LON,MAX_LAT --maxzoom=15`. Add `--dry-run` to see the size first. Each extra zoom level roughly doubles the file, and MapLibre stretches zoom 15 tiles for the closer navigation zooms.
- **Fonts and icons.** Load the HUD style's glyphs and sprite from `asset://` or `file://` URLs too, or labels and icons disappear offline. RideHud bundles Noto Sans Regular and Medium glyph ranges under `app/src/main/assets/glyphs/` (see its README) and uses no sprite.
- **Attribution.** The map screen always shows the credit for the data in view; see [Regions and the online map together](#regions-and-the-online-map-together).

## HUD style and layers

`OfflineMapStyleBuilder.buildStyleJson(regionFiles, spec, glyphsUrl)` builds the whole style from every downloaded region and a `MapRenderSpec`: the active Theme Studio tokens, the base style (OLED Stealth, Slate Night, Day Contrast), the enabled overlays and the 2D/3D camera.

- **Layer ids** (`RideHudMapLayers`, bottom to top): `background`, `earth`, `landuse`, `water`, `roads-minor`, `roads-medium`, `roads-major`, `bike-lanes`, `pmtiles-bounds`, `route-glow`, `route-core`, `buildings-flat` or `buildings-3d` (by camera mode), `pois`, `hazards`, `labels-roads`, `poi-names`, `place-names`, `labels-places`, `rider-pins`, `route-core@pins`, `saved-pins`, `stop-pins`, `stop-letters`, `destination-pin`, `result-pins`, `selected-pin`, `rider-halo`, `rider`.
- **Protomaps v4 quirks**: There is no `medium_road` kind; secondary and tertiary roads are `major_road` with that `kind_detail`, so `roads-medium` filters on `kind_detail`. Hazards come from `speed_camera`, `traffic_signals`, `level_crossing` and `railway_crossing` points.
- **Riders of a group ride**: `rider-pins` has the [other riders](group-rides-positions.md#the-pins-on-the-map). `route-core@pins` is the route once more above them, faint enough to leave the initials readable, and visible only while there are any.
- **Token paint**: `MapTokenPaint` turns each layer token (color, width, opacity) into paint properties, and `MapStyleRuntime` re-applies paint, overlay visibility, route, pins and the rider marker on the loaded style instead of reloading it, so Studio edits and overlay toggles show instantly.
- **Missing data**: there are no traffic or terrain layers, because the Protomaps extract carries neither.

## Regions and the online map together

The default basemap, `BasemapSourceType.AUTOMATIC`, has nothing to switch: every downloaded region is drawn at once, and OpenFreeMap fills in everywhere else while there is signal. Both use the rider's own map theme.

- **Layer order.** The OpenFreeMap ground, roads and buildings sit at the bottom. Each region is drawn above them, and its opaque `earth` and `water` hide the online map underneath, so the join follows the region's real outline. Labels go on top of everything.
- **Highways when zoomed out.** Protomaps leaves `trunk` roads, which most Indian national highways are, out of its tiles below zoom 6; OpenFreeMap has them from zoom 5. Below zoom 6 the online main roads are therefore drawn above the regions (`roads-major@ofm-far`), and those tiles are always fetched and credited to OpenFreeMap (`OfflineMapCoverage.TRUNK_ROADS_MIN_ZOOM`). With no signal the region shows only its own motorways at that distance.
- **Layer ids.** The first region keeps the plain ids listed above. Further regions add `@1`, `@2` and so on, and OpenFreeMap adds `@ofm`. `RideHudMapLayers.baseId` strips the suffix, so theme edits and overlay switches reach every copy.
- **Coverage.** `OfflineMapCoverage` decides what a region really covers by testing the `earth` and `water` polygons in its tiles. State bounding boxes overlap their neighbours, so they are never used for this.
- **Online tiles.** The style asks for tiles at the made-up host `tiles.ridehud.invalid`. `OpenFreeMapTiles`, an OkHttp interceptor, answers 204 without touching the network when the regions fill the whole tile, and otherwise fetches it from OpenFreeMap. Tiles that cross a region's edge are fetched, including zoomed-out ones MapLibre loads ahead of time.
- **Tile address.** OpenFreeMap publishes a dated address in `https://tiles.openfreemap.org/planet`. RideHud keeps it for 24 hours, looks it up again when tiles go missing, and refuses an address on another host or without HTTPS. Tiles are cached for 7 days.
- **Limits of the online map.** OpenFreeMap needs no key and sets no request limit, but it promises no uptime. It stops at zoom 14 and has no speed cameras or hazards. It sees the rider's IP address and the area on screen.
- **Credit.** The pill reads "OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap" whenever any online map can be in view, and "<regions> | (c) OpenStreetMap" when the regions fill the screen at zoom 6 or closer. OpenFreeMap requires that wording, so the pill stays visible in every state.
- **No signal.** Where the view goes past the downloaded regions, a short note on the map says so.

## Navigation (planned)

MapLibre and PMTiles only draw the map. Routing, rerouting and turn instructions, which the Mapbox Navigation SDK would have covered, come from separate pieces:

- **Ferrostar** (`com.stadiamaps.ferrostar`, 0.61.0 at the time of writing) tracks route progress, the current maneuver, distance to it and off-route state. Those values map directly onto the Sidecar watch payload. It is pre-1.0. It is built with Kotlin 2.3.20, which this project's Kotlin 2.5.0 can consume (see [build-toolchain.md](build-toolchain.md)). Its `maplibre-compose` 0.13.0 pins MapLibre 13.0.2, which Gradle resolves to this project's 13.8.0 within the same major version.
- **Valhalla** computes routes for Ferrostar, either hosted (for example Stadia Maps) or self-hosted. With no key or no signal, an on-device router built from the PMTiles `roads` layer plans the route and reroutes instead; see [offline-routing-and-search.md](offline-routing-and-search.md).
- **Compared with Mapbox, RideHud gives up** live traffic in routing, Mapbox Search (another geocoding provider is needed) and the ready-made Mapbox navigation UI.

Revisit this decision if live-traffic routing becomes a requirement.

## References

- [MapLibre Android PMTiles example](https://maplibre.org/maplibre-native/android/examples/data/PMTiles/)
- [MapLibre Android rendering engine](https://maplibre.org/maplibre-native/android/examples/data/rendering-engine/)
- [Protomaps basemap downloads](https://docs.protomaps.com/basemaps/downloads)
- [pmtiles CLI](https://docs.protomaps.com/pmtiles/cli)
- [Ferrostar Android getting started](https://stadiamaps.github.io/ferrostar/android-getting-started.html)
