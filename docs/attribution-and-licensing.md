# Attribution, Licensing, and Release Compliance Checklist

Last updated: 2026-12-21.

## Project Licensing and Governance

- **Source License**: `GPL-3.0-only` (`LICENSE`), except the backend proxy in `backend/worker/`, which is under `AGPL-3.0-only` (`backend/worker/LICENSE`). Both `-only` elections are intentional. Because the root license has no GPLv3 Section 7 linking exception for proprietary Google Play libraries, third parties wishing to distribute builds combining those SDKs must independently hold all necessary permissions; the Maintainer distributes official `play` builds under separate licensing permissions, and `foss` is available under `GPL-3.0-only`.
- **Contributor License Agreement**: `CLA.md` v1.0 (grants the Maintainer separate licensing rights for official client releases outside `backend/worker/`, while `backend/worker/` stays `AGPL-3.0-only`; versioned signatures are recorded by the repository CLA bot on `cla-signatures`).
- **Trademark Policy**: `TRADEMARK.md` (separates open-source copyright permissions from RideHud trademark rights, permits unmodified `foss` distribution including F-Droid, leaves private use outside the policy, and requires distinct branding when publicly distributing modified versions).
- **Build Flavors**: `:app` splits `foss` (pure open-source, no Play Billing) from `play` (Google Play Billing and Play Integrity/App Check). Release builds never embed `STADIA_MAPS_API_KEY`; production online routing and search go through the backend proxy. See `docs/v1-open-core-architecture.md`.

## Required Notices (In-App and Distribution)

| Component | License / Terms | Required Attribution | Verification Status |
|---|---|---|---|
| Map data (OpenStreetMap) | ODbL 1.0 | Visible `OpenStreetMap contributors` on the map screen and in the in-app attribution screen | Present in the Explore attribution pill ("<region> \| (c) OpenStreetMap") and Settings > Attribution & Privacy |
| Basemap archives (Protomaps) | BSD-3-Clause (PMTiles spec/tools) + OSM ODbL (tile data) | Record Protomaps build date (e.g. `20261218.pmtiles`) for any redistributed extract; personal manual SAF imports remain user-supplied | Documented in Settings > Attribution & Privacy and `docs/map-stack.md` |
| Online map tiles (OpenFreeMap) | OpenMapTiles schema (CC-BY 4.0) + OSM ODbL (tile data) | Visible `OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap` whenever online tiles can be on screen | Present in the Explore attribution pill and Settings > Attribution & Privacy |
| MapLibre Native Android (`13.8.0`) | BSD-2-Clause | Retain license notice in app attribution screen | Present in Settings > Attribution & Privacy |
| Ferrostar Core (`0.61.0`) | BSD-3-Clause | Retain license notice in app attribution screen | Present in Settings > Attribution & Privacy |
| Google Tink (`tink-android` `1.24.0`) | Apache-2.0 | Retain license notice in app attribution screen from the first release that uses it | Present in Settings > Attribution & Privacy. Only [group rides](group-rides-encryption.md) use it. |
| ZXing Core (`3.6.0`) | Apache-2.0 | Retain license notice in app attribution screen | Present in Settings > Attribution & Privacy. Only the QR code of a [group ride invite](group-rides-screens.md#create-and-invite) uses it. |
| Stadia Maps (Valhalla routing & Pelias search) | Stadia Maps Terms of Service | Retain Stadia Maps attribution; do not redistribute cached responses; dev API keys stay in git-ignored `local.properties` | Verified (`BuildConfig.STADIA_MAPS_API_KEY`, zero keys in git) |
| Bundled offline glyphs (Noto Sans Regular and Medium PBF ranges, `app/src/main/assets/glyphs/`) | [SIL Open Font License 1.1](../app/src/main/assets/glyphs/OFL.txt) | Font license notice in the app attribution screen | Present in Settings > Attribution & Privacy ("Noto Sans glyphs (SIL Open Font License 1.1)"); no sprite is bundled |
| Bundled Indic map shaping fonts (Noto Sans Devanagari and Noto Sans Tamil Regular/Medium TTFs, `app/src/main/assets/fonts/`) | [SIL Open Font License 1.1](../app/src/main/assets/glyphs/OFL.txt) | Font license notice in the app attribution screen | Covered by the Noto Sans SIL OFL 1.1 notice in Settings > Attribution & Privacy; documented in `app/src/main/assets/fonts/README.md` |

## Privacy & Release Hygiene Checklist

- [x] Zero third-party analytics, telemetry, or crash-reporting SDKs in `:app`, `:wear`, or `:core:protocol`.
- [x] Zero hardcoded API tokens in tracked source files (`local.properties` is git-ignored).
- [x] Raw destination search queries and precise user coordinates are not logged in release builds.
- [x] First-run rider-distraction notice (safety dialog in `ui/RideHudApp.kt`, re-openable from Settings > Extras) and motion-lockout search guard (`RiderSafetyPolicy`) enabled.
- [x] `ACCESS_BACKGROUND_LOCATION` is not requested; `NavigationService` starts only from foreground phone UI after fine location grant.
- [x] Account & Cloud Sync is local-first with no backend or third-party auth SDK configured; saved pins, the ride log and custom themes stay in app storage until an opt-in, end-to-end encrypted backend exists.
- [x] All 10 built-in theme names are original (Dusk Slate, Phosphor, Voltage, Synthwave, Wireframe, Pit Lane, Lapis, Deep Sweep, Wet Asphalt, Moonless), 2026-12-20.
