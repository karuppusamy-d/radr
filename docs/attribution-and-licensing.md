# Attribution, Licensing, and Closed-Beta Compliance Checklist

Last updated: 2026-12-19.

## Required Notices (In-App and Distribution)

| Component | License / Terms | Required Attribution | Verification Status |
|---|---|---|---|
| Map data (OpenStreetMap) | ODbL 1.0 | Visible `OpenStreetMap contributors` on the map screen and in the Attribution dialog | Present in `MapLibreHudView` overlay and `AttributionDialog` |
| Basemap archives (Protomaps) | BSD-3-Clause (PMTiles spec/tools) + OSM ODbL (tile data) | Record Protomaps build date (e.g. `20261218.pmtiles`) for any redistributed extract; personal manual SAF imports remain user-supplied | Documented in `AttributionDialog` and `docs/map-stack.md` |
| MapLibre Native Android (`13.8.0`) | BSD-2-Clause | Retain license notice in app attribution screen | Present in `AttributionDialog` |
| Ferrostar Core (`0.61.0`) | BSD-3-Clause | Retain license notice in app attribution screen | Present in `AttributionDialog` |
| Stadia Maps (Valhalla routing & Pelias search) | Stadia Maps Terms of Service | Retain Stadia Maps attribution; do not redistribute cached responses; dev API keys stay in git-ignored `local.properties` | Verified (`BuildConfig.STADIA_MAPS_API_KEY`, zero keys in git) |
| Bundled offline glyphs / sprites | Verify font license (e.g. SIL OFL / Apache 2.0) when adding custom offline PBF glyphs | Add font license notice to `AttributionDialog` before shipping bundled glyphs | Pending custom glyph bundle |

## Privacy & Release Hygiene Checklist

- [x] Zero third-party analytics, telemetry, or crash-reporting SDKs in `:app`, `:wear`, or `:core:protocol`.
- [x] Zero hardcoded API tokens in tracked source files (`local.properties` is git-ignored).
- [x] Raw destination search queries and precise user coordinates are not logged in release builds.
- [x] First-run rider-distraction notice (`RiderSafetyNoticeDialog`) and motion-lockout search guard (`RiderSafetyPolicy`) enabled.
- [x] `ACCESS_BACKGROUND_LOCATION` is not requested; `NavigationService` starts only from foreground phone UI after fine location grant.
