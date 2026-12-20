# Attribution, Licensing, and Release Compliance Checklist

Last updated: 2026-12-20.

## Project Licensing and Governance

- **Source License**: GNU General Public License v3.0 (`LICENSE`), except the backend proxy in `backend/worker/`, which is under the GNU Affero General Public License v3.0 (`backend/worker/LICENSE`).
- **Contributor License Agreement**: `CLA.md` (enables official Google Play releases linking proprietary Play Billing and Play Services SDKs alongside GPLv3 source releases).
- **Trademark Policy**: `TRADEMARK.md` (reserves the Radr name, icons, logos, and `com.radr.app` application ID outside the GPL grant).
- **Build Flavors**: `:app` splits `foss` (pure open-source, no Play Billing) from `play` (Google Play Billing and Play Integrity/App Check). Release builds never embed `STADIA_MAPS_API_KEY`; production online routing and search go through the backend proxy. See `docs/v1-open-core-architecture.md`.

## Required Notices (In-App and Distribution)

| Component | License / Terms | Required Attribution | Verification Status |
|---|---|---|---|
| Map data (OpenStreetMap) | ODbL 1.0 | Visible `OpenStreetMap contributors` on the map screen and in the in-app attribution screen | Present in the Explore attribution pill ("<region> \| (c) OpenStreetMap") and Settings > Attribution & Privacy |
| Basemap archives (Protomaps) | BSD-3-Clause (PMTiles spec/tools) + OSM ODbL (tile data) | Record Protomaps build date (e.g. `20261218.pmtiles`) for any redistributed extract; personal manual SAF imports remain user-supplied | Documented in Settings > Attribution & Privacy and `docs/map-stack.md` |
| MapLibre Native Android (`13.8.0`) | BSD-2-Clause | Retain license notice in app attribution screen | Present in Settings > Attribution & Privacy |
| Ferrostar Core (`0.61.0`) | BSD-3-Clause | Retain license notice in app attribution screen | Present in Settings > Attribution & Privacy |
| Stadia Maps (Valhalla routing & Pelias search) | Stadia Maps Terms of Service | Retain Stadia Maps attribution; do not redistribute cached responses; dev API keys stay in git-ignored `local.properties` | Verified (`BuildConfig.STADIA_MAPS_API_KEY`, zero keys in git) |
| Bundled offline glyphs (Noto Sans Regular and Medium PBF ranges, `app/src/main/assets/glyphs/`) | [SIL Open Font License 1.1](../app/src/main/assets/glyphs/OFL.txt) | Font license notice in the app attribution screen | Present in Settings > Attribution & Privacy ("Noto Sans glyphs (SIL Open Font License 1.1)"); no sprite is bundled |

## Privacy & Release Hygiene Checklist

- [x] Zero third-party analytics, telemetry, or crash-reporting SDKs in `:app`, `:wear`, or `:core:protocol`.
- [x] Zero hardcoded API tokens in tracked source files (`local.properties` is git-ignored).
- [x] Raw destination search queries and precise user coordinates are not logged in release builds.
- [x] First-run rider-distraction notice (safety dialog in `ui/RadrApp.kt`, re-openable from Settings > Extras) and motion-lockout search guard (`RiderSafetyPolicy`) enabled.
- [x] `ACCESS_BACKGROUND_LOCATION` is not requested; `NavigationService` starts only from foreground phone UI after fine location grant.
- [x] Account & Cloud Sync is local-first with no backend or third-party auth SDK configured; saved pins, the ride log and custom themes stay in app storage until an opt-in, end-to-end encrypted backend exists.
- [x] All 10 built-in theme names are original (Dusk Slate, Phosphor, Voltage, Synthwave, Wireframe, Pit Lane, Lapis, Deep Sweep, Wet Asphalt, Moonless), 2026-12-20.
